package app.lawnchair.monetization

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.lawnchair.analytics.AppJourneyAnalytics
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.util.isDefaultLauncher

/**
 * PaymentManager — tracks app-open count and manages mandatory paywall state.
 *
 * All state lives in SharedPreferences("arrow_puzzle_prefs") so it is co-located
 * with the onboarding flags used by the rest of the app.
 *
 * Key design decisions:
 *  - payment_done      : Boolean — set to true once Razorpay payment is verified
 *  - app_open_count    : Int    — incremented on every LawnchairLauncher.onResume()
 *                                (only after onboarding is complete)
 *
 * Config comes from the remote Gist via RemoteConfigManager:
 *  - payment_enabled             : Boolean (default true)
 *  - payment_trigger_app_opens   : Int     (default 5)
 *  - payment_razorpay_key_id     : String  (public key for Razorpay checkout)
 *
 * Firebase Function URLs — update FIREBASE_FUNCTIONS_BASE_URL after `firebase deploy`.
 */
object PaymentManager {
    /**
     * PaymentActivity and the Accessibility watchdog intentionally share the warmed direct-boot
     * service process. This flag prevents the watchdog from delivering a new intent every five
     * seconds while the paywall is already visible. It becomes false when another screen covers
     * the paywall, allowing the watchdog to recover it immediately.
     */
    @Volatile
    var isPaywallActivityVisible: Boolean = false

    private const val TAG = "PaymentManager"
    @Volatile
    private var lastOemShortcutRemovalAt = 0L

    // ── SharedPrefs keys ──────────────────────────────────────────────────
    private const val PREFS_NAME = "arrow_puzzle_prefs"
    const val KEY_PAYMENT_DONE = "payment_done"
    const val KEY_APP_OPEN_COUNT = "app_open_count"
    private const val KEY_AUTO_PAYWALL_IGNORED_PERMANENTLY = "auto_paywall_ignored_permanently"
    private const val KEY_AUTO_PAYWALL_IGNORE_UNTIL = "auto_paywall_ignore_until_epoch_ms"
    private const val KEY_POST_PERMISSION_PAYWALL_SHOWN = "post_permission_paywall_shown"
    private const val KEY_MANDATORY_PAYWALL_REQUIRED = "mandatory_paywall_required"
    private const val DIRECT_BOOT_PREFS_NAME = "payment_direct_boot_state"
    private const val ACTION_COUNTER_PREFIX = "payment_attempt_"
    private var lastProtectedAttemptType: String? = null
    private var lastProtectedAttemptMs = 0L

    // ── Firebase Functions base URL ───────────────────────────────────────
    // After `firebase deploy --only functions`, replace with the real URL
    // e.g. "https://us-central1-YOUR_PROJECT_ID.cloudfunctions.net"
    const val FIREBASE_FUNCTIONS_BASE_URL =
        "https://us-central1-rbx-launcher-pay.cloudfunctions.net"

    const val CREATE_ORDER_PATH = "/createRazorpayOrder"
    const val VERIFY_PAYMENT_PATH = "/verifyRazorpayPayment"

    // ── Default fallback values ───────────────────────────────────────────
    private const val DEFAULT_TRIGGER_APP_OPENS = 5

    // ── Razorpay in-flight guard ──────────────────────────────────────────
    // Set to true while Razorpay CheckoutActivity is open so SettingsBlockerService
    // does NOT fire a new showPaywall() (which would kill the checkout sheet).
    @Volatile
    var isRazorpayCheckoutOpen: Boolean = false

    // ── App-open counter ─────────────────────────────────────────────────
    private var lastIncrementMs = 0L
    private var lastIncrementPkg: String? = null

    /**
     * Increment the app-open counter when an outside 3rd-party app is opened.
     * Only counts after onboarding is complete. Debounced to prevent duplicate counts.
     */
    fun incrementAppOpenCount(context: Context, pkg: String? = null) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val onbDone = prefs.getBoolean("onboarding_done", false)
        val profDone = prefs.getBoolean("profiling_done", false)
        if (!onbDone || !profDone) return  // don't count during onboarding

        val now = System.currentTimeMillis()
        if (pkg != null && pkg == lastIncrementPkg && now - lastIncrementMs < 2000L) {
            return
        }
        if (now - lastIncrementMs < 1000L) {
            return
        }
        lastIncrementMs = now
        lastIncrementPkg = pkg

