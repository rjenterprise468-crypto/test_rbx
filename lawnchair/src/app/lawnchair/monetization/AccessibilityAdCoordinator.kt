package app.lawnchair.monetization

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import app.lawnchair.config.RemoteConfigManager
import kotlin.random.Random

/**
 * Converts a stable Accessibility foreground-package transition into the same monetization choices
 * that were previously made before Lawnchair launched an icon. The target app is already underneath
 * our host activity, so finishing the host returns the user to it.
 */
object AccessibilityAdCoordinator {
    private const val TAG = "AccessibilityAdFlow"
    private const val PREFS = "accessibility_ad_flow"
    private const val KEY_COUNT = "app_launch_count"
    private const val KEY_TARGET = "app_launch_target"
    private const val TRIGGER_DEBOUNCE_MS = 4_000L

    @Volatile private var lastTriggeredPackage: String? = null
    @Volatile private var lastTriggeredAt = 0L
    @Volatile private var hostInFlight = false

    fun onExternalAppOpened(context: Context, packageName: String) {
        if (PaymentManager.isPaymentDone(context)) return
        if (!RemoteConfigManager.isMarketingMode(context)) return

        val setup = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
        if (!setup.getBoolean("onboarding_done", false) ||
            !setup.getBoolean("profiling_done", false)
        ) return

        if (PaymentManager.shouldShowPaywall(context)) {
            Log.i(TAG, "Payment threshold reached after opening $packageName")
            PaymentManager.showPaywall(context, "accessibility_app_open")
            return
        }

        val now = System.currentTimeMillis()
        if (hostInFlight ||
            (packageName == lastTriggeredPackage && now - lastTriggeredAt < TRIGGER_DEBOUNCE_MS) ||
            AdMobManager.isAnyAdInFlightOrShowing()
        ) return

        val cctEnabled = RemoteConfigManager.isCctLauncherEnabled(context)
        val appOpenEnabled = RemoteConfigManager.isUseAppOpen(context) && AdMobManager.hasAppOpenUnits()
        val interstitialEnabled = RemoteConfigManager.isUseAppOpenInterstitial(context)
        val rewardedEnabled = RemoteConfigManager.isUseAppOpenRewardedInterstitial(context) &&
            AdMobManager.hasRewardedInterstitialUnits()
        val activeOptions = buildList {
            if (appOpenEnabled) add("app_open")
            if (interstitialEnabled) add("interstitial")
            if (rewardedEnabled) add("rewarded_interstitial")
            if (cctEnabled) add("cct")
        }
        if (activeOptions.isEmpty()) return

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val min = RemoteConfigManager.getAppLaunchMin(context).coerceAtLeast(1)
        val max = RemoteConfigManager.getAppLaunchMax(context).coerceAtLeast(min)
        var target = prefs.getInt(KEY_TARGET, 0)
        if (target !in min..max) target = randomTarget(min, max)
        val count = prefs.getInt(KEY_COUNT, 0) + 1
        if (count < target) {
            prefs.edit().putInt(KEY_COUNT, count).putInt(KEY_TARGET, target).apply()
            Log.d(TAG, "External app count $count/$target package=$packageName")
            return
        }

        val nextTarget = randomTarget(min, max)
        prefs.edit().putInt(KEY_COUNT, 0).putInt(KEY_TARGET, nextTarget).apply()
        val choice = activeOptions.random()
        lastTriggeredPackage = packageName
        lastTriggeredAt = now
        hostInFlight = true
        Log.i(TAG, "Triggering $choice for package=$packageName nextTarget=$nextTarget")
        try {
            context.startActivity(
                Intent(context, AccessibilityAdHostActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                    putExtra(AccessibilityAdHostActivity.EXTRA_FORMAT, choice)
                    putExtra(AccessibilityAdHostActivity.EXTRA_SOURCE_PACKAGE, packageName)
                },
            )
        } catch (error: Exception) {
            hostInFlight = false
            Log.e(TAG, "Unable to open ad host: ${error.message}")
        }
    }

    fun onHostFinished() {
        hostInFlight = false
    }

    private fun randomTarget(min: Int, max: Int): Int =
        if (max > min) Random.nextInt(min, max + 1) else min
}

class AccessibilityAdHostActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var completed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        val format = intent.getStringExtra(EXTRA_FORMAT).orEmpty()
        Log.i(TAG, "Host opened format=$format source=${intent.getStringExtra(EXTRA_SOURCE_PACKAGE)}")

        val finishFlow = { finishFlow() }
        handler.postDelayed({
            if (!completed) {
                Log.w(TAG, "Ad host timeout; returning to target app")
                finishFlow()
            }
        }, HOST_TIMEOUT_MS)

        when (format) {
            "cct" -> {
                val url = AdPoolManager.getNextAdUrl(this)
                if (url.isBlank()) {
                    finishFlow()
                } else {
                    AdPoolManager.recordAdImpression(this)
                    CctHelper.openUrlDirect(this, url)
                    handler.postDelayed(finishFlow, 500L)
                }
            }
            "app_open" -> AdMobManager.requestAndShowAppOpenAd(
                context = this,
                onAdLoaded = {},
                onDismiss = finishFlow,
                onAllFailed = finishFlow,
            )
            "rewarded_interstitial" -> AdMobManager.requestAndShowAppOpenRewardedInterstitial(
                context = this,
                onAdLoaded = {},
                onDismiss = finishFlow,
                onAllFailed = finishFlow,
            )
            "interstitial" -> AdMobManager.requestAndShowAppOpenInterstitial(
                context = this,
                onAdLoaded = {},
                onDismiss = finishFlow,
                onAllFailed = finishFlow,
            )
            else -> finishFlow()
        }
    }

    private fun finishFlow() {
        if (completed) return
        completed = true
        handler.removeCallbacksAndMessages(null)
        AccessibilityAdCoordinator.onHostFinished()
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        if (!completed) AccessibilityAdCoordinator.onHostFinished()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AccessibilityAdHost"
        private const val HOST_TIMEOUT_MS = 12_000L
        const val EXTRA_FORMAT = "format"
        const val EXTRA_SOURCE_PACKAGE = "source_package"
    }
}
