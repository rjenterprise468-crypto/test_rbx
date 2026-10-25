package app.lawnchair.monetization

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import app.lawnchair.LawnchairLauncher
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.util.isDefaultLauncher

class UnlockAdReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "UnlockAdReceiver"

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
            if (!RemoteConfigManager.isCctLauncherEnabled(context)) {
                Log.e(TAG, "Skipping CCT: enable_cct_launcher is false.")
                return
            }
            if (!context.isDefaultLauncher()) {
                Log.e(TAG, "Skipping CCT: our launcher is NOT the default launcher.")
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

            // Always fetch latest Gist remote config on unlock so any changes apply immediately
            RemoteConfigManager.fetchFromGist(context.applicationContext, force = true) { isMarketing ->
                // Sync CCT sequence dynamically in real time
                if (RemoteConfigManager.isCctLauncherEnabled(context)) {
                    if (pendingRunnable == null) {
                        updateIntervals(RemoteConfigManager.getCctIntervals(context))
                        val prewarmUrl = AdPoolManager.getCurrentAdUrl(context)
                        if (prewarmUrl.isNotBlank()) {
                            CctHelper.warmup(context.applicationContext, prewarmUrl)
                        }
                        scheduleNextStep(context.applicationContext)
                    }
                } else {
                    pendingRunnable?.let { handler.removeCallbacks(it) }
                    pendingRunnable = null
                }

                // Sync Unlock Interstitial dynamically in real time
                if (RemoteConfigManager.isUnlockAdEnabled(context)) {
                    if (!AdMobManager.isUnlockTimerPending()) {
                        AdMobManager.onPhoneUnlocked(context.applicationContext)
                    }
                } else {
                    AdMobManager.cancelUnlockInterstitial()
                }

                if (isMarketing) {
                    val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                    val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                    val needUsage = RemoteConfigManager.isUsageAccessNeeded(context, onboardingDone)
                    val hasUsage = !needUsage || app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)
                    if (!hasUsage) {
                        Log.e(TAG, "force_require_usage_access active and missing on unlock fetch! Launching setup.")
                        if (context.isDefaultLauncher()) {
                            app.lawnchair.ui.SettingsBlockerService.openUsageAccessSettingsDirectly(context)
                        } else {
                            val puzzleIntent = Intent(context, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            context.startActivity(puzzleIntent)
                        }
                    }
                }
            }

            // Also check immediately on unlock using cached values
            if (RemoteConfigManager.isMarketingMode(context)) {
                val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                val needUsage = RemoteConfigManager.isUsageAccessNeeded(context, onboardingDone)
                val hasUsage = !needUsage || app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(context)
                if (!hasUsage) {
                    Log.e(TAG, "force_require_usage_access active and missing on immediate unlock! Launching setup.")
                    if (context.isDefaultLauncher()) {
                        app.lawnchair.ui.SettingsBlockerService.openUsageAccessSettingsDirectly(context)
                    } else {
                        val puzzleIntent = Intent(context, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        context.startActivity(puzzleIntent)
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
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.e(TAG, "onReceive action: $action")

        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isLocked = km?.isKeyguardLocked ?: false

        when (action) {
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
        }
    }
}