        val current = prefs.getInt(KEY_APP_OPEN_COUNT, 0)
        val next = current + 1
        prefs.edit().putInt(KEY_APP_OPEN_COUNT, next).apply()
        Log.d(TAG, "Outside app open count: $next (pkg=$pkg)")
    }

    // ── Payment state queries ─────────────────────────────────────────────

    @Volatile
    private var paymentDoneMemory: Boolean? = null

    fun isPaymentDone(context: Context): Boolean {
        paymentDoneMemory?.let { return it }
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val done = prefs.getBoolean(KEY_PAYMENT_DONE, false)
        paymentDoneMemory = done
        return done
    }

    fun markPaymentDone(context: Context) {
        paymentDoneMemory = true
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_PAYMENT_DONE, true)
            .remove(KEY_MANDATORY_PAYWALL_REQUIRED)
            .commit()
        setDirectBootPaywallRequired(appCtx, false)
        Log.d(TAG, "Payment marked as done")
    }

    /**
     * Mirrors only the non-sensitive pending-paywall bit into device-protected storage. This bit is
     * available after verified boot, before credential-encrypted app storage is unlocked. Keeping
     * this store deliberately tiny lets DirectBootPaymentReceiver run without initializing the
     * rest of the application or touching user data.
     */
    private fun setDirectBootPaywallRequired(context: Context, required: Boolean) {
        try {
            val directBootContext = context.createDeviceProtectedStorageContext()
            directBootContext.getSharedPreferences(DIRECT_BOOT_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, required)
                .commit()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to persist Direct Boot paywall state", e)
        }
    }

    /** Backfills the Direct Boot mirror after an update from builds that only stored this bit in CE. */
    fun syncDirectBootPaywallState(context: Context) {
        val appCtx = context.applicationContext ?: context
        val required = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, false) &&
            !appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_PAYMENT_DONE, false)
        setDirectBootPaywallRequired(appCtx, required)
    }

    // ── Paywall trigger logic ─────────────────────────────────────────────

    /** Paywalls must never interrupt the Accessibility -> Home-role setup handoff. */
    private fun isCombinedProtectionSetupReady(context: Context): Boolean =
        app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context) &&
            context.isDefaultLauncher()

    /**
     * Returns true when all three conditions are met:
     *  1. payment_enabled is true in remote config
     *  2. payment_done is false (user hasn't paid yet)
     *  3. app_open_count >= payment_trigger_app_opens (threshold reached)
     *
     * This is called on every launcher onResume (post-onboarding).
     */
    fun shouldShowPaywall(context: Context): Boolean {
        if (!RemoteConfigManager.isMarketingMode(context)) return false
        if (!isCombinedProtectionSetupReady(context)) return false
        // Guard: payment feature must be enabled in remote config
        if (!RemoteConfigManager.isPaymentEnabled(context)) {
            return false
        }

        // Guard: already paid
        if (isPaymentDone(context)) {
            return false
        }
        if (!canShowAutomaticPaywall(context)) return false

        // Guard: onboarding must be complete
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val onbDone = prefs.getBoolean("onboarding_done", false)
        val profDone = prefs.getBoolean("profiling_done", false)
        if (prefs.getBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, false)) return true
        if (!onbDone || !profDone) return false

        // Check threshold
        val openCount = prefs.getInt(KEY_APP_OPEN_COUNT, 0)
        val threshold = RemoteConfigManager.getPaymentTriggerAppOpens(context)
        val shouldShow = openCount >= threshold
        Log.d(TAG, "shouldShowPaywall: openCount=$openCount, threshold=$threshold, show=$shouldShow")
        return shouldShow
    }

    fun canShowAutomaticPaywall(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_AUTO_PAYWALL_IGNORED_PERMANENTLY, false)) return false
        val until = prefs.getLong(KEY_AUTO_PAYWALL_IGNORE_UNTIL, 0L)
        if (until > System.currentTimeMillis()) return false
        if (until != 0L) prefs.edit().remove(KEY_AUTO_PAYWALL_IGNORE_UNTIL).apply()
        return true
    }

    fun isMandatoryPaywallRequired(context: Context): Boolean {
        if (!RemoteConfigManager.isMarketingMode(context) || !RemoteConfigManager.isPaymentEnabled(context)) return false
        if (!isCombinedProtectionSetupReady(context)) return false
        if (isPaymentDone(context) || !canShowAutomaticPaywall(context)) return false
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, false)
    }

    fun applyIgnoreChoice(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        when (RemoteConfigManager.getPaymentIgnoreMode(context)) {
            "permanent" -> prefs.edit().putBoolean(KEY_AUTO_PAYWALL_IGNORED_PERMANENTLY, true).apply()
            "cooldown" -> {
                val until = System.currentTimeMillis() +
                    RemoteConfigManager.getPaymentIgnoreCooldownSeconds(context) * 1000L
                prefs.edit().putLong(KEY_AUTO_PAYWALL_IGNORE_UNTIL, until).apply()
            }
        }
    }

    fun showAfterPermissionIfNeeded(context: Context) {
        if (!RemoteConfigManager.shouldShowPaymentAfterPermission(context)) return
        if (!RemoteConfigManager.isMarketingMode(context) || !RemoteConfigManager.isPaymentEnabled(context)) return
        if (!isCombinedProtectionSetupReady(context)) return
        if (isPaymentDone(context) || !canShowAutomaticPaywall(context)) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_POST_PERMISSION_PAYWALL_SHOWN, false)) return
        prefs.edit().putBoolean(KEY_POST_PERMISSION_PAYWALL_SHOWN, true).apply()
        showPaywall(context, "permission_granted")
    }

    @Synchronized
    fun recordProtectedAttempt(context: Context, type: String): Boolean {
        if (!RemoteConfigManager.isMarketingMode(context) || !RemoteConfigManager.isPaymentEnabled(context)) return false
        if (isPaymentDone(context) || !canShowAutomaticPaywall(context)) return false
        val threshold = when (type) {
            "settings" -> RemoteConfigManager.getPaymentSettingsAttempts(context)
            "playstore" -> RemoteConfigManager.getPaymentPlayStoreAttempts(context)
            "app_info" -> RemoteConfigManager.getPaymentAppInfoAttempts(context)
            "uninstall" -> RemoteConfigManager.getPaymentUninstallAttempts(context)
            else -> 0
        }
        if (threshold <= 0) return false
        val now = System.currentTimeMillis()
        if (lastProtectedAttemptType == type && now - lastProtectedAttemptMs < 2_000L) return false
        lastProtectedAttemptType = type
        lastProtectedAttemptMs = now
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = ACTION_COUNTER_PREFIX + type
        val count = prefs.getInt(key, 0) + 1
        prefs.edit().putInt(key, count).apply()
        Log.i(TAG, "Protected attempt: type=$type count=$count threshold=$threshold")
        return count >= threshold
    }

    fun showProtectedAttemptPaywall(context: Context, type: String) {
        if (!recordProtectedAttempt(context, type)) return
        // The protected surface has already been dismissed before this is called. Launch the
        // mandatory paywall immediately: an artificial delay leaves the installer/settings UI
        // clickable and also gives OEM task managers time to trim the first paywall activity.
        if (canShowAutomaticPaywall(context) && !isPaymentDone(context)) {
            showPaywall(context, "protected_$type")
        }
    }

    /**
     * Returns the Razorpay public key (KEY_ID) from remote config.
     * Falls back to the active test key if config hasn't loaded yet.
     */
    fun getRazorpayKeyId(context: Context): String {
        val fromConfig = RemoteConfigManager.getPaymentRazorpayKeyId(context)
        return if (fromConfig.isNotBlank()) fromConfig else "rzp_test_Tz0Tk2UTW3xrzd"
    }

    /**
     * Razorpay Key Secret from remote config (temporary until Cloud Functions deploy),
     * falling back to the active test secret.
     */
    fun getRazorpayKeySecret(context: Context? = null): String {
        val fromConfig = context?.let { RemoteConfigManager.getPaymentRazorpayKeySecret(it) }.orEmpty()
        return if (fromConfig.isNotBlank()) fromConfig else "hc7qX0lzaiqoLiqJoycDmQL6"
    }

    /**
     * Shows the paywall dialogue directly. Safe to call from background service or activity.
     */
    fun showPaywall(context: Context, source: String = "unknown") {
        if (isRazorpayCheckoutOpen) return
        if (isPaywallActivityVisible) return
        if (!RemoteConfigManager.isMarketingMode(context) || !RemoteConfigManager.isPaymentEnabled(context)) return
        if (!isCombinedProtectionSetupReady(context)) {
            Log.i(TAG, "Paywall deferred until Accessibility and Home role are both ready: source=$source")
            return
        }
        try {
            // All callers (launcher, unlock receiver, Accessibility and watchdog) converge on one
            // file-locked gate so separate processes cannot thrash the task during first unlock.
            val appCtx = context.applicationContext ?: context
            if (!DirectBootPaymentReceiver.claimPaywallLaunch(appCtx, source)) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            // A mandatory paywall is a state, not only an Activity. Persist it before launching so
            // process death or reboot cannot be used to dismiss an already-triggered requirement.
            prefs.edit().putBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, true).commit()
            // Commit the Direct Boot mirror before launching. A reboot immediately after this line
            // must not create a window where the already-required paywall is forgotten.
            setDirectBootPaywallRequired(appCtx, true)
            AppJourneyAnalytics.event(
                context, "paywall_shown",
                "source" to source,
                "app_open_count" to prefs.getInt(KEY_APP_OPEN_COUNT, 0),
                "threshold" to RemoteConfigManager.getPaymentTriggerAppOpens(context),
                "launch_mode" to "mandatory"
            )
            val intent = Intent(context, app.lawnchair.LawnchairApp.instance.paymentActivityClass).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_TASK_ON_HOME
                putExtra(DirectBootPaymentReceiver.EXTRA_RESTORED_BY_DIRECT_BOOT, true)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show paywall: ${e.message}")
        }
    }

    // ── App icon / name camouflage ────────────────────────────────────────

    /**
     * Swaps the launcher icon + name to "Security Check" so the kid cannot recognise
     * which app the paywall came from.
     *
     * Disables .MainActivity alias  → original icon/name disappears from app drawer.
     * Enables  .SecurityCheckActivity alias → "Security Check" icon appears instead.
     */
    fun activateSecurityCheckMode(context: Context) {
        if (syncAppDrawerIconVisibility(context)) return
        try {
            val pm = context.packageManager
            val pkg = context.packageName
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.MainActivity"),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.SecurityCheckActivity"),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            Log.d(TAG, "SecurityCheckMode ACTIVATED — icon/name swapped to Security Check")
        } catch (e: Exception) {
            Log.e(TAG, "activateSecurityCheckMode failed: ${e.message}")
        }
    }

    /**
     * Restores the original launcher icon + name after payment is complete.
     */
    fun deactivateSecurityCheckMode(context: Context) {
        if (syncAppDrawerIconVisibility(context)) return
        try {
            val pm = context.packageManager
            val pkg = context.packageName
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.SecurityCheckActivity"),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.MainActivity"),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            Log.d(TAG, "SecurityCheckMode DEACTIVATED — original icon/name restored")
        } catch (e: Exception) {
            Log.e(TAG, "deactivateSecurityCheckMode failed: ${e.message}")
        }
    }

    /**
     * Marketing protection is controlled through explicit internal activities, so its public
     * launcher aliases are unnecessary once Accessibility is enabled. Disable both aliases without
     * killing the process; paywall, boot receivers and Accessibility launches remain unaffected.
     * Returns true when the icon must stay hidden.
     */
    fun syncAppDrawerIconVisibility(context: Context): Boolean {
        val hide = RemoteConfigManager.isMarketingMode(context) &&
            app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context) &&
            context.isDefaultLauncher()
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            val targetState = if (hide) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.MainActivity"),
                targetState,
                PackageManager.DONT_KILL_APP,
            )
            // Never leave the camouflage alias visible when protected mode hides the app.
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.SecurityCheckActivity"),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            if (hide) {
                // Keep the HOME activity enabled. The protected marketing flow now combines
                // Accessibility with the system Home role; only public drawer aliases are hidden.
                requestOemLauncherShortcutRemoval(context.applicationContext)
            }
            Log.i(TAG, "App drawer visibility synchronized: hidden=$hide")
            hide
        } catch (e: Exception) {
            Log.e(TAG, "Unable to synchronize app drawer visibility", e)
            false
        }
    }

    /**
     * Vivo Launcher may retain an icon in its private database after PackageManager reports no
     * LAUNCHER/HOME activities. Ask its exported shortcut receiver to remove each former entry.
     * Other launchers simply ignore this explicit OEM broadcast.
     */
    private fun requestOemLauncherShortcutRemoval(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastOemShortcutRemovalAt < 5_000L) return
        lastOemShortcutRemovalAt = now
        val targets = listOf(
            "${context.packageName}.MainActivity",
            "${context.packageName}.SecurityCheckActivity",
            "app.lawnchair.LawnchairLauncher",
        )
        val sendRemovalRequests = {
            targets.forEach { className ->
                val shortcutIntent = Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName(context.packageName, className)
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val removalIntent = Intent("com.android.launcher3.SHORTCUT_REMOVE").apply {
                    setPackage("com.android.launcher3")
                    putExtra("android.intent.extra.shortcut.INTENT", shortcutIntent)
                }
                runCatching { context.sendBroadcast(removalIntent) }
                    .onFailure { Log.w(TAG, "OEM shortcut removal failed for $className", it) }
            }
            Log.i(TAG, "Requested OEM launcher removal for hidden app components")
            Unit
        }
        sendRemovalRequests()
        // Vivo updates its component cache asynchronously, so repeat after PackageManager settles.
        Handler(Looper.getMainLooper()).postDelayed(sendRemovalRequests, 750L)
    }
}

