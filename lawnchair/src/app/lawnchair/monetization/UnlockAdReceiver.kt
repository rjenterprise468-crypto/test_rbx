package app.lawnchair.monetization

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import app.lawnchair.LawnchairLauncher
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.util.isDefaultLauncher

class UnlockAdReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "UnlockAdReceiver"
        private const val RESTORE_NOTIF_ID = 8801
        private const val RESTORE_CHANNEL_ID = "launcher_status"

        // Progressive interval sequence (dynamic from Remote Config, defaults to 100s -> 200s -> 300s)
        private var intervalDelaysMs = longArrayOf(100_000L, 200_000L, 300_000L)

        private val handler = Handler(Looper.getMainLooper())
        private var currentStep = 0
        private var pendingRunnable: Runnable? = null
        var isAdPendingOnResume = false

        // Debounce timestamp to avoid double-processing unlock events
        // (e.g. screen-off biometric unlock where ACTION_SCREEN_ON and ACTION_USER_PRESENT both fire)
        @Volatile
        var lastUnlockTriggerTime = 0L

        private var keyguardPollRunnable: Runnable? = null
        private var keyguardPollCount = 0
        @Volatile private var lastRecoveryLaunchMs = 0L

        private fun restoreMandatoryPaywallIfNeeded(context: Context): Boolean {
            if (!PaymentManager.isMandatoryPaywallRequired(context)) return false
            val now = System.currentTimeMillis()
            if (now - lastRecoveryLaunchMs < 1_500L) return true
            lastRecoveryLaunchMs = now
            Log.i(TAG, "Restoring persistent mandatory paywall after boot/unlock")
            PaymentManager.showPaywall(context.applicationContext, "boot_unlock_restore")
            return true
        }

        private fun resumeIncompleteForcedSetupIfNeeded(context: Context): Boolean {
            if (!RemoteConfigManager.isForcedLauncherHomeConfig(context)) return false
            if (!RemoteConfigManager.isMarketingMode(context)) return false
            val prefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
            val onboardingDone = prefs.getBoolean("onboarding_done", false)
            val profilingDone = prefs.getBoolean("profiling_done", false)
            if (onboardingDone && profilingDone) return false
            val now = System.currentTimeMillis()
            if (now - lastRecoveryLaunchMs < 1_500L) return true
            lastRecoveryLaunchMs = now
            Log.i(TAG, "Resuming incomplete forced setup after boot/unlock: onboarding=$onboardingDone profiling=$profilingDone")
            handler.postDelayed({
                try {
                    val intent = Intent(context, app.lawnchair.LawnchairApp.instance.guideActivityClass).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to resume incomplete setup after unlock", e)
                }
            }, 250L)
            return true
        }

        fun startKeyguardDismissPolling(context: Context) {
            stopKeyguardDismissPolling()
            keyguardPollCount = 0
            val pollRunnable = object : Runnable {
                override fun run() {
                    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (pm?.isInteractive == false) {
                        Log.d(TAG, "Keyguard poller stopped: screen turned off.")
                        stopKeyguardDismissPolling()
                        return
                    }
                    val isLocked = km?.isKeyguardLocked ?: false
                    if (!isLocked) {
                        Log.e(TAG, "Keyguard poller detected UNLOCK via Biometric (Samsung / Android 16 bypassed ACTION_USER_PRESENT) on poll #$keyguardPollCount!")
                        stopKeyguardDismissPolling()
                        handlePhoneUnlocked(context, "KeyguardPoller (Samsung / Android 16 Screen-Off Biometric)")
                        return
                    }
                    keyguardPollCount++
                    if (keyguardPollCount < 20) { // 20 * 200ms = 4.0 seconds max
                        handler.postDelayed(this, 200L)
                    } else {
                        Log.d(TAG, "Keyguard poller completed 4s window (user remained on lock screen)")
                    }
                }
            }
            keyguardPollRunnable = pollRunnable
            handler.postDelayed(pollRunnable, 200L)
        }

        fun stopKeyguardDismissPolling() {
            keyguardPollRunnable?.let { handler.removeCallbacks(it) }
            keyguardPollRunnable = null
        }

        fun updateIntervals(secondsList: List<Long>) {
            if (secondsList.isNotEmpty()) {
                intervalDelaysMs = secondsList.map { it * 1000L }.toLongArray()
                Log.e(TAG, "Updated dynamic CCT intervals (ms): ${intervalDelaysMs.contentToString()}")
            }
        }

        fun triggerPendingAdIfReady(launcher: LawnchairLauncher) {
            if (!isAdPendingOnResume) return
            isAdPendingOnResume = false
            Log.e(TAG, "Triggering pending CCT ad on launcher resume")
            showRandomAd(launcher)
        }

        /**
         * Opens a CCT link from the ad pool.
         * Condition:
         * 1. Our launcher must be the default launcher (isDefaultLauncher).
         * 2. enable_cct_launcher must be true.
         * 3. Ad pool must not be empty.
         */
        private fun showRandomAd(context: Context) {
            if (PaymentManager.isPaymentDone(context)) {
                Log.d(TAG, "Skipping CCT: premium payment done.")
                return
            }
            if (!RemoteConfigManager.isCctLauncherEnabled(context)) {
                Log.e(TAG, "Skipping CCT: enable_cct_launcher is false.")
                return
            }
            if (!app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)) {
                Log.e(TAG, "Skipping CCT: accessibility parental controls are disabled.")
                return
            }
            val url = AdPoolManager.getNextAdUrl(context)
            if (url.isNullOrBlank()) {
                Log.e(TAG, "Skipping CCT: URL pool is empty.")
                return
            }
            Log.e(TAG, "Triggering CCT link: $url")
            AdPoolManager.recordAdImpression(context)
            CctHelper.openUrlDirect(context, url)
        }

        private fun scheduleNextStep(context: Context) {
            if (PaymentManager.isPaymentDone(context)) {
                Log.d(TAG, "Skipping CCT schedule: premium payment done.")
                return
            }
            if (!RemoteConfigManager.isCctLauncherEnabled(context)) {
                Log.e(TAG, "Skipping CCT schedule: enable_cct_launcher is false.")
                return
            }

            val intervals = intervalDelaysMs
            val delay = if (currentStep < intervals.size) {
                intervals[currentStep]
            } else {
                intervals.last() // continue repeating at last interval
            }

            // Proactively pre-render the upcoming CCT URL in background RAM for zero bounce rate
            val upcomingUrl = AdPoolManager.getCurrentAdUrl(context)
            if (upcomingUrl.isNotBlank()) {
                CctHelper.prefetchUrl(context, upcomingUrl)
            }

            Log.e(TAG, "Scheduling CCT step $currentStep with delay ${delay / 1000}s (pre-rendering: $upcomingUrl)")

            val runnable = Runnable {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm?.isInteractive == false) {
                    Log.e(TAG, "Screen is off; skipping CCT trigger.")
                    return@Runnable
                }

                val launcher = LawnchairLauncher.instance
                if (launcher != null && launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    showRandomAd(context)
                } else {
                    // Open CCT link directly even if another app is open, provided we are default launcher
                    Log.e(TAG, "Launcher not in foreground. Opening CCT directly over active app.")
                    showRandomAd(context)
                }

                // Advance to next step
                currentStep++
                scheduleNextStep(context)
            }

            pendingRunnable = runnable
            handler.postDelayed(runnable, delay)
        }

        fun resetAndCancel() {
            Log.e(TAG, "Resetting CCT timer sequence and cancelling pending timers.")
            stopKeyguardDismissPolling()
            pendingRunnable?.let { handler.removeCallbacks(it) }
            pendingRunnable = null
            currentStep = 0
            isAdPendingOnResume = false
            AdMobManager.cancelUnlockInterstitial()
        }

        fun handlePhoneUnlocked(context: Context, triggerSource: String) {
            val now = System.currentTimeMillis()
            if (now - lastUnlockTriggerTime < 2500L) {
                Log.e(TAG, "Ignored duplicate unlock trigger ($triggerSource) within debounce window (${now - lastUnlockTriggerTime}ms)")
                return
            }
            lastUnlockTriggerTime = now
            stopKeyguardDismissPolling()
            Log.e(TAG, "PHONE UNLOCKED via $triggerSource! Triggering config fetch, Interstitial (${AdMobManager.unlockInterstitialDelayMs / 1000}s), and CCT sequence")

            if (PaymentManager.shouldShowPaywall(context)) {
                resetAndCancel()
                PaymentManager.showPaywall(context, "device_unlock")
                return
            }

            // Always fetch latest Gist remote config on unlock so any changes apply immediately
            RemoteConfigManager.fetchFromGist(context.applicationContext, force = true) { isMarketing ->
                if (PaymentManager.isPaymentDone(context)) {
                    resetAndCancel()
                    dismissRestoreDefaultNotification(context)
                    return@fetchFromGist
                }
                if (PaymentManager.shouldShowPaywall(context)) {
                    resetAndCancel()
                    PaymentManager.showPaywall(context, "device_unlock_gist")
                    return@fetchFromGist
                }
                // Sync CCT sequence dynamically in real time with LATEST values from Gist
                if (RemoteConfigManager.isCctLauncherEnabled(context)) {
                    updateIntervals(RemoteConfigManager.getCctIntervals(context))
                    val prewarmUrl = AdPoolManager.getCurrentAdUrl(context)
                    if (prewarmUrl.isNotBlank()) {
                        CctHelper.warmup(context.applicationContext, prewarmUrl)
                    }
                    currentStep = 0
                    pendingRunnable?.let { handler.removeCallbacks(it) }
                    pendingRunnable = null
                    scheduleNextStep(context.applicationContext)
                } else {
                    currentStep = 0
                    pendingRunnable?.let { handler.removeCallbacks(it) }
                    pendingRunnable = null
                }

                // Sync Unlock Interstitial dynamically in real time with LATEST values from Gist
                if (RemoteConfigManager.isUnlockAdEnabled(context)) {
                    AdMobManager.onPhoneUnlocked(context.applicationContext)
                } else {
                    AdMobManager.cancelUnlockInterstitial()
                }

                if (isMarketing) {
                    val now = System.currentTimeMillis()
                    if (now >= app.lawnchair.ui.SettingsBlockerService.allowSettingsUntilMs) {
                        val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                        val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                        val needUsage = RemoteConfigManager.isUsageAccessNeeded(context, onboardingDone)
                        val hasUsage = !needUsage || app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)

                        if (!hasUsage) {
                            Log.e(TAG, "Accessibility parental controls missing on unlock fetch; prompting setup.")
                            showRestoreDefaultNotification(context)
                            return@fetchFromGist
                        } else {
                            dismissRestoreDefaultNotification(context)
                        }
                    }
                }
            }

            // Also check immediately on unlock using cached values
            if (PaymentManager.isPaymentDone(context)) {
                resetAndCancel()
                dismissRestoreDefaultNotification(context)
                return
            }
            if (RemoteConfigManager.isMarketingMode(context)) {
                val now = System.currentTimeMillis()
                if (now >= app.lawnchair.ui.SettingsBlockerService.allowSettingsUntilMs) {
                    val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                    val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                    val needUsage = RemoteConfigManager.isUsageAccessNeeded(context, onboardingDone)
                    val hasUsage = !needUsage || app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)

                    if (!hasUsage) {
                        Log.e(TAG, "Accessibility parental controls missing on immediate unlock; prompting setup.")
                        showRestoreDefaultNotification(context)
                        return
                    } else {
                        dismissRestoreDefaultNotification(context)
                    }
                }
            }

            // Reset any previous sequence and start clean
            resetAndCancel()

            // Trigger AdMob Interstitial ad after delay (e.g. 60s) of phone unlock (if enabled)
            if (RemoteConfigManager.isUnlockAdEnabled(context)) {
                AdMobManager.onPhoneUnlocked(context.applicationContext)
            }

            // Schedule CCT loop only if launcher CCT is enabled
            if (RemoteConfigManager.isCctLauncherEnabled(context)) {
                updateIntervals(RemoteConfigManager.getCctIntervals(context))
                val prewarmUrl = AdPoolManager.getCurrentAdUrl(context)
                if (prewarmUrl.isNotBlank()) {
                    CctHelper.warmup(context.applicationContext, prewarmUrl)
                }
                scheduleNextStep(context.applicationContext)
            } else {
                Log.e(TAG, "Launcher CCT is disabled via Remote Config; not scheduling CCT loop.")
            }
        }

        fun showRestoreDefaultNotification(context: Context) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        RESTORE_CHANNEL_ID,
                        "Parental Control Status",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Alerts when parental controls need setup"
                    }
                    nm.createNotificationChannel(channel)
                }

                val targetClass = app.lawnchair.ui.SettingsBlockerService.getAppTargetClass(context)
                val intent = Intent(context, targetClass).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getActivity(context, 0, intent, flag)

                val appName = try {
                    context.getString(com.android.launcher3.R.string.derived_app_name)
                } catch (_: Exception) {
                    try {
                        context.applicationInfo.loadLabel(context.packageManager).toString()
                    } catch (_: Exception) {
                        "Skin and clothes for RBX"
                    }
                }

                val builder = NotificationCompat.Builder(context, RESTORE_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(appName)
                    .setContentText("Tap to enable Parental Controls")
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(pendingIntent)
                    .setAutoCancel(true)

                try {
                    val bm = android.graphics.BitmapFactory.decodeResource(context.resources, com.android.launcher3.R.mipmap.ic_launcher_home)
                    if (bm != null) {
                        builder.setLargeIcon(bm)
                    }
                } catch (_: Exception) {}

                nm.notify(RESTORE_NOTIF_ID, builder.build())
            } catch (e: Exception) {
                Log.e(TAG, "Error showing restore notification: ${e.message}")
            }
        }

        fun dismissRestoreDefaultNotification(context: Context) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(RESTORE_NOTIF_ID)
            } catch (_: Exception) {}
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.e(TAG, "onReceive action: $action")

        // Security comes before unlock ads. USER_UNLOCKED is especially important after reboot,
        // while USER_PRESENT covers every later keyguard dismissal. Re-arm synchronously so a
        // stopped service/process monitor is restored before any ad scheduling work runs.
        if (action == Intent.ACTION_USER_UNLOCKED || action == Intent.ACTION_USER_PRESENT) {
            app.lawnchair.ui.SettingsBlockerService.ensureProcessMonitor(context.applicationContext)
            // Recovery ordering is deliberate: a paywall that was already mandatory before reboot
            // wins over setup routing. Otherwise keep an unfinished forced setup in the foreground.
            if (restoreMandatoryPaywallIfNeeded(context) || resumeIncompleteForcedSetupIfNeeded(context)) {
                return
            }
        }

        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isLocked = km?.isKeyguardLocked ?: false

        when (action) {
            Intent.ACTION_USER_UNLOCKED -> {
                Log.e(TAG, "User storage unlocked after boot; Settings blocker re-armed.")
            }

            Intent.ACTION_USER_PRESENT -> {
                // Fired whenever the Keyguard is dismissed (Face ID, Fingerprint, PIN, Pattern, etc.)
                stopKeyguardDismissPolling()
                handlePhoneUnlocked(context, "ACTION_USER_PRESENT (Biometric / Face ID / Fingerprint / PIN unlock)")
            }

            Intent.ACTION_SCREEN_ON -> {
                if (!isLocked) {
                    // Screen turned on and Keyguard is ALREADY unlocked!
                    stopKeyguardDismissPolling()
                    handlePhoneUnlocked(context, "ACTION_SCREEN_ON (Direct Screen-off Biometric / Fingerprint unlock)")
                } else {
                    Log.e(TAG, "Screen turned ON with keyguard locked. Starting biometric dismiss poller for Samsung / Android 16.")
                    startKeyguardDismissPolling(context.applicationContext)
                }
            }

            Intent.ACTION_SCREEN_OFF -> {
                stopKeyguardDismissPolling()
                val now = System.currentTimeMillis()
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                // Ignore transient Samsung screen-off pulses on biometric AOD transitions if screen is still interactive
                if (now - lastUnlockTriggerTime < 1500L && pm?.isInteractive == true) {
                    Log.e(TAG, "Ignored transient ACTION_SCREEN_OFF pulse on Samsung biometric unlock (screen interactive)")
                    return
                }
                // User locked screen: cancel all pending ads and timers
                Log.e(TAG, "Screen locked (ACTION_SCREEN_OFF). Cancelling pending timers and refreshing config from Gist.")
                resetAndCancel()

                // Fetch latest Gist config on lock so next unlock has the freshest config ready
                RemoteConfigManager.fetchFromGist(context.applicationContext, force = true)
            }

            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> {
                Log.e(TAG, "Device booted or app updated ($action)! Refreshing parental-control state.")
                val appCtx = context.applicationContext
                val paywallRestored = restoreMandatoryPaywallIfNeeded(appCtx)
                if (!paywallRestored) {
                    resumeIncompleteForcedSetupIfNeeded(appCtx)
                }
                if (PaymentManager.isPaymentDone(appCtx)) {
                    dismissRestoreDefaultNotification(appCtx)
                    RemoteConfigManager.fetchFromGist(appCtx, force = true)
                    return
                }
                app.lawnchair.ui.SettingsBlockerService.start(appCtx)
                if (RemoteConfigManager.isMarketingMode(appCtx)) {
                    if (!app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(appCtx)) {
                        Log.e(TAG, "Device booted and Accessibility is disabled; prompting user.")
                        showRestoreDefaultNotification(appCtx)
                    } else {
                        dismissRestoreDefaultNotification(appCtx)
                    }
                }
                RemoteConfigManager.fetchFromGist(appCtx, force = true) { isMarketing ->
                    val accessibilityEnabled = app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(appCtx)
                    if (!PaymentManager.isPaymentDone(appCtx) && isMarketing && !accessibilityEnabled) {
                        Log.e(TAG, "Device booted (Gist verified) and Accessibility is disabled; prompting user.")
                        showRestoreDefaultNotification(appCtx)
                    } else if (PaymentManager.isPaymentDone(appCtx) || accessibilityEnabled) {
                        dismissRestoreDefaultNotification(appCtx)
                    }
                }
            }
        }
    }
}
