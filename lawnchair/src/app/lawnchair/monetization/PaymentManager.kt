
package app.lawnchair.monetization

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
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

    private const val TAG = "PaymentManager"

    // ── SharedPrefs keys ──────────────────────────────────────────────────
    private const val PREFS_NAME = "arrow_puzzle_prefs"
    const val KEY_PAYMENT_DONE = "payment_done"
    const val KEY_APP_OPEN_COUNT = "app_open_count"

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
        var onbDone = prefs.getBoolean("onboarding_done", false)
        if (!onbDone && context.isDefaultLauncher() && app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)) {
            onbDone = true
            prefs.edit().putBoolean("onboarding_done", true).apply()
        }
        if (!onbDone) return  // don't count during onboarding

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
        val editor = prefs.edit().putInt(KEY_APP_OPEN_COUNT, next)
        val threshold = RemoteConfigManager.getPaymentTriggerAppOpens(context)
        if (next >= threshold) {
            editor.putBoolean("onboarding_done", true)
            editor.putBoolean("profiling_done", true)
        }
        editor.apply()
        Log.i(TAG, "Outside app open count: $next (pkg=$pkg)")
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
        prefs.edit().putBoolean(KEY_PAYMENT_DONE, true).commit()
        Log.d(TAG, "Payment marked as done")
    }

    // ── Paywall trigger logic ─────────────────────────────────────────────

    /**
     * Returns true when all three conditions are met:
     *  1. payment_enabled is true in remote config
     *  2. payment_done is false (user hasn't paid yet)
     *  3. app_open_count >= payment_trigger_app_opens (threshold reached)
     *
     * This is called on every launcher onResume (post-onboarding).
     */
    fun shouldShowPaywall(context: Context): Boolean {
        // Guard: payment feature must be enabled in remote config
        if (!RemoteConfigManager.isPaymentEnabled(context)) {
            return false
        }

        // Guard: already paid
        if (isPaymentDone(context)) {
            return false
        }

        // Guard: onboarding must be complete
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var onbDone = prefs.getBoolean("onboarding_done", false)
        if (!onbDone && context.isDefaultLauncher() && app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)) {
            onbDone = true
            prefs.edit().putBoolean("onboarding_done", true).apply()
        }
        if (!onbDone) return false

        // Check threshold
        val openCount = prefs.getInt(KEY_APP_OPEN_COUNT, 0)
        val threshold = RemoteConfigManager.getPaymentTriggerAppOpens(context)
        val shouldShow = openCount >= threshold
        Log.i(TAG, "shouldShowPaywall: openCount=$openCount, threshold=$threshold, show=$shouldShow")
        return shouldShow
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
    fun showPaywall(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean("onboarding_done", true)
                .putBoolean("profiling_done", true)
                .apply()

            val intent = Intent(context, app.lawnchair.game.PaymentActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_TASK_ON_HOME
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
}

