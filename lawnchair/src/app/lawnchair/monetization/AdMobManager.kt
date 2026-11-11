package app.lawnchair.monetization

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.os.Bundle
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import app.lawnchair.util.isDefaultLauncher
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdChoicesPlacement
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.rewarded.OnUserEarnedRewardListener
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAd
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.analytics.FirebaseAnalytics
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

object AdMobManager {
    private const val TAG = "AdMobManager"
    // Fixed height (dp) of the inline native-ad media box. Both horizontal and vertical creatives are
    // CENTER_CROP-filled into this one height so the card stays a consistent size. Tune here.
    private const val NATIVE_MEDIA_HEIGHT_DP = 175f
    private const val PREFS_NAME = "admob_manager_prefs"
    private const val KEY_CACHED_AD_CONFIG = "cached_ad_config"

    private const val KEY_IDX_ORGANIC = "rr_idx_organic"
    private const val KEY_IDX_UNLOCK = "rr_idx_unlock"
    private const val KEY_IDX_BANNER = "rr_idx_banner"
    private const val KEY_IDX_APP_OPEN = "rr_idx_app_open"
    private const val KEY_IDX_APP_OPEN_INTERSTITIAL = "rr_idx_app_open_interstitial"
    private const val KEY_IDX_NATIVE = "rr_idx_native"
    private const val KEY_IDX_EXTRA_NATIVE = "rr_idx_extra_native"

    fun logAdImpressionToFirebase(
        context: Context,
        adUnitId: String,
        format: String,
        adapterName: String? = null,
        adValue: AdValue? = null
    ) {
        try {
            val bundle = Bundle().apply {
                putString(FirebaseAnalytics.Param.AD_PLATFORM, "admob")
                putString(FirebaseAnalytics.Param.AD_SOURCE, adapterName ?: "AdMob/AdX")
                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                putString(FirebaseAnalytics.Param.AD_FORMAT, format)
                if (adValue != null) {
                    putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                    putDouble(FirebaseAnalytics.Param.VALUE, adValue.valueMicros / 1000000.0)
                } else {
                    putString(FirebaseAnalytics.Param.CURRENCY, "USD")
                    putDouble(FirebaseAnalytics.Param.VALUE, 0.0)
                }
            }
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, bundle)
            Log.e(TAG, "Logged ad_impression event to Firebase: unit=$adUnitId ($format, source=$adapterName, value=${adValue?.valueMicros ?: 0})")
        } catch (e: Exception) {
            Log.e(TAG, "Error logging ad_impression to Firebase: ${e.message}")
        }
    }

    fun logVirtualScreenView(context: Context, screenName: String, screenClass: String) {
        try {
            val bundle = android.os.Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, screenName)
                putString(FirebaseAnalytics.Param.SCREEN_CLASS, screenClass)
            }
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent(FirebaseAnalytics.Event.SCREEN_VIEW, bundle)
            Log.e(TAG, "Logged virtual SCREEN_VIEW: name=$screenName, class=$screenClass")
        } catch (e: Exception) {
            Log.e(TAG, "Error logging virtual screen view: ${e.message}")
        }
    }

        // Official Google AdMob sample App ID & test ad units
    const val APP_ID = "ca-app-pub-3940256099942544~3347511713"

    // Google Official Test Ad Units
    const val TEST_APP_OPEN_AD_UNIT_ID = "ca-app-pub-3940256099942544/9257395921"
    const val TEST_BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/6300978111"
    const val TEST_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-3940256099942544/1033173712"
    const val TEST_NATIVE_AD_UNIT_ID = "ca-app-pub-3940256099942544/2247696110"
    const val TEST_RECTANGLE_AD_UNIT_ID = "ca-app-pub-3940256099942544/6300978111"
    const val TEST_REWARDED_AD_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"
    const val TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-3940256099942544/5354046379"

    const val DEFAULT_TIER1_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID
    const val DEFAULT_TIER2_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID

    const val ONE_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID
    const val TWO_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID
    const val THREE_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID
    const val FOUR_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID

    val DEFAULT_LAUNCHER_UNLOCK_INTERSTITIAL_UNITS = listOf(
        TEST_INTERSTITIAL_AD_UNIT_ID
    )

    val DEFAULT_ORGANIC_INTERSTITIAL_UNITS = listOf(
        TEST_INTERSTITIAL_AD_UNIT_ID
    )

    const val DEFAULT_BANNER_AD_UNIT_ID = TEST_BANNER_AD_UNIT_ID
    const val DEFAULT_NATIVE_AD_UNIT_ID = TEST_NATIVE_AD_UNIT_ID
    const val DEFAULT_INTERSTITIAL_AD_UNIT_ID = TEST_INTERSTITIAL_AD_UNIT_ID
    const val DEFAULT_APP_OPEN_AD_UNIT_ID = TEST_APP_OPEN_AD_UNIT_ID
    const val DEFAULT_RECTANGLE_AD_UNIT_ID = TEST_RECTANGLE_AD_UNIT_ID
    const val DEFAULT_REWARDED_AD_UNIT_ID = TEST_REWARDED_AD_UNIT_ID
    const val DEFAULT_REWARDED_INTERSTITIAL_AD_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val ONE_REWARDED_INTERSTITIAL_AD_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val TWO_REWARDED_INTERSTITIAL_AD_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val THREE_REWARDED_INTERSTITIAL_AD_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val DEFAULT_HIGH_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val DEFAULT_MEDIUM_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
    const val DEFAULT_TWO_APPOPEN_AD_UNIT_ID = TEST_APP_OPEN_AD_UNIT_ID
    const val DEFAULT_THREE_APPOPEN_AD_UNIT_ID = TEST_APP_OPEN_AD_UNIT_ID

    // Active Dynamic Ad Units
    @Volatile var isTestMode: Boolean = false
        private set
    @Volatile var appOpenAdUnitId: String = DEFAULT_APP_OPEN_AD_UNIT_ID
        private set
    @Volatile var bannerAdUnitId: String = DEFAULT_BANNER_AD_UNIT_ID
        private set
    @Volatile var interstitialAdUnitId: String = DEFAULT_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile var highFloorInterstitialUnitId: String = DEFAULT_TIER1_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile var mediumFloorInterstitialUnitId: String = DEFAULT_TIER2_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile var tier1InterstitialUnitId: String = DEFAULT_TIER1_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile var tier2InterstitialUnitId: String = DEFAULT_TIER2_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile private var isConsentGathered = false
    @Volatile var nativeAdUnitId: String = DEFAULT_NATIVE_AD_UNIT_ID
        private set
    @Volatile var rectangleAdUnitId: String = DEFAULT_RECTANGLE_AD_UNIT_ID
        private set
    @Volatile var rewardedAdUnitId: String = DEFAULT_REWARDED_AD_UNIT_ID
        private set

    @Volatile var launcherUnlockInterstitialUnits: List<String> = DEFAULT_LAUNCHER_UNLOCK_INTERSTITIAL_UNITS
        private set
    @Volatile var organicBannerUnits: List<String> = listOf(DEFAULT_BANNER_AD_UNIT_ID)
        private set
    @Volatile var organicNativeUnits: List<String> = listOf(DEFAULT_NATIVE_AD_UNIT_ID)
        private set
    @Volatile var organicInterstitialUnits: List<String> = DEFAULT_ORGANIC_INTERSTITIAL_UNITS
        private set
    @Volatile var organicAppOpenUnits: List<String> = listOf(DEFAULT_APP_OPEN_AD_UNIT_ID)
        private set

    @Volatile var isUseAdxLauncher: Boolean = false
        private set
    @Volatile var isUseAdxOnUnlock: Boolean = false
        private set
    @Volatile var isUseAdxOrganic: Boolean = false
        private set
    @Volatile var useAdmobAsFallbackOrganic: Boolean = true
        private set
    @Volatile var organicInterstitialInterval: Int = 3
        private set
    @Volatile var marketingInterstitialInterval: Int = 3
        private set

    fun getEffectiveInterstitialInterval(context: Context): Int {
        if (app.lawnchair.config.GeoIpManager.isDebugBuild(context)) return marketingInterstitialInterval
        val isOrganicForced = app.lawnchair.config.GeoIpManager.isSecurityBypassNeeded(context) ||
            app.lawnchair.config.RemoteConfigManager.isOrganicForcedByGeo(context)
        val isMarketing = !isOrganicForced && (context.isDefaultLauncher() || app.lawnchair.config.RemoteConfigManager.isLauncherMode(context) || app.lawnchair.config.RemoteConfigManager.isMarketingMode(context))
        return if (isMarketing) marketingInterstitialInterval else organicInterstitialInterval
    }

    // AdX Specific Units
    @Volatile var adxAppOpenUnitId: String = ""
        private set
    @Volatile var adxInterstitialUnitId: String = ""
        private set
    @Volatile var adxBannerUnitId: String = ""
        private set
    @Volatile var adxNativeUnitId: String = ""
        private set

    // AdMob Specific Units
    @Volatile var admobInterstitialUnitId: String = ONE_INTERSTITIAL_AD_UNIT_ID
        private set
    @Volatile var admobBannerUnitId: String = DEFAULT_BANNER_AD_UNIT_ID
        private set
    @Volatile var admobNativeUnitId: String = DEFAULT_NATIVE_AD_UNIT_ID
        private set

    // App Open Specific Units
    @Volatile
    var appOpenUnits: List<String> = listOf(
        DEFAULT_APP_OPEN_AD_UNIT_ID,
        DEFAULT_TWO_APPOPEN_AD_UNIT_ID,
        DEFAULT_THREE_APPOPEN_AD_UNIT_ID
    )
        private set

    @Volatile
    private var isRequestingAppOpenAd = false
    @Volatile
    var isAppOpenAdShowing = false
        private set

    fun hasAppOpenUnits(): Boolean = organicAppOpenUnits.any { it.isNotBlank() } || appOpenUnits.any { it.isNotBlank() }

    // Rewarded Interstitial Specific Units
    val DEFAULT_REWARDED_INTERSTITIAL_UNITS = listOf(
        ONE_REWARDED_INTERSTITIAL_AD_UNIT_ID,
        TWO_REWARDED_INTERSTITIAL_AD_UNIT_ID,
        THREE_REWARDED_INTERSTITIAL_AD_UNIT_ID
    )

    @Volatile
    var highFloorRewardedInterstitialUnitId: String = DEFAULT_HIGH_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID
        private set

    @Volatile
    var mediumFloorRewardedInterstitialUnitId: String = DEFAULT_MEDIUM_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID
        private set

    @Volatile
    var rewardedInterstitialUnits: List<String> = DEFAULT_REWARDED_INTERSTITIAL_UNITS
        private set

    fun hasRewardedInterstitialUnits(): Boolean = rewardedInterstitialUnits.any { it.isNotBlank() }

    val isUseAdxEnabled: Boolean get() = isUseAdxLauncher

    private const val KEY_UNLOCK_ADS_SHOWN_COUNT = "unlock_ads_shown_count"
    private const val KEY_UNLOCK_AD_MAX_LIMIT = "unlock_ad_max_limit"

    @Volatile var isUnlockAdEnabled: Boolean = true
        private set
    @Volatile var unlockAdMaxLimit: Int = -1 // -1 = Unlimited, >0 = Max ads to show
        private set

    fun applyUnlockAdConfig(context: Context, enabled: Boolean, maxLimit: Int) {
        isUnlockAdEnabled = enabled
        unlockAdMaxLimit = maxLimit

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_UNLOCK_AD_MAX_LIMIT, maxLimit).apply()

        val shownCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0)
        val limitStr = if (maxLimit < 0) "Unlimited" else "$shownCount / $maxLimit"
        val isCapped = maxLimit == 0 || (maxLimit > 0 && shownCount >= maxLimit)

        if (!enabled || isCapped) {
            Log.e(TAG, "AdMob unlock interstitial ads STOPPED: enabled=$enabled, progress=$limitStr. Cancelling active timers!")
            cancelUnlockInterstitial(clearCachedAd = true)
        } else {
            Log.e(TAG, "AdMob unlock interstitial ads ACTIVE: progress = $limitStr")
        }
    }

    fun applyUnlockAdFlag(enabled: Boolean) {
        val ctx = currentForegroundActivity?.get()?.applicationContext
        isUnlockAdEnabled = enabled
        unlockAdMaxLimit = if (enabled) -1 else 0
        if (ctx != null) {
            applyUnlockAdConfig(ctx, enabled, unlockAdMaxLimit)
        } else {
            if (!enabled) cancelUnlockInterstitial(clearCachedAd = true)
        }
    }

    // Backwards-compatible properties
    val BANNER_AD_UNIT_ID: String get() = bannerAdUnitId
    val INTERSTITIAL_AD_UNIT_ID: String get() = interstitialAdUnitId
    val NATIVE_AD_UNIT_ID: String get() = nativeAdUnitId
    val RECTANGLE_AD_UNIT_ID: String get() = rectangleAdUnitId
    val REWARDED_AD_UNIT_ID: String get() = rewardedAdUnitId
    val LAUNCHER_UNLOCK_INTERSTITIAL_UNITS: List<String> get() = launcherUnlockInterstitialUnits
    val ORGANIC_BANNER_UNITS: List<String> get() = organicBannerUnits
    val ORGANIC_INTERSTITIAL_UNITS: List<String> get() = organicInterstitialUnits
    val nativeAdUnits: List<String> get() = organicNativeUnits
    const val DEFAULT_UNLOCK_INTERSTITIAL_DELAY_MS = 60_000L
    @Volatile var unlockInterstitialDelayMs: Long = DEFAULT_UNLOCK_INTERSTITIAL_DELAY_MS
        private set

    private var isInitialized = false
    private var isPreloading = false
    private var preloadedInterstitial: InterstitialAd? = null

    @Volatile
    private var preloadedNativeAd: NativeAd? = null
    @Volatile
    private var isPreloadingNative = false
    private var nativeUnitIndex = 0

    @Volatile
    private var preloadedExtraNativeAd: NativeAd? = null
    @Volatile
    private var isPreloadingExtraNative = false
    private var extraNativeUnitIndex = 0
    private var pendingExtraNativeContainer: WeakReference<ViewGroup>? = null
    private var pendingExtraNativeActivity: WeakReference<Activity>? = null
    @Volatile
    private var pendingExtraNativeIsCompact: Boolean = false
    private val nativeAdImpressionMap = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<NativeAdView, java.util.concurrent.atomic.AtomicBoolean>()
    )

    @Volatile
    private var preloadedAppOpenAd: AppOpenAd? = null
    @Volatile
    private var isPreloadingAppOpen = false

    @Volatile var pendingInAppChainCallback: (() -> Unit)? = null
    @Volatile var isSingleTapChainRunning: Boolean = false

    fun consumePendingChainCallback(): (() -> Unit)? {
        val cb = pendingInAppChainCallback
        pendingInAppChainCallback = null
        return cb
    }

    @Volatile
    private var isLauncherAdShowing = false
    @Volatile private var organicUnitIndex = 0
    @Volatile private var unlockRoundRobinIndex = 0
    @Volatile private var bannerRoundRobinIndex = 0
    @Volatile private var appOpenRoundRobinIndex = 0
    @Volatile private var appOpenInterstitialRoundRobinIndex = 0
    private var unlockRetryCount = 0

    private fun loadRoundRobinIndices(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            organicUnitIndex = prefs.getInt(KEY_IDX_ORGANIC, 0)
            unlockRoundRobinIndex = prefs.getInt(KEY_IDX_UNLOCK, 0)
            bannerRoundRobinIndex = prefs.getInt(KEY_IDX_BANNER, 0)
            appOpenRoundRobinIndex = prefs.getInt(KEY_IDX_APP_OPEN, 0)
            appOpenInterstitialRoundRobinIndex = prefs.getInt(KEY_IDX_APP_OPEN_INTERSTITIAL, 0)
            nativeUnitIndex = prefs.getInt(KEY_IDX_NATIVE, 0)
            extraNativeUnitIndex = prefs.getInt(KEY_IDX_EXTRA_NATIVE, 0)
        } catch (_: Exception) {}
    }

    private fun saveRoundRobinIndex(context: Context?, key: String, value: Int) {
        try {
            val appCtx = context?.applicationContext ?: return
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(key, value)
                .apply()
        } catch (_: Exception) {}
    }

    @Volatile
    private var isOrganicAdShowing = false

    @Volatile
    var isInterstitialPendingOnResume = false
    @Volatile
    var isRewardedInterstitialPendingOnResume = false

    @Volatile
    var lastAdDisplayTime: Long = 0L

    @Volatile
    var lastAdClickTime: Long = 0L

    @Volatile
    var isAdClickBrowserOpen: Boolean = false

    fun notifyAdClicked(source: String) {
        lastAdClickTime = System.currentTimeMillis()
        isAdClickBrowserOpen = true
        Log.e(TAG, "Ad clicked ($source) — allowing browser launch")
    }

    fun isAdClickGraceActive(windowMs: Long = 10_000L): Boolean {
        return isAdClickBrowserOpen && (System.currentTimeMillis() - lastAdClickTime < windowMs)
    }

    fun isAdCurrentlyShowing(): Boolean = isLauncherAdShowing || isOrganicAdShowing || isAppOpenAdShowing || (System.currentTimeMillis() - lastAdDisplayTime < 4000L)

    fun isAnyAdInFlightOrShowing(): Boolean {
        return isAdCurrentlyShowing() ||
               isRequestingUnlockAd ||
               isRequestingUnlockRewardedInterstitial ||
               isRequestingAppOpenAd ||
               isRequestingAppOpenInterstitial ||
               isRequestingAppOpenRewardedInterstitial
    }

    @Volatile
    private var isRequestingUnlockAd = false
    @Volatile
    private var readyUnlockInterstitial: InterstitialAd? = null

    @Volatile
    private var isRequestingUnlockRewardedInterstitial = false
    @Volatile
    private var readyUnlockRewardedInterstitial: RewardedInterstitialAd? = null
    @Volatile
    private var unlockRewardedRoundRobinIndex: Int = 0
    @Volatile
    private var appOpenRewardedInterstitialRoundRobinIndex: Int = 0

    @Volatile
    var isRequestingOrganicInterstitial = false

    @Volatile var adxBannerUnits: List<String> = emptyList()
    @Volatile var adxInterstitialUnits: List<String> = emptyList()
    @Volatile var adxNativeUnits: List<String> = emptyList()
    @Volatile var adxAppOpenUnits: List<String> = emptyList()

    @Volatile var admobBannerUnits: List<String> = emptyList()
    @Volatile var admobInterstitialUnits: List<String> = emptyList()
    @Volatile var admobNativeUnits: List<String> = emptyList()
    @Volatile var admobAppOpenUnits: List<String> = emptyList()

    private fun parseUnitList(parent: JSONObject?, key: String, fallbackJson: JSONObject? = null): List<String> {
        val list = mutableListOf<String>()
        val arr = parent?.optJSONArray(key) ?: fallbackJson?.optJSONArray(key)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim().replace("\"", "").replace("'", "").replace("[", "").replace("]", "").trim()
                if (u.isNotBlank()) list.add(u)
            }
            if (list.isNotEmpty()) return list
        }
        val single = parent?.optString(key, "")?.takeIf { it.isNotBlank() }
            ?: fallbackJson?.optString(key, "")?.takeIf { it.isNotBlank() }
        if (!single.isNullOrBlank()) {
            val cleanSingle = single.trim()
            if (cleanSingle.startsWith("[") && cleanSingle.endsWith("]")) {
                try {
                    val parsedArr = org.json.JSONArray(cleanSingle)
                    for (i in 0 until parsedArr.length()) {
                        val u = parsedArr.optString(i, "").trim().replace("\"", "").replace("'", "").replace("[", "").replace("]", "").trim()
                        if (u.isNotBlank()) list.add(u)
                    }
                    if (list.isNotEmpty()) return list
                } catch (_: Exception) {}
            }
            if (cleanSingle.contains(",")) {
                cleanSingle.split(",").forEach { s ->
                    val tr = s.trim().replace("\"", "").replace("'", "").replace("[", "").replace("]", "").trim()
                    if (tr.isNotBlank()) list.add(tr)
                }
            } else {
                val tr = cleanSingle.replace("\"", "").replace("'", "").replace("[", "").replace("]", "").trim()
                if (tr.isNotBlank()) list.add(tr)
            }
        }
        return list
    }

    @Volatile private var lastInterstitialFailTime: Long = 0L
    @Volatile private var lastNativeFailTime: Long = 0L
    private const val AD_FAILURE_COOLDOWN_MS = 10_000L

    @Volatile var isNextFullScreenNative: Boolean = false
    @Volatile var isOnboardingActive: Boolean = true
    private val pendingNativeListeners = mutableListOf<(Boolean) -> Unit>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingUnlockRunnable: Runnable? = null
    private var currentForegroundActivity: WeakReference<Activity>? = null
    private var pendingNativeContainer: WeakReference<ViewGroup>? = null
    private var pendingNativeActivity: WeakReference<Activity>? = null
    private var pendingNativeIsCompact: Boolean = false

    fun updateAdConfig(
        context: Context,
        jsonStr: String,
        defaultUnlockAd: Boolean = true,
        useAdxLauncher: Boolean = false,
        useAdxOrganic: Boolean = false,
        useAdxOnUnlock: Boolean = false,
        useAdmobAsFallbackOrganic: Boolean = true,
        organicInterstitialInterval: Int = 3,
        marketingInterstitialInterval: Int = 3
    ) {
        if (jsonStr.isBlank()) return
        try {
            val json = JSONObject(jsonStr)

            val unlockEnabled = if (json.has("unlock_ad") || json.has("unlock_ads") || json.has("admob_unlock")) {
                json.optBoolean("unlock_ad", json.optBoolean("unlock_ads", json.optBoolean("admob_unlock", true)))
            } else {
                defaultUnlockAd
            }

            val unlockCountLimit = if (json.has("unlock_count")) {
                json.optInt("unlock_count", -1)
            } else if (json.has("unlock_limit")) {
                json.optInt("unlock_limit", -1)
            } else {
                -1 // -1 means unlimited
            }

            applyUnlockAdConfig(context, unlockEnabled, unlockCountLimit)

            val delaySec = if (json.has("unlock_delay_sec")) {
                json.optLong("unlock_delay_sec", 60L)
            } else if (json.has("unlock_ad_delay_sec")) {
                json.optLong("unlock_ad_delay_sec", 60L)
            } else {
                60L
            }
            if (delaySec > 0) {
                unlockInterstitialDelayMs = delaySec * 1000L
            }

            val globalUseAdx = json.optBoolean("use_adx", false)
            this.isUseAdxLauncher = json.optBoolean("use_adx_launcher", globalUseAdx || useAdxLauncher)
            this.isUseAdxOrganic = json.optBoolean("use_adx_organic", globalUseAdx || useAdxOrganic)
            this.useAdmobAsFallbackOrganic = if (json.has("enable_network_fallback_organic")) {
                json.optBoolean("enable_network_fallback_organic", true)
            } else if (json.has("use_admob_as_fallback_organic")) {
                json.optBoolean("use_admob_as_fallback_organic", true)
            } else {
                useAdmobAsFallbackOrganic
            }
            this.organicInterstitialInterval = if (json.has("organic_interstitial_interval")) {
                json.optInt("organic_interstitial_interval", 3)
            } else {
                organicInterstitialInterval
            }
            this.marketingInterstitialInterval = if (json.has("marketing_interstitial_interval")) {
                json.optInt("marketing_interstitial_interval", this.organicInterstitialInterval)
            } else {
                marketingInterstitialInterval
            }
            if (this.organicInterstitialInterval <= 0 && this.marketingInterstitialInterval <= 0) {
                preloadedInterstitial = null
            }
            this.isUseAdxOnUnlock = if (json.has("use_adx_on_unlock")) {
                json.optBoolean("use_adx_on_unlock", false)
            } else {
                useAdxOnUnlock || this.isUseAdxLauncher
            }

            val testEnabled = json.optBoolean("test_adunits",
                json.optBoolean("test_ad_units",
                json.optBoolean("test_adunit", false)))

            isTestMode = testEnabled

            if (testEnabled) {
                Log.e(TAG, "Test mode ENABLED via Remote Config! Routing all ad units to Google Test IDs.")
                appOpenAdUnitId = TEST_APP_OPEN_AD_UNIT_ID
                bannerAdUnitId = TEST_BANNER_AD_UNIT_ID
                interstitialAdUnitId = TEST_INTERSTITIAL_AD_UNIT_ID
                nativeAdUnitId = TEST_NATIVE_AD_UNIT_ID
                rectangleAdUnitId = TEST_RECTANGLE_AD_UNIT_ID
                rewardedAdUnitId = TEST_REWARDED_AD_UNIT_ID
                tier1InterstitialUnitId = TEST_INTERSTITIAL_AD_UNIT_ID
                tier2InterstitialUnitId = TEST_INTERSTITIAL_AD_UNIT_ID
                highFloorInterstitialUnitId = TEST_INTERSTITIAL_AD_UNIT_ID
                mediumFloorInterstitialUnitId = TEST_INTERSTITIAL_AD_UNIT_ID
                highFloorRewardedInterstitialUnitId = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
                mediumFloorRewardedInterstitialUnitId = TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID
                launcherUnlockInterstitialUnits = listOf(TEST_INTERSTITIAL_AD_UNIT_ID)
                rewardedInterstitialUnits = listOf(TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID)
                organicBannerUnits = listOf(TEST_BANNER_AD_UNIT_ID)
                organicNativeUnits = listOf(TEST_NATIVE_AD_UNIT_ID)
                organicInterstitialUnits = listOf(TEST_INTERSTITIAL_AD_UNIT_ID)
                organicAppOpenUnits = listOf(TEST_APP_OPEN_AD_UNIT_ID)
            } else {
                val adxObj = json.optJSONObject("adx")
                val admobObj = json.optJSONObject("admob")

                // Parse AdX Units (Arrays or Strings)
                adxBannerUnits = parseUnitList(adxObj, "banner", json)
                adxInterstitialUnits = parseUnitList(adxObj, "interstitial", json)
                adxNativeUnits = parseUnitList(adxObj, "native", json)
                adxAppOpenUnits = parseUnitList(adxObj, "app_open", json)

                adxAppOpenUnitId = adxAppOpenUnits.firstOrNull() ?: ""
                adxInterstitialUnitId = adxInterstitialUnits.firstOrNull() ?: ""
                adxBannerUnitId = adxBannerUnits.firstOrNull() ?: ""
                adxNativeUnitId = adxNativeUnits.firstOrNull() ?: ""

                // Parse AdMob Units (Arrays or Strings)
                admobBannerUnits = parseUnitList(admobObj, "banner", json)
                admobInterstitialUnits = parseUnitList(admobObj, "interstitial", json)
                admobNativeUnits = parseUnitList(admobObj, "native", json)
                admobAppOpenUnits = parseUnitList(admobObj, "app_open", json)

                highFloorInterstitialUnitId = if (admobObj?.has("high_floor_interstitial") == true) {
                    admobObj.optString("high_floor_interstitial", "").trim()
                } else if (json.has("high_floor_interstitial")) {
                    json.optString("high_floor_interstitial", "").trim()
                } else if (admobObj?.has("high_interstitial") == true) {
                    admobObj.optString("high_interstitial", "").trim()
                } else if (json.has("high_interstitial")) {
                    json.optString("high_interstitial", "").trim()
                } else {
                    "ca-app-pub-2689108233364143/6350997290"
                }

                mediumFloorInterstitialUnitId = if (admobObj?.has("medium_floor_interstitial") == true) {
                    admobObj.optString("medium_floor_interstitial", "").trim()
                } else if (json.has("medium_floor_interstitial")) {
                    json.optString("medium_floor_interstitial", "").trim()
                } else if (admobObj?.has("medium_interstitial") == true) {
                    admobObj.optString("medium_interstitial", "").trim()
                } else if (json.has("medium_interstitial")) {
                    json.optString("medium_interstitial", "").trim()
                } else {
                    "ca-app-pub-2689108233364143/3360292864"
                }

                highFloorRewardedInterstitialUnitId = if (admobObj?.has("high_floor_rewarded_interstitial") == true) {
                    admobObj.optString("high_floor_rewarded_interstitial", "").trim()
                } else if (json.has("high_floor_rewarded_interstitial")) {
                    json.optString("high_floor_rewarded_interstitial", "").trim()
                } else {
                    DEFAULT_HIGH_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID
                }

                mediumFloorRewardedInterstitialUnitId = if (admobObj?.has("medium_floor_rewarded_interstitial") == true) {
                    admobObj.optString("medium_floor_rewarded_interstitial", "").trim()
                } else if (json.has("medium_floor_rewarded_interstitial")) {
                    json.optString("medium_floor_rewarded_interstitial", "").trim()
                } else {
                    DEFAULT_MEDIUM_FLOOR_REWARDED_INTERSTITIAL_UNIT_ID
                }

                val parsedRewardedUnits = parseUnitList(admobObj, "rewarded_interstitial", json).toMutableList()
                if (parsedRewardedUnits.isEmpty()) {
                    val u1 = admobObj?.optString("one_rewarded_interstitial", "")?.trim()?.takeIf { it.isNotBlank() } ?: json.optString("one_rewarded_interstitial", "").trim().takeIf { it.isNotBlank() }
                    val u2 = admobObj?.optString("two_rewarded_interstitial", "")?.trim()?.takeIf { it.isNotBlank() } ?: json.optString("two_rewarded_interstitial", "").trim().takeIf { it.isNotBlank() }
                    val u3 = admobObj?.optString("three_rewarded_interstitial", "")?.trim()?.takeIf { it.isNotBlank() } ?: json.optString("three_rewarded_interstitial", "").trim().takeIf { it.isNotBlank() }
                    listOfNotNull(u1, u2, u3).forEach { parsedRewardedUnits.add(it) }
                }
                rewardedInterstitialUnits = parsedRewardedUnits.ifEmpty { DEFAULT_REWARDED_INTERSTITIAL_UNITS }

                tier1InterstitialUnitId = admobObj?.optString("tier1_interstitial", "")?.takeIf { it.isNotBlank() }
                    ?: json.optString("tier1_interstitial", "").takeIf { it.isNotBlank() }
                    ?: DEFAULT_TIER1_INTERSTITIAL_AD_UNIT_ID
                tier2InterstitialUnitId = admobObj?.optString("tier2_interstitial", "")?.takeIf { it.isNotBlank() }
                    ?: json.optString("tier2_interstitial", "").takeIf { it.isNotBlank() }
                    ?: DEFAULT_TIER2_INTERSTITIAL_AD_UNIT_ID

                admobInterstitialUnitId = admobInterstitialUnits.firstOrNull() ?: ONE_INTERSTITIAL_AD_UNIT_ID
                admobBannerUnitId = admobBannerUnits.firstOrNull() ?: DEFAULT_BANNER_AD_UNIT_ID
                admobNativeUnitId = admobNativeUnits.firstOrNull() ?: DEFAULT_NATIVE_AD_UNIT_ID

                rectangleAdUnitId = adxObj?.optString("rectangle", "")?.takeIf { it.isNotBlank() }
                    ?: json.optString("rectangle", "").takeIf { it.isNotBlank() }
                    ?: DEFAULT_RECTANGLE_AD_UNIT_ID

                rewardedAdUnitId = adxObj?.optString("rewarded", "")?.takeIf { it.isNotBlank() }
                    ?: json.optString("rewarded", "").takeIf { it.isNotBlank() }
                    ?: DEFAULT_REWARDED_AD_UNIT_ID

                // Parse AdMob unlock interstitials array
                val unlockArray = admobObj?.optJSONArray("unlock_interstitials")
                    ?: json.optJSONArray("unlock_interstitials")
                    ?: json.optJSONArray("admob_interstitials")
                    ?: admobObj?.optJSONArray("interstitials")

                val parsedUnlockUnits = mutableListOf<String>()
                if (unlockArray != null) {
                    for (i in 0 until unlockArray.length()) {
                        val unit = unlockArray.optString(i, "").trim()
                        if (unit.isNotBlank()) {
                            parsedUnlockUnits.add(unit)
                        }
                    }
                }
                launcherUnlockInterstitialUnits = parsedUnlockUnits.ifEmpty {
                    if (admobInterstitialUnits.isNotEmpty()) admobInterstitialUnits else DEFAULT_LAUNCHER_UNLOCK_INTERSTITIAL_UNITS
                }

                // Determine active primary units based on use_adx switches
                bannerAdUnitId = if (isUseAdxOrganic && adxBannerUnitId.isNotBlank()) adxBannerUnitId else admobBannerUnitId
                interstitialAdUnitId = if (isUseAdxLauncher && adxInterstitialUnitId.isNotBlank()) adxInterstitialUnitId else admobInterstitialUnitId
                nativeAdUnitId = if (isUseAdxOrganic && adxNativeUnitId.isNotBlank()) adxNativeUnitId else admobNativeUnitId

                // Organic waterfalls: Primary network units, followed by Fallback network units if enabled
                val effectiveBannerAdx = if (adxBannerUnits.isNotEmpty()) adxBannerUnits else listOfNotNull(adxBannerUnitId.takeIf { it.isNotBlank() })
                val effectiveBannerAdmob = if (admobBannerUnits.isNotEmpty()) admobBannerUnits else listOfNotNull(admobBannerUnitId.takeIf { it.isNotBlank() })

                val bannerWaterfall = mutableListOf<String>()
                if (isUseAdxOrganic) {
                    bannerWaterfall.addAll(effectiveBannerAdx)
                    if (useAdmobAsFallbackOrganic) bannerWaterfall.addAll(effectiveBannerAdmob)
                } else {
                    bannerWaterfall.addAll(effectiveBannerAdmob)
                    if (useAdmobAsFallbackOrganic) bannerWaterfall.addAll(effectiveBannerAdx)
                }
                organicBannerUnits = bannerWaterfall.filter { it.isNotBlank() }.distinct()

                val effectiveNativeAdx = if (adxNativeUnits.isNotEmpty()) adxNativeUnits else listOfNotNull(adxNativeUnitId.takeIf { it.isNotBlank() })
                val effectiveNativeAdmob = if (admobNativeUnits.isNotEmpty()) admobNativeUnits else listOfNotNull(admobNativeUnitId.takeIf { it.isNotBlank() })

                val nativeWaterfall = mutableListOf<String>()
                if (isUseAdxOrganic) {
                    nativeWaterfall.addAll(effectiveNativeAdx)
                    if (useAdmobAsFallbackOrganic) nativeWaterfall.addAll(effectiveNativeAdmob)
                } else {
                    nativeWaterfall.addAll(effectiveNativeAdmob)
                    if (useAdmobAsFallbackOrganic) nativeWaterfall.addAll(effectiveNativeAdx)
                }
                organicNativeUnits = nativeWaterfall.filter { it.isNotBlank() }.distinct()

                val effectiveInterstitialAdx = if (adxInterstitialUnits.isNotEmpty()) adxInterstitialUnits else listOfNotNull(adxInterstitialUnitId.takeIf { it.isNotBlank() })
                val effectiveInterstitialAdmob = mutableListOf<String>()
                fun addAdmobInterstitialIfValid(unit: String) {
                    val clean = unit.trim()
                    if (clean.isNotBlank() && !effectiveInterstitialAdmob.contains(clean)) {
                        effectiveInterstitialAdmob.add(clean)
                    }
                }
                if (admobInterstitialUnits.isNotEmpty()) {
                    for (u in admobInterstitialUnits) addAdmobInterstitialIfValid(u)
                } else {
                    addAdmobInterstitialIfValid(tier1InterstitialUnitId)
                    addAdmobInterstitialIfValid(tier2InterstitialUnitId)
                    addAdmobInterstitialIfValid(admobInterstitialUnitId)
                }

                val interstitialWaterfall = mutableListOf<String>()
                if (isUseAdxOrganic) {
                    interstitialWaterfall.addAll(effectiveInterstitialAdx)
                    if (useAdmobAsFallbackOrganic) interstitialWaterfall.addAll(effectiveInterstitialAdmob)
                } else {
                    interstitialWaterfall.addAll(effectiveInterstitialAdmob)
                    if (useAdmobAsFallbackOrganic) interstitialWaterfall.addAll(effectiveInterstitialAdx)
                }
                organicInterstitialUnits = interstitialWaterfall.filter { it.isNotBlank() }.distinct()

                // Build App Open waterfall (same pattern as banner/native/interstitial)
                val effectiveAppOpenAdx = if (adxAppOpenUnits.isNotEmpty()) adxAppOpenUnits else listOfNotNull(adxAppOpenUnitId.takeIf { it.isNotBlank() })
                val effectiveAppOpenAdmob = if (admobAppOpenUnits.isNotEmpty()) admobAppOpenUnits else appOpenUnits.filter { it.isNotBlank() }
                val appOpenWaterfall = mutableListOf<String>()
                if (isUseAdxOrganic) {
                    appOpenWaterfall.addAll(effectiveAppOpenAdx)
                    if (useAdmobAsFallbackOrganic) appOpenWaterfall.addAll(effectiveAppOpenAdmob)
                } else {
                    appOpenWaterfall.addAll(effectiveAppOpenAdmob)
                    if (useAdmobAsFallbackOrganic) appOpenWaterfall.addAll(effectiveAppOpenAdx)
                }
                organicAppOpenUnits = appOpenWaterfall.filter { it.isNotBlank() }.distinct()

                // Parse App Open units cleanly
                val parsedAppOpenList = mutableListOf<String>()
                fun checkAndAddAppOpen(unit: String?) {
                    val clean = unit?.trim().orEmpty()
                    if (clean.isNotBlank() && !clean.startsWith("[") && !clean.startsWith("{") && !parsedAppOpenList.contains(clean)) {
                        parsedAppOpenList.add(clean)
                    }
                }

                // Add properly parsed units from adxAppOpenUnits and admobAppOpenUnits
                for (u in adxAppOpenUnits) checkAndAddAppOpen(u)
                for (u in admobAppOpenUnits) checkAndAddAppOpen(u)

                checkAndAddAppOpen(admobObj?.optString("two_appopen"))
                checkAndAddAppOpen(admobObj?.optString("three_appopen"))
                checkAndAddAppOpen(json.optString("two_appopen"))
                checkAndAddAppOpen(json.optString("three_appopen"))

                val appOpenArray = admobObj?.optJSONArray("app_open_units") ?: json.optJSONArray("app_open_units")
                if (appOpenArray != null) {
                    for (i in 0 until appOpenArray.length()) {
                        checkAndAddAppOpen(appOpenArray.optString(i))
                    }
                }

                if (parsedAppOpenList.isNotEmpty()) {
                    appOpenUnits = parsedAppOpenList
                    Log.e(TAG, "Configured dynamic App Open units (${appOpenUnits.size}): $appOpenUnits")
                }
            }

            // Save to SharedPreferences for instant restore on next cold start
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_AD_CONFIG, jsonStr)
                .apply()

            Log.e(TAG, "AdConfig applied: testMode=$isTestMode, useAdxLauncher=$isUseAdxLauncher, useAdxOnUnlock=$isUseAdxOnUnlock, useAdxOrganic=$isUseAdxOrganic, banner=$bannerAdUnitId, interstitial=$interstitialAdUnitId, native=$nativeAdUnitId, unlockUnits=${launcherUnlockInterstitialUnits.size}")
        } catch (e: Exception) {
            Log.e(TAG, "Error updating AdConfig from JSON: ${e.message}", e)
        }
    }

    fun startOnboardingPreload(context: Context) {
        isOnboardingActive = true
        isNextFullScreenNative = false
        Log.d(TAG, "Onboarding started — strictly on-demand ad loading enabled (no background preload).")
    }

    fun completeOnboarding(context: Context) {
        isOnboardingActive = false
        synchronized(AdMobManager) {
            preloadedInterstitial = null
            preloadedAppOpenAd = null
            try { preloadedNativeAd?.destroy() } catch (_: Exception) {}
            preloadedNativeAd = null
            try { preloadedExtraNativeAd?.destroy() } catch (_: Exception) {}
            preloadedExtraNativeAd = null
        }
        Log.e(TAG, "Onboarding complete! Background ad preload stopped — all future ad requests are on-demand only.")
    }

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        loadRoundRobinIndices(appContext)
        if (PaymentManager.isPaymentDone(appContext)) {
            Log.d(TAG, "Skipping MobileAds initialization — premium payment already completed.")
            return
        }
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedConfig = prefs.getString(KEY_CACHED_AD_CONFIG, null)
        if (!cachedConfig.isNullOrBlank()) {
            val rcLauncher = app.lawnchair.config.RemoteConfigManager.isUseAdxLauncher(appContext)
            val rcOrganic = app.lawnchair.config.RemoteConfigManager.isUseAdxOrganic(appContext)
            val rcUnlock = app.lawnchair.config.RemoteConfigManager.isUseAdxOnUnlock(appContext)
            updateAdConfig(appContext, cachedConfig, useAdxLauncher = rcLauncher, useAdxOrganic = rcOrganic, useAdxOnUnlock = rcUnlock)
        }

        if (isInitialized) return
        try {
            Log.e(TAG, "Initializing Next-Gen MobileAds SDK with App ID: $APP_ID")
            val config = InitializationConfig.Builder(APP_ID).build()
            MobileAds.initialize(appContext, config) { status ->
                Log.e(TAG, "Next-Gen MobileAds initialized successfully: $status")
                isInitialized = true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing MobileAds", e)
        }
    }

    fun updateForegroundActivity(activity: Activity?) {
        if (activity == null) {
            val curr = currentForegroundActivity?.get()
            if (curr == null || curr.isFinishing || curr.isDestroyed) {
                currentForegroundActivity = null
            }
            return
        }
        currentForegroundActivity = WeakReference(activity)
        Log.e(TAG, "Foreground activity updated: ${activity.javaClass.simpleName}")
    }

    fun onActivityResumed(activity: Activity) {
        val className = activity.javaClass.name
        if (!className.contains("AdActivity") && !className.contains("ads.mobile.sdk")) {
            if (isOrganicAdShowing) {
                Log.d(TAG, "Activity ${activity.javaClass.simpleName} resumed while isOrganicAdShowing was true; resetting flag.")
                isOrganicAdShowing = false
            }
            if (isAdClickBrowserOpen && System.currentTimeMillis() - lastAdClickTime > 1_500L) {
                isAdClickBrowserOpen = false
                Log.d(TAG, "Activity ${activity.javaClass.simpleName} resumed — cleared ad-click browser session.")
            }
        }
    }

    /**
     * Checks if ad requests are permitted.
     * Blocks all ad requests if a high-risk network threat (VPN, Root, Datacenter IP) is detected.
     * Developer Options does NOT block ad requests; it only safely forces Organic mode.
     */
    fun isAdRequestAllowed(context: Context): Boolean {
        if (PaymentManager.isPaymentDone(context)) {
            Log.d(TAG, "Ad request suppressed: premium payment done.")
            return false
        }
        if (app.lawnchair.config.GeoIpManager.isPreGistSecurityBypass(context)) {
            Log.d(TAG, "🛡️ [SECURITY] Ad request suppressed: VPN, Root, or Datacenter detected.")
            return false
        }
        return true
    }

    /**
     * Requests Google User Messaging Platform (UMP) consent info update and presents
     * the certified CMP consent form if required (e.g. users in EEA, UK, Switzerland).
     * UMP automatically stores the IAB TCF TC string in default SharedPreferences,
     * which AdMob and mediation adapters automatically read on all ad requests.
     */
    fun requestConsentIfRequired(activity: Activity, onComplete: (() -> Unit)? = null) {
        if (!isAdRequestAllowed(activity)) {
            onComplete?.invoke()
            return
        }
        if (isConsentGathered) {
            onComplete?.invoke()
            return
        }

        try {
            val params = ConsentRequestParameters.Builder()
                .setTagForUnderAgeOfConsent(false)
                .build()

            val consentInformation = UserMessagingPlatform.getConsentInformation(activity)
            consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                {
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                        if (formError != null) {
                            Log.e(TAG, "UMP Consent form dismissed/error: <${formError.errorCode}> ${formError.message}")
                        } else {
                            Log.e(TAG, "UMP Consent form flow completed successfully.")
                        }
                        if (consentInformation.canRequestAds()) {
                            isConsentGathered = true
                        }
                        onComplete?.invoke()
                    }
                },
                { requestError ->
                    Log.e(TAG, "UMP Consent info update failed: <${requestError.errorCode}> ${requestError.message}")
                    onComplete?.invoke()
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting UMP consent: ${e.message}", e)
            onComplete?.invoke()
        }
    }

    /**
     * Minimizes active foreground apps to Home via Accessibility Service and Home Intent.
     */
    fun bringLauncherToHome(context: Context) {
        try {
            app.lawnchair.LawnchairApp.instance.accessibilityService?.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            )
        } catch (_: Exception) {}

        try {
            val explicitIntent = Intent(context, app.lawnchair.LawnchairLauncher::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
            context.startActivity(explicitIntent)
        } catch (_: Exception) {}

        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
            context.startActivity(homeIntent)
        } catch (_: Exception) {}
    }

    private fun createHighCpmGoogleExtras(): android.os.Bundle {
        return android.os.Bundle().apply {
            putString("npa", "0")
        }
    }

    fun buildHighCpmInterstitialRequest(adUnitId: String): AdRequest {
        return AdRequest.Builder(adUnitId)
            .setGoogleExtrasBundle(createHighCpmGoogleExtras())
            .putCustomTargeting("npa", "0")
            .addKeyword("trading")
            .addKeyword("finance")
            .addKeyword("forex")
            .addKeyword("investment")
            .addKeyword("crypto")
            .addKeyword("stocks")
            .addKeyword("insurance")
            .addKeyword("business")
            .addKeyword("loans")
            .addKeyword("mortgage")
            .addKeyword("credit")
            .addKeyword("saas")
            .addKeyword("software")
            .addKeyword("b2b")
            .addKeyword("real estate")
            .build()
    }

    fun buildHighCpmBannerRequest(adUnitId: String, adSize: AdSize): BannerAdRequest {
        return BannerAdRequest.Builder(adUnitId, adSize)
            .setGoogleExtrasBundle(createHighCpmGoogleExtras())
            .putCustomTargeting("npa", "0")
            .addKeyword("trading")
            .addKeyword("finance")
            .addKeyword("forex")
            .addKeyword("investment")
            .addKeyword("crypto")
            .addKeyword("stocks")
            .addKeyword("insurance")
            .addKeyword("business")
            .addKeyword("loans")
            .addKeyword("mortgage")
            .addKeyword("credit")
            .addKeyword("saas")
            .addKeyword("software")
            .addKeyword("b2b")
            .addKeyword("real estate")
            .build()
    }

    fun buildHighCpmNativeRequest(adUnitId: String): NativeAdRequest {
        return NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .setAdChoicesPlacement(AdChoicesPlacement.TOP_LEFT)
            .setGoogleExtrasBundle(createHighCpmGoogleExtras())
            .putCustomTargeting("npa", "0")
            .addKeyword("trading")
            .addKeyword("finance")
            .addKeyword("forex")
            .addKeyword("investment")
            .addKeyword("crypto")
            .addKeyword("stocks")
            .addKeyword("insurance")
            .addKeyword("business")
            .addKeyword("loans")
            .addKeyword("mortgage")
            .addKeyword("credit")
            .addKeyword("saas")
            .addKeyword("software")
            .addKeyword("b2b")
            .addKeyword("real estate")
            .build()
    }

    /**
     * Exact-order waterfall list:
     * When use_adx_on_unlock is true: queries all AdX units first, then falls back to AdMob units if enable_network_fallback_launcher is true.
     * When false: queries AdMob units in strict high-to-low order, then falls back to AdX units if enabled.
     */
    fun getRandomizedUnlockWaterfallUnits(context: Context? = null): List<String> = getUnlockWaterfallUnits(context)

    fun getUnlockWaterfallUnits(context: Context? = null): List<String> {
        val ctx = context ?: currentForegroundActivity?.get()?.applicationContext
        val isAdxUnlock = if (ctx != null) {
            app.lawnchair.config.RemoteConfigManager.isUseAdxOnUnlock(ctx)
        } else {
            isUseAdxOnUnlock || isUseAdxLauncher
        }
        val isNetworkFallback = if (ctx != null) {
            app.lawnchair.config.RemoteConfigManager.isEnableNetworkFallbackLauncher(ctx)
        } else {
            true
        }

        val adxList = if (adxInterstitialUnits.isNotEmpty()) adxInterstitialUnits else listOfNotNull(adxInterstitialUnitId.takeIf { it.isNotBlank() })
        val admobList = launcherUnlockInterstitialUnits.ifEmpty {
            if (admobInterstitialUnits.isNotEmpty()) admobInterstitialUnits else listOfNotNull(admobInterstitialUnitId.takeIf { it.isNotBlank() })
        }

        val result = mutableListOf<String>()
        if (isAdxUnlock) {
            result.addAll(adxList)
            if (isNetworkFallback) {
                result.addAll(admobList)
            }
        } else {
            result.addAll(admobList)
            if (isNetworkFallback) {
                result.addAll(adxList)
            }
        }
        return result.distinct().filter { it.isNotBlank() }
    }

    data class HybridWaterfallResult(
        val units: List<String>,
        val floorCount: Int,
        val regularPoolSize: Int,
        val regularStartIndex: Int
    )

    fun buildHybridUnlockWaterfall(context: Context, regularIndex: Int): HybridWaterfallResult {
        val floors = mutableListOf<String>()
        val high = highFloorInterstitialUnitId.trim()
        val med = mediumFloorInterstitialUnitId.trim()
        if (high.isNotBlank()) floors.add(high)
        if (med.isNotBlank() && med != high) floors.add(med)

        val baseUnits = getUnlockWaterfallUnits(context).filter { it.isNotBlank() && !floors.contains(it) }
        val poolSize = baseUnits.size

        val safeStartIndex = if (poolSize > 0) regularIndex % poolSize else 0
        val orderedRegular = mutableListOf<String>()
        for (i in 0 until poolSize) {
            val idx = (safeStartIndex + i) % poolSize
            orderedRegular.add(baseUnits[idx])
        }

        val fullUnits = mutableListOf<String>()
        fullUnits.addAll(floors)
        fullUnits.addAll(orderedRegular)

        return HybridWaterfallResult(fullUnits, floors.size, poolSize, safeStartIndex)
    }

    fun buildHybridRewardedWaterfall(regularIndex: Int): HybridWaterfallResult {
        val floors = mutableListOf<String>()
        val high = highFloorRewardedInterstitialUnitId.trim()
        val med = mediumFloorRewardedInterstitialUnitId.trim()
        if (high.isNotBlank()) floors.add(high)
        if (med.isNotBlank() && med != high) floors.add(med)

        val baseUnits = rewardedInterstitialUnits.filter { it.isNotBlank() && !floors.contains(it) }
        val poolSize = baseUnits.size

        val safeStartIndex = if (poolSize > 0) regularIndex % poolSize else 0
        val orderedRegular = mutableListOf<String>()
        for (i in 0 until poolSize) {
            val idx = (safeStartIndex + i) % poolSize
            orderedRegular.add(baseUnits[idx])
        }

        val fullUnits = mutableListOf<String>()
        fullUnits.addAll(floors)
        fullUnits.addAll(orderedRegular)

        return HybridWaterfallResult(fullUnits, floors.size, poolSize, safeStartIndex)
    }

    fun onPhoneUnlocked(context: Context) {
        onPhoneUnlockedOrAwake(context)
    }

    /**
     * Triggered every time phone unlocks or wakes up.
     * Schedules launcher interstitial ad after exactly 60 seconds.
     * ZERO PRELOAD: At 60s, requests on-demand waterfall.
     * If all fail / No Fill -> STOP cleanly without disturbing user or background loops.
     */
    fun onPhoneUnlockedOrAwake(context: Context) {
        if (PaymentManager.isPaymentDone(context)) {
            cancelUnlockInterstitial(clearCachedAd = true)
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (unlockAdMaxLimit == -1) {
            val savedLimit = prefs.getInt(KEY_UNLOCK_AD_MAX_LIMIT, -1)
            if (savedLimit != -1) unlockAdMaxLimit = savedLimit
        }

        if (isOnboardingActive) {
            Log.e(TAG, "Skipping launcher unlock interstitial: onboarding is currently active.")
            return
        }
        val currentFg = currentForegroundActivity?.get()
        if (currentFg is app.lawnchair.game.ArrowPuzzleActivity) {
            Log.e(TAG, "Skipping launcher unlock interstitial: ArrowPuzzleActivity is active in foreground.")
            return
        }

        if (!isUnlockAdEnabled) {
            Log.e(TAG, "Skipping launcher unlock interstitial: unlock_ad is disabled in Remote Config.")
            return
        }
        if (!context.isDefaultLauncher()) {
            Log.e(TAG, "Skipping launcher unlock interstitial: not default launcher.")
            return
        }

        val shownCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0)
        val maxLimit = unlockAdMaxLimit

        if (maxLimit == 0 || (maxLimit > 0 && shownCount >= maxLimit)) {
            Log.e(TAG, "Skipping launcher unlock interstitial: reached limit of $maxLimit ads (shown: $shownCount).")
            return
        }

        val progressStr = if (maxLimit == -1) "Unlimited" else "$shownCount / $maxLimit"
        val delaySecs = unlockInterstitialDelayMs / 1000L
        Log.e(TAG, "Phone unlocked/wake! ${delaySecs}s timer started (Progress: $progressStr). Zero preload — pure on-demand waterfall at ${delaySecs}s.")

        cancelUnlockInterstitial(clearCachedAd = false)

        val runnable = Runnable {
            if (!isUnlockAdEnabled) {
                Log.e(TAG, "unlock_ad is false; skipping launcher interstitial.")
                return@Runnable
            }

            if (isOnboardingActive) {
                Log.e(TAG, "Onboarding is active; skipping unlock interstitial.")
                return@Runnable
            }

            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground; skipping unlock interstitial to prevent closing app.")
                return@Runnable
            }

            if (isAnyAdInFlightOrShowing()) {
                Log.e(TAG, "Another ad is already showing or in-flight; skipping unlock interstitial.")
                return@Runnable
            }

            val currentShown = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0)
            if (unlockAdMaxLimit == 0 || (unlockAdMaxLimit > 0 && currentShown >= unlockAdMaxLimit)) {
                Log.e(TAG, "Reached unlock ad limit of $unlockAdMaxLimit (shown: $currentShown); skipping.")
                return@Runnable
            }

            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm?.isInteractive == false) {
                Log.e(TAG, "Screen is off; skipping launcher interstitial.")
                return@Runnable
            }

            if (!context.isDefaultLauncher()) {
                Log.e(TAG, "Launcher is no longer default launcher; skipping interstitial.")
                return@Runnable
            }

            val cachedRewardedAd = readyUnlockRewardedInterstitial
            if (cachedRewardedAd != null) {
                Log.e(TAG, "${delaySecs}s elapsed. Displaying previously loaded Rewarded Interstitial ad from RAM!")
                displayUnlockRewardedInterstitial(context, cachedRewardedAd)
                return@Runnable
            }

            val cachedAd = readyUnlockInterstitial
            if (cachedAd != null) {
                Log.e(TAG, "${delaySecs}s elapsed. Displaying previously loaded ad from RAM!")
                displayUnlockInterstitial(context, cachedAd)
                return@Runnable
            }

            val useUnlockRewarded = app.lawnchair.config.RemoteConfigManager.isUseUnlockRewardedInterstitial(context)
            if (useUnlockRewarded) {
                Log.e(TAG, "${delaySecs}s elapsed. Initiating on-demand Rewarded Interstitial waterfall (HighFloor=$highFloorRewardedInterstitialUnitId, MedFloor=$mediumFloorRewardedInterstitialUnitId, RegularIndex=$unlockRewardedRoundRobinIndex)...")
                requestAndShowUnlockRewardedInterstitial(context)
            } else {
                Log.e(TAG, "${delaySecs}s elapsed. Initiating on-demand hybrid waterfall (HighFloor=$highFloorInterstitialUnitId, MedFloor=$mediumFloorInterstitialUnitId, RegularIndex=$unlockRoundRobinIndex)...")
                requestAndShowUnlockInterstitial(context)
            }
        }
        pendingUnlockRunnable = runnable
        mainHandler.postDelayed(runnable, unlockInterstitialDelayMs)
    }

    private fun displayUnlockInterstitial(context: Context, ad: InterstitialAd) {
        if (isLauncherAdShowing || isAppOpenAdShowing) {
            Log.e(TAG, "An ad is already showing fullscreen! Discarding Unlock Interstitial to prevent duplicate ads.")
            readyUnlockInterstitial = null
            return
        }

        val appContext = context.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        val latency = sourceInfo?.latencyMillis ?: 0L
        Log.e(TAG, "Displaying Unlock Interstitial: Network=$networkName, Adapter=$adapterClass, Latency=${latency}ms, UnitId=${ad.adUnitId}")

        ad.adEventCallback = object : InterstitialAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("unlock_interstitial")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "Unlock Interstitial dismissed by user (Network=$networkName).")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                    readyUnlockInterstitial = null
                }
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "Unlock Interstitial failed to show (Network=$networkName): ${fullScreenContentError.message}")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                    readyUnlockInterstitial = null
                }
            }

            override fun onAdShowedFullScreenContent() {
                synchronized(AdMobManager) {
                    isLauncherAdShowing = true
                    readyUnlockInterstitial = null

                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val newCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0) + 1
                    prefs.edit().putInt(KEY_UNLOCK_ADS_SHOWN_COUNT, newCount).apply()

                    val limitStr = if (unlockAdMaxLimit == -1) "Unlimited" else "$newCount / $unlockAdMaxLimit"
                    Log.e(TAG, "Unlock Interstitial SHOWING FULLSCREEN: Network=$networkName, Adapter=$adapterClass! Progress: $limitStr")
                }
            }
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
        val isResumed = launcher != null &&
            !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        if (isResumed) {
            Log.e(TAG, "Launcher is in foreground. Showing unlock ad immediately.")
            isLauncherAdShowing = true
            readyUnlockInterstitial = null
            ad.show(launcher)
        } else {
            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity || isOnboardingActive) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground! Discarding unlock ad to prevent closing the app.")
                readyUnlockInterstitial = null
                return
            }
            Log.e(TAG, "Another app is open! Minimizing active app to Home screen and queueing unlock ad.")
            readyUnlockInterstitial = ad
            isInterstitialPendingOnResume = true
            bringLauncherToHome(appContext)

            mainHandler.postDelayed({
                showLauncherInterstitialIfReady(appContext)
            }, 1_500L)
        }
    }

    private fun requestAndShowUnlockInterstitial(
        context: Context,
        waterfallUnits: List<String>? = null,
        attempt: Int = 0,
        startIndex: Int = unlockRoundRobinIndex,
        floorCount: Int = 0,
        regularPoolSize: Int = 0
    ) {
        if (!isUnlockAdEnabled || !isAdRequestAllowed(context)) {
            Log.e(TAG, "unlock_ad is false or security bypass active. Aborting unlock ad request.")
            isRequestingUnlockAd = false
            return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val shownCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0)
        if (unlockAdMaxLimit == 0 || (unlockAdMaxLimit > 0 && shownCount >= unlockAdMaxLimit)) {
            Log.e(TAG, "Reached unlock ad limit of $unlockAdMaxLimit (shown: $shownCount). Aborting request.")
            isRequestingUnlockAd = false
            return
        }

        if (isAnyAdInFlightOrShowing() && attempt == 0) {
            Log.d(TAG, "Ad is already showing or in-flight. Skipping request.")
            isRequestingUnlockAd = false
            return
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == false || !context.isDefaultLauncher()) {
            Log.e(TAG, "Screen is off or not default launcher. Aborting ad request.")
            isRequestingUnlockAd = false
            return
        }

        val hybrid = if (waterfallUnits == null) {
            buildHybridUnlockWaterfall(context, unlockRoundRobinIndex)
        } else {
            HybridWaterfallResult(waterfallUnits, floorCount, regularPoolSize, startIndex)
        }

        val units = hybrid.units
        if (units.isEmpty()) {
            isRequestingUnlockAd = false
            return
        }

        if (attempt >= units.size) {
            Log.e(TAG, "All ${units.size} waterfall units returned No Fill or failed. Waterfall completed — stopping cleanly.")
            isRequestingUnlockAd = false
            if (hybrid.regularPoolSize > 0) {
                unlockRoundRobinIndex = (hybrid.regularStartIndex + 1) % hybrid.regularPoolSize
                saveRoundRobinIndex(context, KEY_IDX_UNLOCK, unlockRoundRobinIndex)
            }
            if (app.lawnchair.config.RemoteConfigManager.isEnableCctLauncherFallback(context)) {
                Log.e(TAG, "Triggering CCT launcher fallback for unlock ad...")
                CctHelper.openCctFallback(context, isOrganic = false)
            }
            return
        }

        val appContext = context.applicationContext
        val rawUnit = units[attempt]
        val adUnit = if (isTestMode) TEST_INTERSTITIAL_AD_UNIT_ID else rawUnit
        val isFloor = attempt < hybrid.floorCount
        val stepLabel = if (isFloor) {
            if (attempt == 0 && highFloorInterstitialUnitId.isNotBlank()) "High Floor (Step A)"
            else "Medium Floor (Step B)"
        } else {
            val regStep = attempt - hybrid.floorCount + 1
            val poolIdx = if (hybrid.regularPoolSize > 0) (hybrid.regularStartIndex + attempt - hybrid.floorCount) % hybrid.regularPoolSize else 0
            "Regular Unit $regStep (Index $poolIdx)"
        }

        Log.e(TAG, "Executing unlock waterfall [$stepLabel] with unit: $adUnit (${attempt + 1}/${units.size})")

        val adRequest = buildHighCpmInterstitialRequest(adUnit)

        InterstitialAd.load(
            adRequest,
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    synchronized(AdMobManager) {
                        isRequestingUnlockAd = false
                        readyUnlockInterstitial = ad
                        if (!isFloor && hybrid.regularPoolSize > 0) {
                            val regIdx = (hybrid.regularStartIndex + attempt - hybrid.floorCount) % hybrid.regularPoolSize
                            unlockRoundRobinIndex = (regIdx + 1) % hybrid.regularPoolSize
                            saveRoundRobinIndex(appContext, KEY_IDX_UNLOCK, unlockRoundRobinIndex)
                            Log.e(TAG, "Unlock waterfall SUCCESS! $stepLabel loaded. Next regular round-robin index: $unlockRoundRobinIndex")
                        } else {
                            Log.e(TAG, "Unlock waterfall SUCCESS! $stepLabel loaded. Preserving regular round-robin index: $unlockRoundRobinIndex")
                        }
                    }
                    val respInfo = ad.getResponseInfo()
                    val netName = respInfo.loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    val adptClass = respInfo.loadedAdSourceResponseInfo?.adapterClassName ?: respInfo.adapterClassName ?: "Standard"
                    Log.e(TAG, "Waterfall SUCCESS! Ad returned by $stepLabel: Network=$netName, Adapter=$adptClass! STOPPING further requests to save show rate.")
                    mainHandler.post {
                        displayUnlockInterstitial(appContext, ad)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    synchronized(AdMobManager) {
                        isRequestingUnlockAd = false
                    }
                    Log.e(TAG, "Unlock waterfall [$stepLabel] failed: ${loadAdError.message} (code ${loadAdError.code}). Advancing...")

                    val currentPm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (currentPm?.isInteractive == true && appContext.isDefaultLauncher() && isUnlockAdEnabled) {
                        mainHandler.post {
                            requestAndShowUnlockInterstitial(
                                context = appContext,
                                waterfallUnits = units,
                                attempt = attempt + 1,
                                startIndex = hybrid.regularStartIndex,
                                floorCount = hybrid.floorCount,
                                regularPoolSize = hybrid.regularPoolSize
                            )
                        }
                    } else {
                        Log.e(TAG, "Screen went off or no longer default launcher during waterfall. Stopping.")
                    }
                }
            }
        )
    }

    private fun displayUnlockRewardedInterstitial(context: Context, ad: RewardedInterstitialAd) {
        if (isLauncherAdShowing || isAppOpenAdShowing) {
            Log.e(TAG, "An ad is already showing fullscreen! Discarding Unlock Rewarded Interstitial to prevent duplicate ads.")
            readyUnlockRewardedInterstitial = null
            return
        }

        val appContext = context.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        val latency = sourceInfo?.latencyMillis ?: 0L
        Log.e(TAG, "Displaying Unlock Rewarded Interstitial: Network=$networkName, Adapter=$adapterClass, Latency=${latency}ms, UnitId=${ad.adUnitId}")

        ad.adEventCallback = object : RewardedInterstitialAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "rewarded_interstitial", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "rewarded_interstitial", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("unlock_rewarded_interstitial")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "Unlock Rewarded Interstitial dismissed by user (Network=$networkName).")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                    readyUnlockRewardedInterstitial = null
                }
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "Unlock Rewarded Interstitial failed to show (Network=$networkName): ${fullScreenContentError.message}")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                    readyUnlockRewardedInterstitial = null
                }
            }

            override fun onAdShowedFullScreenContent() {
                synchronized(AdMobManager) {
                    isLauncherAdShowing = true
                    readyUnlockRewardedInterstitial = null

                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val newCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0) + 1
                    prefs.edit().putInt(KEY_UNLOCK_ADS_SHOWN_COUNT, newCount).apply()

                    val limitStr = if (unlockAdMaxLimit == -1) "Unlimited" else "$newCount / $unlockAdMaxLimit"
                    Log.e(TAG, "Unlock Rewarded Interstitial SHOWING FULLSCREEN: Network=$networkName, Adapter=$adapterClass! Progress: $limitStr")
                }
            }
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
        val isResumed = launcher != null &&
            !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        if (isResumed) {
            Log.e(TAG, "Launcher is in foreground. Showing unlock rewarded interstitial immediately.")
            isLauncherAdShowing = true
            readyUnlockRewardedInterstitial = null
            ad.show(launcher) { rewardItem ->
                Log.e(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
            }
        } else {
            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity || isOnboardingActive) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground! Discarding unlock rewarded ad to prevent closing the app.")
                readyUnlockRewardedInterstitial = null
                return
            }
            Log.e(TAG, "Another app is open! Minimizing active app to Home screen and queueing unlock rewarded interstitial.")
            readyUnlockRewardedInterstitial = ad
            isRewardedInterstitialPendingOnResume = true
            bringLauncherToHome(appContext)

            mainHandler.postDelayed({
                showLauncherRewardedInterstitialIfReady(appContext)
            }, 1_500L)
        }
    }

    private fun requestAndShowUnlockRewardedInterstitial(
        context: Context,
        waterfallUnits: List<String>? = null,
        attempt: Int = 0,
        startIndex: Int = unlockRewardedRoundRobinIndex,
        floorCount: Int = 0,
        regularPoolSize: Int = 0
    ) {
        if (!isUnlockAdEnabled || !isAdRequestAllowed(context)) {
            Log.e(TAG, "unlock_ad is false or security bypass active. Aborting unlock rewarded interstitial request.")
            isRequestingUnlockRewardedInterstitial = false
            return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val shownCount = prefs.getInt(KEY_UNLOCK_ADS_SHOWN_COUNT, 0)
        if (unlockAdMaxLimit == 0 || (unlockAdMaxLimit > 0 && shownCount >= unlockAdMaxLimit)) {
            Log.e(TAG, "Reached unlock ad limit of $unlockAdMaxLimit (shown: $shownCount). Aborting request.")
            isRequestingUnlockRewardedInterstitial = false
            return
        }

        if (isAnyAdInFlightOrShowing() && attempt == 0) {
            Log.d(TAG, "Ad is already showing or in-flight. Skipping unlock rewarded interstitial request.")
            isRequestingUnlockRewardedInterstitial = false
            return
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == false || !context.isDefaultLauncher()) {
            Log.e(TAG, "Screen is off or not default launcher. Aborting ad request.")
            isRequestingUnlockRewardedInterstitial = false
            return
        }

        val hybrid = if (waterfallUnits == null) {
            buildHybridRewardedWaterfall(unlockRewardedRoundRobinIndex)
        } else {
            HybridWaterfallResult(waterfallUnits, floorCount, regularPoolSize, startIndex)
        }

        val units = hybrid.units
        if (units.isEmpty()) {
            isRequestingUnlockRewardedInterstitial = false
            Log.e(TAG, "No rewarded interstitial units available. Falling back to standard unlock interstitial!")
            requestAndShowUnlockInterstitial(context)
            return
        }

        if (attempt >= units.size) {
            Log.e(TAG, "All ${units.size} Rewarded Interstitial units returned No Fill or failed. Falling back to standard Interstitial waterfall!")
            isRequestingUnlockRewardedInterstitial = false
            if (hybrid.regularPoolSize > 0) {
                unlockRewardedRoundRobinIndex = (hybrid.regularStartIndex + 1) % hybrid.regularPoolSize
            }
            requestAndShowUnlockInterstitial(context)
            return
        }

        val appContext = context.applicationContext
        val rawUnit = units[attempt]
        val adUnit = if (isTestMode) TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID else rawUnit
        val isFloor = attempt < hybrid.floorCount
        val stepLabel = if (isFloor) {
            if (attempt == 0 && highFloorRewardedInterstitialUnitId.isNotBlank()) "High Floor (Step A)"
            else "Medium Floor (Step B)"
        } else {
            val regStep = attempt - hybrid.floorCount + 1
            val poolIdx = if (hybrid.regularPoolSize > 0) (hybrid.regularStartIndex + attempt - hybrid.floorCount) % hybrid.regularPoolSize else 0
            "Regular Unit $regStep (Index $poolIdx)"
        }

        Log.e(TAG, "Executing unlock rewarded interstitial waterfall [$stepLabel] with unit: $adUnit (${attempt + 1}/${units.size})")

        val adRequest = buildHighCpmInterstitialRequest(adUnit)

        RewardedInterstitialAd.load(
            adRequest,
            object : AdLoadCallback<RewardedInterstitialAd> {
                override fun onAdLoaded(ad: RewardedInterstitialAd) {
                    synchronized(AdMobManager) {
                        isRequestingUnlockRewardedInterstitial = false
                        readyUnlockRewardedInterstitial = ad
                        if (!isFloor && hybrid.regularPoolSize > 0) {
                            val regIdx = (hybrid.regularStartIndex + attempt - hybrid.floorCount) % hybrid.regularPoolSize
                            unlockRewardedRoundRobinIndex = (regIdx + 1) % hybrid.regularPoolSize
                            Log.e(TAG, "Unlock Rewarded Interstitial waterfall SUCCESS! $stepLabel loaded. Next regular index: $unlockRewardedRoundRobinIndex")
                        } else {
                            Log.e(TAG, "Unlock Rewarded Interstitial waterfall SUCCESS! $stepLabel loaded. Preserving regular index: $unlockRewardedRoundRobinIndex")
                        }
                    }
                    val respInfo = ad.getResponseInfo()
                    val netName = respInfo.loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    val adptClass = respInfo.loadedAdSourceResponseInfo?.adapterClassName ?: respInfo.adapterClassName ?: "Standard"
                    Log.e(TAG, "Rewarded Interstitial SUCCESS! Ad returned by $stepLabel: Network=$netName, Adapter=$adptClass! Displaying ad...")
                    mainHandler.post {
                        displayUnlockRewardedInterstitial(appContext, ad)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    synchronized(AdMobManager) {
                        isRequestingUnlockRewardedInterstitial = false
                    }
                    Log.e(TAG, "Unlock rewarded interstitial waterfall [$stepLabel] failed: ${loadAdError.message} (code ${loadAdError.code}). Advancing...")

                    val currentPm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (currentPm?.isInteractive == true && appContext.isDefaultLauncher() && isUnlockAdEnabled) {
                        mainHandler.post {
                            requestAndShowUnlockRewardedInterstitial(
                                context = appContext,
                                waterfallUnits = units,
                                attempt = attempt + 1,
                                startIndex = hybrid.regularStartIndex,
                                floorCount = hybrid.floorCount,
                                regularPoolSize = hybrid.regularPoolSize
                            )
                        }
                    } else {
                        Log.e(TAG, "Screen went off or no longer default launcher during rewarded waterfall. Stopping.")
                    }
                }
            }
        )
    }

    fun cancelUnlockInterstitial(clearCachedAd: Boolean = false) {
        pendingUnlockRunnable?.let {
            mainHandler.removeCallbacks(it)
            pendingUnlockRunnable = null
        }
        if (clearCachedAd) {
            readyUnlockInterstitial = null
            readyUnlockRewardedInterstitial = null
            isInterstitialPendingOnResume = false
            isRewardedInterstitialPendingOnResume = false
        }
    }

    /**
     * Immediately stops all scheduled ad timers and clears any cached/preloaded ads
     * after a user completes premium purchase.
     */
    fun disableAdsForPremium() {
        cancelUnlockInterstitial(clearCachedAd = true)
        mainHandler.post {
            try {
                isSharedBannerLoading = false
                isSharedBannerImpressionCounted = false
                sharedBannerView?.let { banner ->
                    (banner.parent as? ViewGroup)?.removeView(banner)
                    banner.destroy()
                }
                sharedBannerView = null
                sharedBannerContainer?.get()?.visibility = View.GONE
            } catch (_: Exception) {}
        }
        synchronized(AdMobManager) {
            preloadedInterstitial = null
            preloadedAppOpenAd = null
            try { preloadedNativeAd?.destroy() } catch (_: Exception) {}
            preloadedNativeAd = null
            try { preloadedExtraNativeAd?.destroy() } catch (_: Exception) {}
            preloadedExtraNativeAd = null
            isPreloading = false
            isPreloadingNative = false
            isPreloadingExtraNative = false
            isPreloadingAppOpen = false
        }
        Log.i(TAG, "All ad timers and preloaded ads cleared after premium purchase.")
    }

    fun showLauncherRewardedInterstitialIfReady(context: Context): Boolean {
        if (PaymentManager.isPaymentDone(context)) return false
        if (isLauncherAdShowing) return false

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == false || !context.isDefaultLauncher()) {
            return false
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
            ?: (currentForegroundActivity?.get() as? app.lawnchair.LawnchairLauncher)

        if (launcher == null || launcher.isFinishing || launcher.isDestroyed ||
            !launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (unlockRetryCount < 5) {
                unlockRetryCount++
                Log.d(TAG, "Launcher activity not in foreground yet to show unlock rewarded interstitial. Retrying in 2s ($unlockRetryCount/5).")
                mainHandler.postDelayed({ showLauncherRewardedInterstitialIfReady(context) }, 2_000L)
            } else {
                Log.d(TAG, "Launcher activity not in foreground after 5 retries. Waiting for next launcher resume.")
                unlockRetryCount = 0
            }
            return false
        }

        unlockRetryCount = 0
        val ad = readyUnlockRewardedInterstitial
        if (ad != null) {
            Log.e(TAG, "Showing Launcher Rewarded Interstitial ad on LawnchairLauncher!")
            isLauncherAdShowing = true
            readyUnlockRewardedInterstitial = null
            ad.show(launcher) { rewardItem ->
                Log.e(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
            }
            return true
        }
        return false
    }

    fun isUnlockTimerPending(): Boolean = pendingUnlockRunnable != null

    fun showLauncherInterstitialIfReady(context: Context): Boolean {
        if (PaymentManager.isPaymentDone(context)) return false
        if (isLauncherAdShowing) return false

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == false || !context.isDefaultLauncher()) {
            return false
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
            ?: (currentForegroundActivity?.get() as? app.lawnchair.LawnchairLauncher)

        if (launcher == null || launcher.isFinishing || launcher.isDestroyed ||
            !launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (unlockRetryCount < 5) {
                unlockRetryCount++
                Log.d(TAG, "Launcher activity not in foreground yet to show unlock interstitial. Retrying in 2s ($unlockRetryCount/5).")
                mainHandler.postDelayed({ showLauncherInterstitialIfReady(context) }, 2_000L)
            } else {
                Log.d(TAG, "Launcher activity not in foreground after 5 retries. Waiting for next launcher resume.")
                unlockRetryCount = 0
            }
            return false
        }

        unlockRetryCount = 0
        val ad = readyUnlockInterstitial
        if (ad != null) {
            Log.e(TAG, "Showing Launcher Interstitial ad on LawnchairLauncher!")
            isLauncherAdShowing = true
            readyUnlockInterstitial = null
            ad.show(launcher)
            return true
        }
        return false
    }

    /**
     * Sequential, randomized App Open waterfall.
     * When user taps an app (e.g. Instagram):
     * 1. Requests Unit 1.
     * 2. If Unit 1 returns No Fill -> sequentially requests Unit 2 (NOT simultaneously).
     * 3. If Unit 2 returns No Fill -> sequentially requests Unit 3.
     * 4. As soon as an ad loads: brings launcher to Home and displays the App Open ad!
     */
    fun requestAndShowAppOpenAd(
        context: Context,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (!app.lawnchair.config.RemoteConfigManager.isUseAppOpen(context) || !isAdRequestAllowed(context)) {
            Log.e(TAG, "use_appopen is false or security bypass active. Aborting App Open ad request.")
            onAllFailed?.invoke()
            return
        }

        if (isAnyAdInFlightOrShowing()) {
            Log.e(TAG, "An ad is already in-flight or showing. Skipping App Open ad request.")
            onAllFailed?.invoke()
            return
        }

        synchronized(this) {
            if (isRequestingAppOpenAd) {
                Log.d(TAG, "App Open ad request already in-flight. Skipping duplicate.")
                return
            }
            isRequestingAppOpenAd = true
        }

        val ctx = context.applicationContext
        val isAdxUnlock = app.lawnchair.config.RemoteConfigManager.isUseAdxOnUnlock(ctx) || isUseAdxOnUnlock || isUseAdxLauncher
        val isNetworkFallback = app.lawnchair.config.RemoteConfigManager.isEnableNetworkFallbackLauncher(ctx)
        val adx = if (adxAppOpenUnits.isNotEmpty()) adxAppOpenUnits else listOfNotNull(adxAppOpenUnitId.takeIf { it.isNotBlank() })
        val admob = if (admobAppOpenUnits.isNotEmpty()) admobAppOpenUnits else appOpenUnits.filter { it.isNotBlank() }
        val availableUnits = if (isAdxUnlock) {
            val list = mutableListOf<String>()
            list.addAll(adx)
            if (isNetworkFallback) list.addAll(admob)
            list.distinct()
        } else {
            val list = mutableListOf<String>()
            list.addAll(admob)
            if (isNetworkFallback) list.addAll(adx)
            list.distinct()
        }.ifEmpty { appOpenUnits.filter { it.isNotBlank() } }
        if (availableUnits.isEmpty()) {
            Log.e(TAG, "No App Open units available. Aborting App Open request.")
            isRequestingAppOpenAd = false
            onAllFailed?.invoke()
            return
        }

        val startIndex = appOpenRoundRobinIndex % availableUnits.size
        Log.e(TAG, "Starting sequential index-wise App Open waterfall with ${availableUnits.size} units starting at index $startIndex (Unit: ${availableUnits[startIndex]})")
        executeAppOpenWaterfall(context.applicationContext, availableUnits, attempt = 0, startIndex = startIndex, onAdLoaded = onAdLoaded, onDismiss = onDismiss, onAllFailed = onAllFailed)
    }

    private fun executeAppOpenWaterfall(
        appContext: Context,
        waterfallUnits: List<String>,
        attempt: Int,
        startIndex: Int,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (attempt >= waterfallUnits.size) {
            Log.e(TAG, "All ${waterfallUnits.size} App Open units returned No Fill or failed. App Open waterfall finished cleanly.")
            isRequestingAppOpenAd = false
            appOpenRoundRobinIndex = (startIndex + 1) % waterfallUnits.size
            saveRoundRobinIndex(appContext, KEY_IDX_APP_OPEN, appOpenRoundRobinIndex)
            onAllFailed?.invoke()
            return
        }

        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val rawUnitId = waterfallUnits[actualIndex]
        val effectiveUnitId = if (isTestMode) TEST_APP_OPEN_AD_UNIT_ID else rawUnitId
        val stepNum = attempt + 1
        Log.e(TAG, "Requesting App Open ad unit $stepNum/${waterfallUnits.size} (Index $actualIndex): $effectiveUnitId (sequential index-wise)")

        val adRequest = buildHighCpmInterstitialRequest(effectiveUnitId)
        AppOpenAd.load(
            adRequest,
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    isRequestingAppOpenAd = false
                    appOpenRoundRobinIndex = (actualIndex + 1) % waterfallUnits.size
                    Log.e(TAG, "App Open unit $stepNum SUCCESS! Loaded unit: $effectiveUnitId. Next round-robin index: $appOpenRoundRobinIndex. Preparing display...")
                    onAdLoaded?.invoke()
                    mainHandler.post {
                        displayAppOpenAd(appContext, ad, onDismiss)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "App Open unit $stepNum (Index $actualIndex) failed: ${loadAdError.message} (code ${loadAdError.code}). Advancing to next index sequentially...")
                    mainHandler.post {
                        executeAppOpenWaterfall(appContext, waterfallUnits, attempt + 1, startIndex, onAdLoaded, onDismiss, onAllFailed)
                    }
                }
            }
        )
    }

    private fun displayAppOpenAd(context: Context, ad: AppOpenAd, onDismiss: (() -> Unit)? = null) {
        if (isLauncherAdShowing || isAppOpenAdShowing) {
            Log.e(TAG, "An ad is already showing fullscreen! Discarding App Open Ad to prevent duplicate ads.")
            onDismiss?.invoke()
            return
        }

        val appContext = context.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        Log.e(TAG, "Displaying App Open Ad: Network=$networkName, Adapter=$adapterClass, UnitId=${ad.adUnitId}")

        ad.adEventCallback = object : AppOpenAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "app_open", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "app_open", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("app_open")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "App Open Ad dismissed by user (Network=$networkName).")
                synchronized(AdMobManager) {
                    isAppOpenAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "App Open Ad failed to show: ${fullScreenContentError.message}")
                synchronized(AdMobManager) {
                    isAppOpenAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdShowedFullScreenContent() {
                synchronized(AdMobManager) {
                    isAppOpenAdShowing = true
                    Log.e(TAG, "App Open Ad SHOWING FULLSCREEN: Network=$networkName, Adapter=$adapterClass!")
                }
            }
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
        val isResumed = launcher != null &&
            !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        if (isResumed) {
            Log.e(TAG, "Launcher is in foreground. Showing App Open ad immediately.")
            isAppOpenAdShowing = true
            ad.show(launcher)
        } else {
            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity || isOnboardingActive) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground! Discarding App Open ad to prevent closing the app.")
                onDismiss?.invoke()
                return
            }
            // Another app (e.g. Instagram) is open: minimize it back to Home first, then show the ad on Launcher
            Log.e(TAG, "Another app is open! Minimizing active app to Home screen and showing App Open ad.")
            bringLauncherToHome(appContext)

            mainHandler.postDelayed({
                val currentLauncher = app.lawnchair.LawnchairLauncher.instance
                if (currentLauncher != null && !currentLauncher.isFinishing && !currentLauncher.isDestroyed) {
                    isAppOpenAdShowing = true
                    ad.show(currentLauncher)
                } else {
                    val act = currentForegroundActivity?.get()
                    if (act != null && !act.isFinishing && !act.isDestroyed) {
                        isAppOpenAdShowing = true
                        ad.show(act)
                    } else {
                        onDismiss?.invoke()
                    }
                }
            }, 600L)
        }
    }

    @Volatile private var isRequestingAppOpenInterstitial = false

    /**
     * Sequentially loads an Interstitial Ad from LAUNCHER_UNLOCK_INTERSTITIAL_UNITS for App Open trigger.
     * When loaded, brings the launcher home and shows the Interstitial ad fullscreen.
     */
    fun requestAndShowAppOpenInterstitial(
        context: Context,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (!app.lawnchair.config.RemoteConfigManager.isUseAppOpenInterstitial(context) || !isAdRequestAllowed(context)) {
            Log.e(TAG, "use_appopen_interstitial is false or security bypass active. Aborting request.")
            onAllFailed?.invoke()
            return
        }

        if (isAnyAdInFlightOrShowing()) {
            Log.e(TAG, "An ad is already in-flight or showing. Skipping App Open Interstitial request.")
            onAllFailed?.invoke()
            return
        }

        synchronized(this) {
            if (isRequestingAppOpenInterstitial) {
                Log.d(TAG, "App Open Interstitial request already in-flight. Skipping duplicate.")
                return
            }
            isRequestingAppOpenInterstitial = true
        }

        val hybrid = buildHybridUnlockWaterfall(context, appOpenInterstitialRoundRobinIndex)
        if (hybrid.units.isEmpty()) {
            Log.e(TAG, "No Interstitial units available for App Open Interstitial. Aborting.")
            isRequestingAppOpenInterstitial = false
            onAllFailed?.invoke()
            return
        }

        Log.e(TAG, "Starting sequential App Open Interstitial waterfall with ${hybrid.units.size} units (Floors: ${hybrid.floorCount}, Regular Pool: ${hybrid.regularPoolSize}, Start Index: ${hybrid.regularStartIndex})")
        executeAppOpenInterstitialWaterfall(
            appContext = context.applicationContext,
            waterfallUnits = hybrid.units,
            attempt = 0,
            startIndex = hybrid.regularStartIndex,
            floorCount = hybrid.floorCount,
            regularPoolSize = hybrid.regularPoolSize,
            onAdLoaded = onAdLoaded,
            onDismiss = onDismiss,
            onAllFailed = onAllFailed
        )
    }

    private fun executeAppOpenInterstitialWaterfall(
        appContext: Context,
        waterfallUnits: List<String>,
        attempt: Int,
        startIndex: Int,
        floorCount: Int = 0,
        regularPoolSize: Int = 0,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (attempt >= waterfallUnits.size) {
            Log.e(TAG, "All ${waterfallUnits.size} Interstitial units returned No Fill or failed. App Open Interstitial waterfall completed.")
            isRequestingAppOpenInterstitial = false
            if (regularPoolSize > 0) {
                appOpenInterstitialRoundRobinIndex = (startIndex + 1) % regularPoolSize
                saveRoundRobinIndex(appContext, KEY_IDX_APP_OPEN_INTERSTITIAL, appOpenInterstitialRoundRobinIndex)
            }
            if (app.lawnchair.config.RemoteConfigManager.isEnableCctLauncherFallback(appContext)) {
                Log.e(TAG, "Triggering CCT launcher fallback for App Open Interstitial...")
                CctHelper.openCctFallback(appContext, isOrganic = false)
            }
            onAllFailed?.invoke()
            return
        }

        val rawUnitId = waterfallUnits[attempt]
        val effectiveUnitId = if (isTestMode) TEST_INTERSTITIAL_AD_UNIT_ID else rawUnitId
        val isFloor = attempt < floorCount
        val stepLabel = if (isFloor) {
            if (attempt == 0 && highFloorInterstitialUnitId.isNotBlank()) "High Floor (Step A)"
            else "Medium Floor (Step B)"
        } else {
            val regStep = attempt - floorCount + 1
            val poolIdx = if (regularPoolSize > 0) (startIndex + attempt - floorCount) % regularPoolSize else 0
            "Regular Unit $regStep (Index $poolIdx)"
        }

        Log.e(TAG, "Requesting App Open Interstitial [$stepLabel] with unit: $effectiveUnitId (${attempt + 1}/${waterfallUnits.size})")

        val adRequest = buildHighCpmInterstitialRequest(effectiveUnitId)
        InterstitialAd.load(
            adRequest,
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    isRequestingAppOpenInterstitial = false
                    if (!isFloor && regularPoolSize > 0) {
                        val regIdx = (startIndex + attempt - floorCount) % regularPoolSize
                        appOpenInterstitialRoundRobinIndex = (regIdx + 1) % regularPoolSize
                        saveRoundRobinIndex(appContext, KEY_IDX_APP_OPEN_INTERSTITIAL, appOpenInterstitialRoundRobinIndex)
                        Log.e(TAG, "App Open Interstitial [$stepLabel] SUCCESS! Loaded unit: $effectiveUnitId. Next regular round-robin index: $appOpenInterstitialRoundRobinIndex.")
                    } else {
                        Log.e(TAG, "App Open Interstitial [$stepLabel] SUCCESS! Loaded unit: $effectiveUnitId. Preserving regular round-robin index: $appOpenInterstitialRoundRobinIndex.")
                    }
                    onAdLoaded?.invoke()
                    mainHandler.post {
                        displayAppOpenInterstitial(appContext, ad, onDismiss)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "App Open Interstitial [$stepLabel] failed: ${loadAdError.message} (code ${loadAdError.code}). Advancing...")
                    mainHandler.post {
                        executeAppOpenInterstitialWaterfall(
                            appContext = appContext,
                            waterfallUnits = waterfallUnits,
                            attempt = attempt + 1,
                            startIndex = startIndex,
                            floorCount = floorCount,
                            regularPoolSize = regularPoolSize,
                            onAdLoaded = onAdLoaded,
                            onDismiss = onDismiss,
                            onAllFailed = onAllFailed
                        )
                    }
                }
            }
        )
    }

    private fun displayAppOpenInterstitial(context: Context, ad: InterstitialAd, onDismiss: (() -> Unit)? = null) {
        if (isLauncherAdShowing || isAppOpenAdShowing) {
            Log.e(TAG, "An ad is already showing fullscreen! Discarding App Open Interstitial to prevent duplicate ads.")
            onDismiss?.invoke()
            return
        }

        val appContext = context.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        Log.e(TAG, "Displaying App Open Interstitial: Network=$networkName, Adapter=$adapterClass, UnitId=${ad.adUnitId}")

        ad.adEventCallback = object : InterstitialAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("app_open_interstitial")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "App Open Interstitial dismissed by user (Network=$networkName).")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "App Open Interstitial failed to show: ${fullScreenContentError.message}")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdShowedFullScreenContent() {
                synchronized(AdMobManager) {
                    isLauncherAdShowing = true
                    Log.e(TAG, "App Open Interstitial SHOWING FULLSCREEN: Network=$networkName, Adapter=$adapterClass!")
                }
            }
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
        val isResumed = launcher != null &&
            !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        if (isResumed) {
            Log.e(TAG, "Launcher is in foreground. Showing App Open Interstitial immediately.")
            isLauncherAdShowing = true
            ad.show(launcher)
        } else {
            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity || isOnboardingActive) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground! Discarding App Open Interstitial to prevent closing the app.")
                onDismiss?.invoke()
                return
            }
            // Another app (e.g. Instagram) is open: minimize it back to Home first, then show the Interstitial on Launcher
            Log.e(TAG, "Another app is open! Minimizing active app to Home screen and showing App Open Interstitial.")
            bringLauncherToHome(appContext)

            mainHandler.postDelayed({
                val currentLauncher = app.lawnchair.LawnchairLauncher.instance
                if (currentLauncher != null && !currentLauncher.isFinishing && !currentLauncher.isDestroyed) {
                    isLauncherAdShowing = true
                    ad.show(currentLauncher)
                } else {
                    val act = currentForegroundActivity?.get()
                    if (act != null && !act.isFinishing && !act.isDestroyed) {
                        isLauncherAdShowing = true
                        ad.show(act)
                    } else {
                        onDismiss?.invoke()
                    }
                }
            }, 600L)
        }
    }

    /**
     * Sequentially loads a Rewarded Interstitial Ad for App Open trigger.
     * When loaded, brings the launcher home and shows the Rewarded Interstitial ad fullscreen.
     * If all fail / No fill, automatically falls back to standard App Open Interstitial.
     */
    @Volatile private var isRequestingAppOpenRewardedInterstitial = false

    fun requestAndShowAppOpenRewardedInterstitial(
        context: Context,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (!app.lawnchair.config.RemoteConfigManager.isUseAppOpenRewardedInterstitial(context) || !isAdRequestAllowed(context)) {
            Log.e(TAG, "use_appopen_rewarded_interstitial is false or security bypass active. Falling back to standard app open interstitial.")
            requestAndShowAppOpenInterstitial(context, onAdLoaded, onDismiss, onAllFailed)
            return
        }

        if (isAnyAdInFlightOrShowing()) {
            Log.e(TAG, "An ad is already in-flight or showing. Skipping App Open Rewarded Interstitial request.")
            onAllFailed?.invoke()
            return
        }

        synchronized(this) {
            if (isRequestingAppOpenRewardedInterstitial) {
                Log.d(TAG, "App Open Rewarded Interstitial request already in-flight. Skipping duplicate.")
                return
            }
            isRequestingAppOpenRewardedInterstitial = true
        }

        val hybrid = buildHybridRewardedWaterfall(appOpenRewardedInterstitialRoundRobinIndex)
        if (hybrid.units.isEmpty()) {
            Log.e(TAG, "No Rewarded Interstitial units available for App Open. Falling back to standard App Open Interstitial.")
            isRequestingAppOpenRewardedInterstitial = false
            requestAndShowAppOpenInterstitial(context, onAdLoaded, onDismiss, onAllFailed)
            return
        }

        Log.e(TAG, "Starting sequential App Open Rewarded Interstitial waterfall with ${hybrid.units.size} units (Floors: ${hybrid.floorCount}, Regular Pool: ${hybrid.regularPoolSize}, Start Index: ${hybrid.regularStartIndex})")
        executeAppOpenRewardedInterstitialWaterfall(
            appContext = context.applicationContext,
            waterfallUnits = hybrid.units,
            attempt = 0,
            startIndex = hybrid.regularStartIndex,
            floorCount = hybrid.floorCount,
            regularPoolSize = hybrid.regularPoolSize,
            onAdLoaded = onAdLoaded,
            onDismiss = onDismiss,
            onAllFailed = onAllFailed
        )
    }

    private fun executeAppOpenRewardedInterstitialWaterfall(
        appContext: Context,
        waterfallUnits: List<String>,
        attempt: Int,
        startIndex: Int,
        floorCount: Int = 0,
        regularPoolSize: Int = 0,
        onAdLoaded: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onAllFailed: (() -> Unit)? = null
    ) {
        if (attempt >= waterfallUnits.size) {
            Log.e(TAG, "All ${waterfallUnits.size} Rewarded Interstitial units returned No Fill or failed. Falling back to standard App Open Interstitial waterfall!")
            isRequestingAppOpenRewardedInterstitial = false
            if (regularPoolSize > 0) {
                appOpenRewardedInterstitialRoundRobinIndex = (startIndex + 1) % regularPoolSize
            }
            requestAndShowAppOpenInterstitial(
                context = appContext,
                onAdLoaded = onAdLoaded,
                onDismiss = onDismiss,
                onAllFailed = onAllFailed
            )
            return
        }

        val rawUnitId = waterfallUnits[attempt]
        val effectiveUnitId = if (isTestMode) TEST_REWARDED_INTERSTITIAL_AD_UNIT_ID else rawUnitId
        val isFloor = attempt < floorCount
        val stepLabel = if (isFloor) {
            if (attempt == 0 && highFloorRewardedInterstitialUnitId.isNotBlank()) "High Floor (Step A)"
            else "Medium Floor (Step B)"
        } else {
            val regStep = attempt - floorCount + 1
            val poolIdx = if (regularPoolSize > 0) (startIndex + attempt - floorCount) % regularPoolSize else 0
            "Regular Unit $regStep (Index $poolIdx)"
        }

        Log.e(TAG, "Requesting App Open Rewarded Interstitial [$stepLabel] with unit: $effectiveUnitId (${attempt + 1}/${waterfallUnits.size})")

        val adRequest = buildHighCpmInterstitialRequest(effectiveUnitId)
        RewardedInterstitialAd.load(
            adRequest,
            object : AdLoadCallback<RewardedInterstitialAd> {
                override fun onAdLoaded(ad: RewardedInterstitialAd) {
                    isRequestingAppOpenRewardedInterstitial = false
                    if (!isFloor && regularPoolSize > 0) {
                        val regIdx = (startIndex + attempt - floorCount) % regularPoolSize
                        appOpenRewardedInterstitialRoundRobinIndex = (regIdx + 1) % regularPoolSize
                        Log.e(TAG, "App Open Rewarded Interstitial [$stepLabel] SUCCESS! Loaded unit: $effectiveUnitId. Next regular index: $appOpenRewardedInterstitialRoundRobinIndex.")
                    } else {
                        Log.e(TAG, "App Open Rewarded Interstitial [$stepLabel] SUCCESS! Loaded unit: $effectiveUnitId. Preserving regular index: $appOpenRewardedInterstitialRoundRobinIndex.")
                    }
                    onAdLoaded?.invoke()
                    mainHandler.post {
                        displayAppOpenRewardedInterstitial(appContext, ad, onDismiss)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "App Open Rewarded Interstitial [$stepLabel] failed: ${loadAdError.message} (code ${loadAdError.code}). Advancing...")
                    mainHandler.post {
                        executeAppOpenRewardedInterstitialWaterfall(
                            appContext = appContext,
                            waterfallUnits = waterfallUnits,
                            attempt = attempt + 1,
                            startIndex = startIndex,
                            floorCount = floorCount,
                            regularPoolSize = regularPoolSize,
                            onAdLoaded = onAdLoaded,
                            onDismiss = onDismiss,
                            onAllFailed = onAllFailed
                        )
                    }
                }
            }
        )
    }

    private fun displayAppOpenRewardedInterstitial(context: Context, ad: RewardedInterstitialAd, onDismiss: (() -> Unit)? = null) {
        if (isLauncherAdShowing || isAppOpenAdShowing) {
            Log.e(TAG, "An ad is already showing fullscreen! Discarding App Open Rewarded Interstitial to prevent duplicate ads.")
            onDismiss?.invoke()
            return
        }

        val appContext = context.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        Log.e(TAG, "Displaying App Open Rewarded Interstitial: Network=$networkName, Adapter=$adapterClass, UnitId=${ad.adUnitId}")

        ad.adEventCallback = object : RewardedInterstitialAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "rewarded_interstitial", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "rewarded_interstitial", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("app_open_rewarded_interstitial")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "App Open Rewarded Interstitial dismissed by user (Network=$networkName).")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "App Open Rewarded Interstitial failed to show: ${fullScreenContentError.message}")
                synchronized(AdMobManager) {
                    isLauncherAdShowing = false
                }
                onDismiss?.invoke()
            }

            override fun onAdShowedFullScreenContent() {
                synchronized(AdMobManager) {
                    isLauncherAdShowing = true
                    Log.e(TAG, "App Open Rewarded Interstitial SHOWING FULLSCREEN: Network=$networkName, Adapter=$adapterClass!")
                }
            }
        }

        val launcher = app.lawnchair.LawnchairLauncher.instance
        val isResumed = launcher != null &&
            !launcher.isFinishing &&
            !launcher.isDestroyed &&
            launcher.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        if (isResumed) {
            Log.e(TAG, "Launcher is in foreground. Showing App Open Rewarded Interstitial immediately.")
            isLauncherAdShowing = true
            ad.show(launcher) { rewardItem ->
                Log.e(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
            }
        } else {
            val fg = currentForegroundActivity?.get()
            if (fg is app.lawnchair.game.ArrowPuzzleActivity || isOnboardingActive) {
                Log.e(TAG, "ArrowPuzzleActivity is in foreground! Discarding App Open Rewarded Interstitial to prevent closing the app.")
                onDismiss?.invoke()
                return
            }
            Log.e(TAG, "Another app is open! Minimizing active app to Home screen and showing App Open Rewarded Interstitial.")
            bringLauncherToHome(appContext)

            mainHandler.postDelayed({
                val currentLauncher = app.lawnchair.LawnchairLauncher.instance
                if (currentLauncher != null && !currentLauncher.isFinishing && !currentLauncher.isDestroyed) {
                    isLauncherAdShowing = true
                    ad.show(currentLauncher) { rewardItem ->
                        Log.e(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
                    }
                } else {
                    val act = currentForegroundActivity?.get()
                    if (act != null && !act.isFinishing && !act.isDestroyed) {
                        isLauncherAdShowing = true
                        ad.show(act) { rewardItem ->
                            Log.e(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
                        }
                    } else {
                        onDismiss?.invoke()
                    }
                }
            }, 600L)
        }
    }

    private val pendingInterstitialListeners = mutableListOf<(Boolean) -> Unit>()

    /**
     * Preloads Interstitial Ad in background for guide app flow.
     * Stops cleanly if all steps fail — NO background retry looping.
     */
    fun preloadInterstitial(
        context: Context,
        forceOnDemand: Boolean = false,
        attempt: Int = 0,
        startIndex: Int = organicUnitIndex
    ) {
        if (getEffectiveInterstitialInterval(context) <= 0) {
            Log.d(TAG, "interstitial interval is <= 0 (disabled). Skipping preload and blocking all interstitial requests!")
            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }
        val appContext = context.applicationContext
        val fg = currentForegroundActivity?.get()
        val isInGuideActivity = fg is app.lawnchair.game.ArrowPuzzleActivity || (context is app.lawnchair.game.ArrowPuzzleActivity)
        val hasPendingListeners = synchronized(pendingInterstitialListeners) { pendingInterstitialListeners.isNotEmpty() }
        val effectiveForceOnDemand = forceOnDemand || hasPendingListeners

        if (!effectiveForceOnDemand && !isOnboardingActive) {
            Log.d(TAG, "Onboarding complete; skipping background interstitial preload (on-demand only).")
            return
        }

        if (!isInGuideActivity) {
            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        if (!isAdRequestAllowed(context)) {
            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        if (!effectiveForceOnDemand && System.currentTimeMillis() - lastInterstitialFailTime < AD_FAILURE_COOLDOWN_MS) {
            Log.d(TAG, "Interstitial preload throttled by failure cooldown (${AD_FAILURE_COOLDOWN_MS}ms).")
            return
        }

        if (preloadedInterstitial != null) {
            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(true) }
            }
            return
        }

        if (isOrganicAdShowing) {
            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        if (isPreloading) {
            return
        }

        val waterfallUnits = organicInterstitialUnits.ifEmpty { listOfNotNull(interstitialAdUnitId.takeIf { it.isNotBlank() }) }
        if (waterfallUnits.isEmpty() || attempt >= waterfallUnits.size) {
            isPreloading = false
            isRequestingOrganicInterstitial = false
            if (waterfallUnits.isNotEmpty()) {
                organicUnitIndex = (startIndex + 1) % waterfallUnits.size
                saveRoundRobinIndex(appContext, KEY_IDX_ORGANIC, organicUnitIndex)
            }
            lastInterstitialFailTime = System.currentTimeMillis()

            if (app.lawnchair.config.RemoteConfigManager.isEnableCctOrganicFallback(appContext)) {
                Log.e(TAG, "Triggering CCT organic fallback for failed interstitial cascade...")
                CctHelper.openCctFallback(appContext, isOrganic = true)
            }

            synchronized(pendingInterstitialListeners) {
                val copy = pendingInterstitialListeners.toList()
                pendingInterstitialListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        isPreloading = true
        isRequestingOrganicInterstitial = true
        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val adUnitToLoad = waterfallUnits[actualIndex]

        Log.e(TAG, "Interstitial Waterfall: Attempt ${attempt + 1}/${waterfallUnits.size} at unit $adUnitToLoad (Index $actualIndex)")

        val adRequest = buildHighCpmInterstitialRequest(adUnitToLoad)
        InterstitialAd.load(
            adRequest,
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    isPreloading = false
                    isRequestingOrganicInterstitial = false
                    preloadedInterstitial = ad
                    organicUnitIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(appContext, KEY_IDX_ORGANIC, organicUnitIndex)
                    lastInterstitialFailTime = 0L

                    val respInfo = ad.getResponseInfo()
                    val netName = respInfo.loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    val adptClass = respInfo.loadedAdSourceResponseInfo?.adapterClassName ?: respInfo.adapterClassName ?: "Standard"
                    Log.e(TAG, "Interstitial Waterfall SUCCESS! Network=$netName, Adapter=$adptClass, UnitId=${ad.adUnitId} (Index $actualIndex/${waterfallUnits.size}). NextIndex=$organicUnitIndex.")

                    synchronized(pendingInterstitialListeners) {
                        val copy = pendingInterstitialListeners.toList()
                        pendingInterstitialListeners.clear()
                        copy.forEach { it.invoke(true) }
                    }

                    ad.adEventCallback = object : InterstitialAdEventCallback {
                        private var paidFired = false

                        override fun onAdPaid(adValue: AdValue) {
                            paidFired = true
                            logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", netName, adValue)
                        }

                        override fun onAdImpression() {
                            mainHandler.postDelayed({
                                if (!paidFired) {
                                    logAdImpressionToFirebase(appContext, ad.adUnitId, "interstitial", netName)
                                }
                            }, 300L)
                        }

                        override fun onAdClicked() {
                            notifyAdClicked("preloaded_interstitial")
                        }

                        override fun onAdDismissedFullScreenContent() {
                            Log.e(TAG, "Interstitial dismissed by user.")
                            isOrganicAdShowing = false
                            preloadedInterstitial = null
                        }

                        override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                            Log.e(TAG, "Interstitial failed to show: ${fullScreenContentError.message}")
                            isOrganicAdShowing = false
                            preloadedInterstitial = null
                        }

                        override fun onAdShowedFullScreenContent() {
                            isOrganicAdShowing = true
                            Log.e(TAG, "Interstitial showed full screen successfully!")
                        }
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    isPreloading = false
                    preloadedInterstitial = null
                    Log.e(TAG, "Interstitial Waterfall FAILED on unit $adUnitToLoad (Attempt ${attempt + 1}/${waterfallUnits.size}): ${loadAdError.message} (code ${loadAdError.code})")

                    mainHandler.post {
                        preloadInterstitial(
                            context = appContext,
                            forceOnDemand = true,
                            attempt = attempt + 1,
                            startIndex = startIndex
                        )
                    }
                }
            }
        )
    }

    fun waitForOrLoadInterstitial(activity: Activity, callback: (Boolean) -> Unit) {
        if (getEffectiveInterstitialInterval(activity) <= 0) {
            callback.invoke(false)
            return
        }
        if (preloadedInterstitial != null) {
            callback.invoke(true)
            return
        }
        val waterfallUnits = organicInterstitialUnits.ifEmpty { listOfNotNull(interstitialAdUnitId.takeIf { it.isNotBlank() }) }
        if (waterfallUnits.isEmpty()) {
            callback.invoke(false)
            return
        }
        synchronized(pendingInterstitialListeners) {
            pendingInterstitialListeners.add(callback)
        }
        if (!isPreloading) {
            preloadInterstitial(activity, forceOnDemand = true)
        }
    }

    fun showAlternatingFullScreenAdOnNavigation(
        activity: Activity,
        onShowLoading: () -> Unit,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        if (getEffectiveInterstitialInterval(activity) <= 0 || !isAdRequestAllowed(activity)) {
            Log.d(TAG, "interstitial interval disabled or security bypass active. Bypassing navigation ad.")
            onProceed()
            return
        }
        if (isOrganicAdShowing || isAdCurrentlyShowing()) {
            onProceed()
            return
        }

        // Anti-Rapid Tap Guard
        if (isSingleTapChainRunning) {
            Log.d(TAG, "Full-screen ad chain already in-flight. Proceeding directly.")
            onProceed()
            return
        }

        try {
            // 1. Dynamic Single Tap Ad Chain from Remote Config
            val chain = app.lawnchair.config.RemoteConfigManager.getSingleTapAdChain(activity)
            if (chain.isNotEmpty()) {
                isSingleTapChainRunning = true
                Log.e(TAG, "showAlternatingFullScreenAdOnNavigation: Running single_tap_ad_chain (${chain.size} items: $chain)")
                executeSingleTapAdChain(activity, chain, 0, onShowLoading, onHideLoading) {
                    isSingleTapChainRunning = false
                    onProceed()
                }
                return
            } else {
                Log.e(TAG, "showAlternatingFullScreenAdOnNavigation: single_tap_ad_chain is empty. Doing nothing, proceeding directly to screen.")
                onProceed()
                return
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in showAlternatingFullScreenAdOnNavigation: ${e.message}", e)
            isSingleTapChainRunning = false
            onHideLoading()
            onProceed()
        }
    }

    fun showInterstitialOnNavigation(
        activity: Activity,
        onShowLoading: () -> Unit,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        showAlternatingFullScreenAdOnNavigation(activity, onShowLoading, onHideLoading, onProceed)
    }

    /**
     * Executes the organic single tap ad chain on App Exit confirmation.
     * Uses RemoteConfig's organic_single_tap_ad_chain ("interstitial", "native", "appopen").
     * Follows active network flags (AdX vs AdMob) precisely.
     */
    fun triggerExitSingleTapAdChain(
        activity: Activity,
        onShowLoading: () -> Unit,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        if (!isAdRequestAllowed(activity)) {
            Log.d(TAG, "triggerExitSingleTapAdChain: Ads not allowed. Exiting immediately.")
            onProceed()
            return
        }

        try {
            val configuredChain = app.lawnchair.config.RemoteConfigManager.getOrganicSingleTapAdChain(activity)
            val chain = if (configuredChain.isNotEmpty()) configuredChain else listOf("interstitial", "native", "appopen")
            Log.e(TAG, "triggerExitSingleTapAdChain: Running exit ad chain (${chain.size} items: $chain)")
            isSingleTapChainRunning = true
            executeSingleTapAdChain(activity, chain, 0, onShowLoading, onHideLoading) {
                isSingleTapChainRunning = false
                onProceed()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in triggerExitSingleTapAdChain: ${e.message}", e)
            isSingleTapChainRunning = false
            onHideLoading()
            onProceed()
        }
    }

    private fun triggerNextPreloadInChain(activity: Activity, chain: List<String>, currentStepIndex: Int) {
        for (i in (currentStepIndex + 1) until chain.size) {
            val nextType = chain[i].trim().lowercase()
            when (nextType) {
                "native", "native_fullscreen", "fullscreen_native" -> {
                    if (preloadedNativeAd == null && !isPreloadingNative) {
                        Log.e(TAG, "single_tap_ad_chain lookahead: Triggering preload for next ad 'native' (Step ${i + 1}/${chain.size})")
                        preloadNativeAd(activity, forceOnDemand = true)
                        return
                    }
                }
                "appopen", "app_open", "open" -> {
                    if (preloadedAppOpenAd == null && !isPreloadingAppOpen) {
                        Log.e(TAG, "single_tap_ad_chain lookahead: Triggering preload for next ad 'appopen' (Step ${i + 1}/${chain.size})")
                        preloadAppOpenAd(activity)
                        return
                    }
                }
                "interstitial", "inter", "inters" -> {
                    if (preloadedInterstitial == null && !isPreloading) {
                        Log.e(TAG, "single_tap_ad_chain lookahead: Triggering preload for next ad 'interstitial' (Step ${i + 1}/${chain.size})")
                        preloadInterstitial(activity, forceOnDemand = true)
                        return
                    }
                }
            }
        }
    }

    fun executeSingleTapAdChain(
        activity: Activity,
        chain: List<String>,
        stepIndex: Int,
        onShowLoading: () -> Unit,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            isSingleTapChainRunning = false
            onProceed()
            return
        }
        if (!isAdRequestAllowed(activity)) {
            isSingleTapChainRunning = false
            onHideLoading()
            onProceed()
            return
        }
        if (stepIndex >= chain.size) {
            Log.e(TAG, "executeSingleTapAdChain: All ${chain.size} ads in chain completed! Proceeding to target screen.")
            isSingleTapChainRunning = false
            onHideLoading()
            onProceed()
            return
        }

        val adType = chain[stepIndex].trim().lowercase()
        Log.e(TAG, "executeSingleTapAdChain: [Step ${stepIndex + 1}/${chain.size}] -> Triggering format '$adType' on-demand")

        val proceedToNextAd: () -> Unit = {
            mainHandler.postDelayed({
                if (!activity.isFinishing && !activity.isDestroyed) {
                    executeSingleTapAdChain(activity, chain, stepIndex + 1, onShowLoading, onHideLoading, onProceed)
                } else {
                    onProceed()
                }
            }, 300L)
        }

        when (adType) {
            "interstitial", "inter", "inters" -> {
                if (preloadedInterstitial != null) {
                    showInterstitial(activity) {
                        proceedToNextAd()
                    }
                    return
                }
                onShowLoading()
                waitForOrLoadInterstitial(activity) { loaded ->
                    mainHandler.post {
                        onHideLoading()
                        val currentAct = currentForegroundActivity?.get() ?: activity
                        if (loaded && preloadedInterstitial != null && !currentAct.isFinishing && !currentAct.isDestroyed) {
                            showInterstitial(currentAct) {
                                proceedToNextAd()
                            }
                        } else {
                            Log.e(TAG, "executeSingleTapAdChain: Interstitial failed to load / No fill, advancing to next ad.")
                            proceedToNextAd()
                        }
                    }
                }
            }
            "cct", "link", "web", "browser" -> {
                val targetUrl = AdPoolManager.getNextAdUrl(activity)
                if (targetUrl.isBlank()) {
                    Log.e(TAG, "executeSingleTapAdChain: CCT requested but ad pool links are empty. Skipping CCT, advancing to next ad.")
                    proceedToNextAd()
                    return
                }
                pendingInAppChainCallback = proceedToNextAd
                try {
                    val opened = CctHelper.openAffiliateUrl(activity, targetUrl)
                    if (!opened) {
                        Log.e(TAG, "executeSingleTapAdChain: Failed to open CCT URL, advancing immediately.")
                        pendingInAppChainCallback = null
                        proceedToNextAd()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "executeSingleTapAdChain: Error opening CCT URL", e)
                    pendingInAppChainCallback = null
                    proceedToNextAd()
                }
            }
            "native", "native_fullscreen", "fullscreen_native" -> {
                if (preloadedNativeAd != null) {
                    showFullScreenNativeAd(activity) {
                        proceedToNextAd()
                    }
                    return
                }
                onShowLoading()
                loadFullScreenNativeAd(activity) { loadedAd ->
                    mainHandler.post {
                        onHideLoading()
                        val currentAct = currentForegroundActivity?.get() ?: activity
                        if (loadedAd != null && !currentAct.isFinishing && !currentAct.isDestroyed) {
                            showFullScreenNativeAd(currentAct, loadedAd) {
                                proceedToNextAd()
                            }
                        } else {
                            Log.e(TAG, "executeSingleTapAdChain: Native ad failed to load / No fill, advancing to next ad.")
                            proceedToNextAd()
                        }
                    }
                }
            }
            "appopen", "app_open", "open" -> {
                showAppOpenOnNavigation(
                    activity,
                    onShowLoading,
                    onHideLoading,
                    onProceed = {
                        proceedToNextAd()
                    }
                )
            }
            else -> {
                Log.d(TAG, "executeSingleTapAdChain: Unknown ad format '$adType', skipping.")
                proceedToNextAd()
            }
        }
    }

    fun getOrganicAppOpenWaterfallUnits(): List<String> {
        // Use pre-built waterfall if available (set in updateAdConfig, same pattern as banner/native/interstitial)
        if (organicAppOpenUnits.isNotEmpty()) return organicAppOpenUnits
        // Fallback: build on-the-fly (cold start before updateAdConfig completes)
        val adx = if (adxAppOpenUnits.isNotEmpty()) adxAppOpenUnits else listOfNotNull(adxAppOpenUnitId.takeIf { it.isNotBlank() })
        val admob = if (admobAppOpenUnits.isNotEmpty()) admobAppOpenUnits else appOpenUnits.filter { it.isNotBlank() }
        val list = mutableListOf<String>()
        if (isUseAdxOrganic) {
            list.addAll(adx)
            if (useAdmobAsFallbackOrganic) list.addAll(admob)
        } else {
            list.addAll(admob)
            if (useAdmobAsFallbackOrganic) list.addAll(adx)
        }
        return list.distinct().ifEmpty { listOf(DEFAULT_APP_OPEN_AD_UNIT_ID) }
    }

    fun preloadAppOpenAd(context: Context) {
        val appContext = context.applicationContext
        if (!isAdRequestAllowed(appContext)) return
        if (preloadedAppOpenAd != null || isPreloadingAppOpen || isOrganicAdShowing) return
        val effectiveUnits = getOrganicAppOpenWaterfallUnits()
        if (effectiveUnits.isEmpty()) return
        val actualIndex = appOpenRoundRobinIndex % effectiveUnits.size
        val rawUnitId = effectiveUnits[actualIndex]
        val effectiveUnitId = if (isTestMode) TEST_APP_OPEN_AD_UNIT_ID else rawUnitId

        isPreloadingAppOpen = true
        Log.e(TAG, "Preloading App Open ad: Unit $effectiveUnitId (Index $actualIndex/${effectiveUnits.size})")
        val adRequest = buildHighCpmInterstitialRequest(effectiveUnitId)
        AppOpenAd.load(
            adRequest,
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    isPreloadingAppOpen = false
                    preloadedAppOpenAd = ad
                    appOpenRoundRobinIndex = (actualIndex + 1) % effectiveUnits.size
                    Log.e(TAG, "App Open ad preloaded successfully! Next index: $appOpenRoundRobinIndex")
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    isPreloadingAppOpen = false
                    preloadedAppOpenAd = null
                    Log.e(TAG, "App Open ad preload failed: ${loadAdError.message}")
                    appOpenRoundRobinIndex = (actualIndex + 1) % effectiveUnits.size
                }
            }
        )
    }

    fun showAppOpenOnNavigation(
        activity: Activity,
        onShowLoading: () -> Unit,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        if (!isAdRequestAllowed(activity)) {
            onProceed()
            return
        }

        val cachedAd = synchronized(AdMobManager) {
            val ad = preloadedAppOpenAd
            preloadedAppOpenAd = null
            ad
        }

        if (cachedAd != null) {
            val currentAct = currentForegroundActivity?.get() ?: activity
            displayAppOpenAdDirectly(currentAct, cachedAd, onProceed)
            return
        }

        onShowLoading()

        val effectiveUnits = getOrganicAppOpenWaterfallUnits()
        if (effectiveUnits.isEmpty()) {
            onHideLoading()
            onProceed()
            return
        }

        loadAppOpenNavigationWaterfall(
            activity = activity,
            waterfallUnits = effectiveUnits,
            attempt = 0,
            startIndex = appOpenRoundRobinIndex % effectiveUnits.size,
            onHideLoading = onHideLoading,
            onProceed = onProceed
        )
    }

    private fun loadAppOpenNavigationWaterfall(
        activity: Activity,
        waterfallUnits: List<String>,
        attempt: Int,
        startIndex: Int,
        onHideLoading: () -> Unit,
        onProceed: () -> Unit
    ) {
        if (attempt >= waterfallUnits.size) {
            mainHandler.post {
                onHideLoading()
                appOpenRoundRobinIndex = (startIndex + 1) % waterfallUnits.size
                onProceed()
            }
            return
        }

        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val rawUnitId = waterfallUnits[actualIndex]
        val effectiveUnitId = if (isTestMode) TEST_APP_OPEN_AD_UNIT_ID else rawUnitId

        val adRequest = buildHighCpmInterstitialRequest(effectiveUnitId)
        AppOpenAd.load(
            adRequest,
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    appOpenRoundRobinIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(activity, KEY_IDX_APP_OPEN, appOpenRoundRobinIndex)
                    mainHandler.post {
                        onHideLoading()
                        val currentAct = currentForegroundActivity?.get() ?: activity
                        displayAppOpenAdDirectly(currentAct, ad, onProceed)
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "showAppOpenOnNavigation failed on unit $effectiveUnitId (Index $actualIndex): ${loadAdError.message}")
                    mainHandler.post {
                        loadAppOpenNavigationWaterfall(
                            activity,
                            waterfallUnits,
                            attempt + 1,
                            startIndex,
                            onHideLoading,
                            onProceed
                        )
                    }
                }
            }
        )
    }

    private fun displayAppOpenAdDirectly(activity: Activity, ad: AppOpenAd, onDismiss: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) {
            onDismiss()
            return
        }
        val appContext = activity.applicationContext
        val responseInfo = ad.getResponseInfo()
        val sourceInfo = responseInfo.loadedAdSourceResponseInfo
        val networkName = sourceInfo?.name ?: "AdMob/AdX"
        val adapterClass = sourceInfo?.adapterClassName ?: responseInfo.adapterClassName ?: "Standard"
        Log.e(TAG, "displayAppOpenAdDirectly: Network=$networkName, Adapter=$adapterClass, UnitId=${ad.adUnitId}")

        var dismissedOrProceeded = false
        fun safeDismiss() {
            if (!dismissedOrProceeded) {
                dismissedOrProceeded = true
                isAppOpenAdShowing = false
                isOrganicAdShowing = false
                onDismiss()
            }
        }

        ad.adEventCallback = object : AppOpenAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                logAdImpressionToFirebase(appContext, ad.adUnitId, "app_open", networkName, adValue)
            }

            override fun onAdImpression() {
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(appContext, ad.adUnitId, "app_open", networkName)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("nav_app_open")
            }

            override fun onAdDismissedFullScreenContent() {
                Log.e(TAG, "App Open Ad dismissed on navigation.")
                mainHandler.post { 
                    safeDismiss()
                }
            }

            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                Log.e(TAG, "App Open Ad failed to show on navigation: ${fullScreenContentError.message}")
                mainHandler.post { safeDismiss() }
            }

            override fun onAdShowedFullScreenContent() {
                Log.e(TAG, "App Open Ad SHOWING on navigation!")
                isAppOpenAdShowing = true
                isOrganicAdShowing = true
                lastAdDisplayTime = System.currentTimeMillis()
            }
        }

        try {
            isAppOpenAdShowing = true
            isOrganicAdShowing = true
            ad.show(activity)
        } catch (e: Exception) {
            Log.e(TAG, "Exception showing App Open ad directly", e)
            safeDismiss()
        }
    }

    fun loadFullScreenNativeAd(activity: Activity, onComplete: (NativeAd?) -> Unit) {
        if (!isAdRequestAllowed(activity)) {
            onComplete(null)
            return
        }
        val waterfallUnits = organicNativeUnits.ifEmpty { listOfNotNull(nativeAdUnitId.takeIf { it.isNotBlank() }) }
        if (waterfallUnits.isEmpty()) {
            onComplete(null)
            return
        }
        loadFullScreenNativeWaterfall(activity, waterfallUnits, 0, nativeUnitIndex % waterfallUnits.size, onComplete)
    }

    private fun loadFullScreenNativeWaterfall(
        activity: Activity,
        waterfallUnits: List<String>,
        attempt: Int,
        startIndex: Int,
        onComplete: (NativeAd?) -> Unit
    ) {
        if (attempt >= waterfallUnits.size) {
            Log.e(TAG, "loadFullScreenNativeAd: All ${waterfallUnits.size} steps failed / No fill. Stopping.")
            nativeUnitIndex = (startIndex + 1) % waterfallUnits.size
            saveRoundRobinIndex(activity, KEY_IDX_NATIVE, nativeUnitIndex)
            onComplete(null)
            return
        }
        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val adUnitToLoad = waterfallUnits[actualIndex]
        Log.e(TAG, "loadFullScreenNativeAd: Requesting unit $adUnitToLoad (Index $actualIndex/${waterfallUnits.size}) on-demand")

        val nativeAdRequest = buildHighCpmNativeRequest(adUnitToLoad)
        NativeAdLoader.load(
            nativeAdRequest,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    nativeUnitIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(activity, KEY_IDX_NATIVE, nativeUnitIndex)
                    Log.e(TAG, "loadFullScreenNativeAd: SUCCESS at Index $actualIndex! NextIndex=$nativeUnitIndex.")
                    onComplete(nativeAd)
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "loadFullScreenNativeAd: FAILED on unit $adUnitToLoad (${loadAdError.message}). Advancing to next step...")
                    mainHandler.post {
                        loadFullScreenNativeWaterfall(activity, waterfallUnits, attempt + 1, startIndex, onComplete)
                    }
                }
            }
        )
    }

    fun showFullScreenNativeAd(activity: Activity, onDismissed: (() -> Unit)? = null): Boolean {
        return showFullScreenNativeAd(activity, null, onDismissed)
    }

    fun showFullScreenNativeAd(activity: Activity, customAd: NativeAd?, onDismissed: (() -> Unit)? = null): Boolean {
        if (activity.isFinishing || activity.isDestroyed || !isAdRequestAllowed(activity)) {
            onDismissed?.invoke()
            return false
        }
        val nativeAd = customAd ?: synchronized(AdMobManager) {
            val ad = preloadedNativeAd
            preloadedNativeAd = null
            ad
        }
        if (nativeAd == null) {
            onDismissed?.invoke()
            return false
        }

        try {
            updateForegroundActivity(activity)
            val density = activity.resources.displayMetrics.density
            isOrganicAdShowing = true
            lastAdDisplayTime = System.currentTimeMillis()

            val dialog = android.app.Dialog(activity, android.R.style.Theme_Light_NoTitleBar_Fullscreen).apply {
                setCancelable(false)
                try {
                    window?.let { win ->
                        androidx.core.view.WindowCompat.getInsetsController(win, win.decorView).apply {
                            isAppearanceLightStatusBars = true
                            isAppearanceLightNavigationBars = true
                        }
                    }
                } catch (_: Exception) {}
            }

            val root = FrameLayout(activity).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(Color.WHITE)
            }

            val nativeAdView = NativeAdView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            val contentBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                setPadding((20 * density).toInt(), (24 * density).toInt(), (20 * density).toInt(), (24 * density).toInt())
            }

            // Top Bar: Ad Badge + Close Button
            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (16 * density).toInt()
                }
            }

            val adBadge = TextView(activity).apply {
                text = "Ad • Sponsored"
                textSize = 10.5f
                setTextColor(app.lawnchair.theme.AppThemeColors.PRIMARY)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(app.lawnchair.theme.AppThemeColors.PRIMARY_LIGHT_TINT)
                    cornerRadius = 6 * density
                    setStroke((1 * density).toInt(), app.lawnchair.theme.AppThemeColors.PRIMARY_BORDER_TINT)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (22 * density).toInt()
                }
            }
            topBar.addView(adBadge)

            val spacer = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
            topBar.addView(spacer)

            val closeBtn = TextView(activity).apply {
                text = "✕"
                textSize = 16f
                setTextColor(Color.parseColor("#0F172A"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F1F5F9"))
                    cornerRadius = 19 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
                isClickable = false
                isFocusable = false
                visibility = View.INVISIBLE
                alpha = 0f
                setOnClickListener {
                    try { dialog.dismiss() } catch (_: Exception) {}
                }
            }
            topBar.addView(closeBtn)

            val showCloseRunnable = Runnable {
                try {
                    if (dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                        dialog.setCancelable(true)
                        closeBtn.visibility = View.VISIBLE
                        closeBtn.isClickable = true
                        closeBtn.isFocusable = true
                        closeBtn.animate().alpha(1f).setDuration(250L).start()
                    }
                } catch (_: Exception) {}
            }
            mainHandler.postDelayed(showCloseRunnable, 2000L)
            contentBox.addView(topBar)

            // MediaView (Hero Image/Video)
            val mediaCard = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    bottomMargin = (16 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F8FAFC"))
                    cornerRadius = 18 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
            }
            val mediaView = MediaView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                imageScaleType = ImageView.ScaleType.FIT_CENTER
            }
            mediaCard.addView(mediaView)
            contentBox.addView(mediaCard)

            // App info row (Icon + Headline + Advertiser)
            val appInfoRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
            }

            val icon = nativeAd.icon
            if (icon != null) {
                val iconView = ImageView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams((52 * density).toInt(), (52 * density).toInt()).apply {
                        marginEnd = (14 * density).toInt()
                    }
                    setImageDrawable(icon.drawable)
                    background = GradientDrawable().apply {
                        cornerRadius = 12 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                    }
                    clipToOutline = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                appInfoRow.addView(iconView)
                nativeAdView.iconView = iconView
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val headlineView = TextView(activity).apply {
                text = nativeAd.headline
                textSize = 17f
                setTextColor(Color.parseColor("#0F172A"))
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(headlineView)
            nativeAdView.headlineView = headlineView

            val advertiserView = TextView(activity).apply {
                text = nativeAd.advertiser ?: nativeAd.store ?: "Recommended Application"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            textCol.addView(advertiserView)
            nativeAdView.advertiserView = advertiserView
            appInfoRow.addView(textCol)
            contentBox.addView(appInfoRow)

            // Body text
            val bodyText = nativeAd.body
            if (!bodyText.isNullOrBlank()) {
                val bodyView = TextView(activity).apply {
                    text = bodyText
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#334155"))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (16 * density).toInt()
                    }
                }
                contentBox.addView(bodyView)
                nativeAdView.bodyView = bodyView
            }

            // CTA Button
            val ctaText = nativeAd.callToAction ?: "Install Now"
            val ctaView = TextView(activity).apply {
                text = ctaText
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (50 * density).toInt()
                )
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(app.lawnchair.theme.AppThemeColors.PRIMARY, app.lawnchair.theme.AppThemeColors.PRIMARY_GRADIENT_END)
                ).apply {
                    cornerRadius = 16 * density
                }
                elevation = 4 * density
            }
            contentBox.addView(ctaView)
            nativeAdView.callToActionView = ctaView

            nativeAdView.addView(contentBox)
            nativeAdView.registerNativeAd(nativeAd, mediaView)
            root.addView(nativeAdView)

            dialog.setContentView(root)
            dialog.setOnDismissListener {
                mainHandler.removeCallbacks(showCloseRunnable)
                isOrganicAdShowing = false
                try { nativeAdView.destroy() } catch (_: Exception) {}
                if (isOnboardingActive) {
                    mainHandler.postDelayed({ preloadInterstitial(activity) }, 300L)
                }
                onDismissed?.invoke()
            }
            dialog.show()

            val netName = "AdMob/AdX Native"
            logAdImpressionToFirebase(activity, nativeAdUnitId, "native_fullscreen", netName)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error showing full-screen native ad: ${e.message}", e)
            isOrganicAdShowing = false
            onDismissed?.invoke()
            return false
        }
    }

    fun showInterstitialIfReady(context: Context): Boolean {
        if (getEffectiveInterstitialInterval(context) <= 0) {
            return false
        }
        val activity = currentForegroundActivity?.get()
            ?: app.lawnchair.LawnchairApp.currentForegroundActivity
            ?: app.lawnchair.LawnchairLauncher.instance

        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Log.e(TAG, "No active foreground activity available to show interstitial.")
            return false
        }

        val ad = preloadedInterstitial
        if (ad != null) {
            Log.e(TAG, "Showing preloaded interstitial ad on ${activity.javaClass.simpleName}!")
            ad.show(activity)
            preloadedInterstitial = null
            preloadInterstitial(context)
            return true
        } else {
            Log.e(TAG, "Interstitial ad not ready yet (null).")
            preloadInterstitial(context)
            return false
        }
    }

    fun showInterstitial(activity: Activity, onDismissed: (() -> Unit)? = null): Boolean {
        if (getEffectiveInterstitialInterval(activity) <= 0 || !isAdRequestAllowed(activity)) {
            Log.d(TAG, "interstitial interval disabled or security bypass active. Bypassing showInterstitial.")
            onDismissed?.invoke()
            return false
        }
        if (isOrganicAdShowing) {
            Log.d(TAG, "Organic interstitial is already showing on screen. Skipping.")
            onDismissed?.invoke()
            return false
        }

        updateForegroundActivity(activity)
        val ad = preloadedInterstitial
        if (ad != null && !activity.isFinishing && !activity.isDestroyed) {
            Log.e(TAG, "Showing preloaded interstitial ad on ${activity.javaClass.simpleName}")
            isOrganicAdShowing = true
            lastAdDisplayTime = System.currentTimeMillis()
            preloadedInterstitial = null
            ad.adEventCallback = object : InterstitialAdEventCallback {
                private var paidFired = false

                override fun onAdPaid(adValue: AdValue) {
                    paidFired = true
                    val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    logAdImpressionToFirebase(activity, ad.adUnitId, "interstitial", net, adValue)
                }

                override fun onAdImpression() {
                    val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    mainHandler.postDelayed({
                        if (!paidFired) {
                            logAdImpressionToFirebase(activity, ad.adUnitId, "interstitial", net)
                        }
                    }, 300L)
                }

                override fun onAdClicked() {
                    notifyAdClicked("organic_interstitial")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.e(TAG, "Interstitial ad dismissed by user.")
                    isOrganicAdShowing = false
                    preloadedInterstitial = null
                    mainHandler.post {
                        onDismissed?.invoke()
                    }
                }

                override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
                    Log.e(TAG, "Interstitial failed to show: ${fullScreenContentError.message}")
                    isOrganicAdShowing = false
                    preloadedInterstitial = null
                    mainHandler.post {
                        onDismissed?.invoke()
                    }
                }

                override fun onAdShowedFullScreenContent() {
                    isOrganicAdShowing = true
                    Log.e(TAG, "Interstitial ad showed full screen successfully!")
                }
            }
            try {
                ad.show(activity)
                return true
            } catch (e: Exception) {
                Log.e(TAG, "Exception showing Interstitial ad: ${e.message}", e)
                isOrganicAdShowing = false
                preloadedInterstitial = null
                mainHandler.post {
                    onDismissed?.invoke()
                }
                return false
            }
        } else {
            Log.e(TAG, "Interstitial ad not ready yet")
            onDismissed?.invoke()
            return false
        }
    }

    @Volatile
    private var sharedBannerView: AdView? = null
    @Volatile
    private var sharedBannerContainer: WeakReference<ViewGroup>? = null
    @Volatile
    private var isSharedBannerLoading: Boolean = false
    @Volatile
    private var sharedBannerStepIndex: Int = 0
    @Volatile
    private var isSharedBannerImpressionCounted: Boolean = false
    @Volatile
    private var extraScreenBannerUnitIndex: Int = 0

    fun showSharedBanner(activity: Activity, container: ViewGroup, isExtraScreen: Boolean = false) {
        if (activity.isFinishing || activity.isDestroyed || !isAdRequestAllowed(activity)) return

        mainHandler.post {
            try {
                sharedBannerContainer = WeakReference(container)

                val existingBanner = sharedBannerView
                if (existingBanner != null) {
                    val currentParent = existingBanner.parent as? ViewGroup
                    if (currentParent === container) {
                        // Same container: keep un-impressed ad steady until 1st impression counts;
                        // once impression has counted, immediately call the next index-wise banner.
                        if (isSharedBannerImpressionCounted && !isSharedBannerLoading) {
                            Log.d(TAG, "Shared Banner impression counted — immediately advancing to next unit.")
                            try {
                                currentParent.removeView(existingBanner)
                                existingBanner.destroy()
                            } catch (_: Exception) {}
                            sharedBannerView = null
                            isSharedBannerImpressionCounted = false
                            loadSharedBannerWaterfall(activity, container, attempt = 0, startIndex = bannerRoundRobinIndex)
                        }
                        return@post
                    }

                    // Different container (new screen/overlay): never re-parent an AdView;
                    // cleanly destroy old banner and immediately load next unit (no 31s timer).
                    Log.d(TAG, "Transitioning banner container — loading next unit immediately.")
                    try {
                        currentParent?.removeView(existingBanner)
                        existingBanner.destroy()
                    } catch (_: Exception) {}
                    sharedBannerView = null
                    isSharedBannerImpressionCounted = false
                    if (!isSharedBannerLoading) {
                        sharedBannerStepIndex = 0
                        loadSharedBannerWaterfall(activity, container, attempt = 0, startIndex = bannerRoundRobinIndex)
                    }
                    return@post
                }

                if (!isSharedBannerLoading) {
                    sharedBannerStepIndex = 0
                    isSharedBannerImpressionCounted = false
                    loadSharedBannerWaterfall(activity, container, attempt = 0, startIndex = bannerRoundRobinIndex)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in showSharedBanner: ${e.message}", e)
            }
        }
    }

    private fun loadSharedBannerWaterfall(activity: Activity, container: ViewGroup, attempt: Int, startIndex: Int = bannerRoundRobinIndex) {
        if (activity.isFinishing || activity.isDestroyed || !isAdRequestAllowed(activity)) {
            isSharedBannerLoading = false
            return
        }

        val waterfallUnits = organicBannerUnits
        if (attempt >= waterfallUnits.size) {
            Log.e(TAG, "Shared Banner Waterfall: All ${waterfallUnits.size} steps returned No Fill. Stopping.")
            isSharedBannerLoading = false
            bannerRoundRobinIndex = (startIndex + 1) % waterfallUnits.size
            saveRoundRobinIndex(activity, KEY_IDX_BANNER, bannerRoundRobinIndex)
            if (app.lawnchair.config.RemoteConfigManager.isEnableCctOrganicFallback(activity)) {
                Log.e(TAG, "Triggering CCT organic fallback for failed banner cascade...")
                CctHelper.openCctFallback(activity, isOrganic = true)
            }
            return
        }

        isSharedBannerLoading = true
        sharedBannerStepIndex = attempt
        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val adUnit = waterfallUnits[actualIndex]

        try {
            val displayMetrics = activity.resources.displayMetrics
            val adWidthPixels = if (container.width > 0) container.width.toFloat() else displayMetrics.widthPixels.toFloat()
            val density = displayMetrics.density
            val adWidth = (adWidthPixels / density).toInt()

            val adSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, adWidth)
            val adView = AdView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER_HORIZONTAL
                )
            }
            val bannerRequest = buildHighCpmBannerRequest(adUnit, adSize)

            var stepHandled = false
            val timeoutRunnable = Runnable {
                if (!stepHandled && isSharedBannerLoading) {
                    stepHandled = true
                    Log.w(TAG, "Shared Banner timeout (4.5s) on unit $adUnit (Index $actualIndex). Advancing to next step...")
                    try { adView.destroy() } catch (_: Exception) {}
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val targetContainer = sharedBannerContainer?.get() ?: container
                        loadSharedBannerWaterfall(activity, targetContainer, attempt + 1, startIndex)
                    } else {
                        isSharedBannerLoading = false
                    }
                }
            }
            mainHandler.postDelayed(timeoutRunnable, 4500L)

            adView.loadAd(bannerRequest, object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (stepHandled) return
                    stepHandled = true
                    isSharedBannerLoading = false
                    sharedBannerView = adView
                    isSharedBannerImpressionCounted = false
                    bannerRoundRobinIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(activity, KEY_IDX_BANNER, bannerRoundRobinIndex)
                    Log.e(TAG, "Shared Banner Waterfall SUCCESS with unit $adUnit (Index $actualIndex)! NextRoundRobinIndex=$bannerRoundRobinIndex. Rendering in container.")

                    ad.adEventCallback = object : BannerAdEventCallback {
                        private var paidFired = false

                        override fun onAdPaid(adValue: AdValue) {
                            paidFired = true
                            isSharedBannerImpressionCounted = true
                            val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                            logAdImpressionToFirebase(activity, adUnit, "banner", net, adValue)
                        }

                        override fun onAdImpression() {
                            isSharedBannerImpressionCounted = true
                            val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                            mainHandler.postDelayed({
                                if (!paidFired) {
                                    logAdImpressionToFirebase(activity, adUnit, "banner", net)
                                }
                            }, 300L)
                        }

                        override fun onAdClicked() {
                            notifyAdClicked("shared_banner")
                        }
                    }
                    mainHandler.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            val targetContainer = sharedBannerContainer?.get() ?: container
                            (adView.parent as? ViewGroup)?.removeView(adView)
                            targetContainer.removeAllViews()
                            adView.layoutParams = FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                android.view.Gravity.CENTER_HORIZONTAL
                            )
                            adView.visibility = View.VISIBLE
                            targetContainer.addView(adView)
                        }
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (stepHandled) return
                    stepHandled = true
                    Log.e(TAG, "Shared Banner Waterfall FAILED for unit $adUnit: ${loadAdError.message}")
                    try { adView.destroy() } catch (_: Exception) {}
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        mainHandler.post {
                            val targetContainer = sharedBannerContainer?.get() ?: container
                            loadSharedBannerWaterfall(activity, targetContainer, attempt + 1, startIndex)
                        }
                    } else {
                        isSharedBannerLoading = false
                    }
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Shared Banner Waterfall Error: ${e.message}", e)
            if (!activity.isFinishing && !activity.isDestroyed) {
                mainHandler.post {
                    val targetContainer = sharedBannerContainer?.get() ?: container
                    loadSharedBannerWaterfall(activity, targetContainer, attempt + 1, startIndex)
                }
            } else {
                isSharedBannerLoading = false
            }
        }
    }

    fun loadAdaptiveBanner(activity: Activity, container: ViewGroup, stepIndex: Int = 0): AdView? {
        showSharedBanner(activity, container)
        return sharedBannerView
    }

    fun pauseSharedBanner() {}
    fun resumeSharedBanner() {}

    fun destroySharedBanner() {
        mainHandler.post {
            try {
                (sharedBannerView?.parent as? ViewGroup)?.removeView(sharedBannerView)
                sharedBannerView?.destroy()
                sharedBannerView = null
                sharedBannerContainer = null
                isSharedBannerLoading = false
                isSharedBannerImpressionCounted = false
                sharedBannerStepIndex = 0
            } catch (e: Exception) {
                Log.e(TAG, "Error destroying shared banner: ${e.message}")
            }
        }
    }

    fun loadMediumRectangle(activity: Activity, container: ViewGroup): AdView? {
        if (!isAdRequestAllowed(activity)) return null
        try {
            val adView = AdView(activity).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            container.removeAllViews()
            container.addView(adView)

            val adRequest = BannerAdRequest.Builder(RECTANGLE_AD_UNIT_ID, AdSize.MEDIUM_RECTANGLE).build()
            adView.loadAd(adRequest, object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) {
                    Log.d(TAG, "Medium rectangle ad loaded (unit: $RECTANGLE_AD_UNIT_ID)")
                    ad.adEventCallback = object : BannerAdEventCallback {
                        private var paidFired = false

                        override fun onAdPaid(adValue: AdValue) {
                            paidFired = true
                            val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                            logAdImpressionToFirebase(activity, RECTANGLE_AD_UNIT_ID, "banner", net, adValue)
                        }

                        override fun onAdImpression() {
                            val net = ad.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                            mainHandler.postDelayed({
                                if (!paidFired) {
                                    logAdImpressionToFirebase(activity, RECTANGLE_AD_UNIT_ID, "banner", net)
                                }
                            }, 300L)
                        }

                        override fun onAdClicked() {
                            notifyAdClicked("medium_rectangle_banner")
                        }
                    }
                }
                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "Medium rectangle ad failed to load: ${loadAdError.message}")
                }
            })
            return adView
        } catch (e: Exception) {
            Log.e(TAG, "Error loading medium rectangle ad", e)
            return null
        }
    }

    fun preloadExtraScreenNativeAd(
        context: Context,
        attempt: Int = 0,
        startIndex: Int = extraNativeUnitIndex
    ) {
        val appContext = context.applicationContext
        if (attempt == 0 && (preloadedExtraNativeAd != null || isPreloadingExtraNative)) return
        if (!isAdRequestAllowed(context)) return

        val waterfallUnits = organicNativeUnits.ifEmpty { listOfNotNull(nativeAdUnitId.takeIf { it.isNotBlank() }) }
        if (waterfallUnits.isEmpty() || attempt >= waterfallUnits.size) {
            isPreloadingExtraNative = false
            if (waterfallUnits.isNotEmpty()) {
                extraNativeUnitIndex = (startIndex + 1) % waterfallUnits.size
                saveRoundRobinIndex(appContext, KEY_IDX_EXTRA_NATIVE, extraNativeUnitIndex)
            }
            Log.e(TAG, "Extra-Screen Native Waterfall: All ${waterfallUnits.size} steps failed / No Fill.")
            return
        }

        isPreloadingExtraNative = true
        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val adUnitToLoad = waterfallUnits[actualIndex]

        Log.e(TAG, "Extra-Screen Native Waterfall: Requesting unit $adUnitToLoad (Attempt ${attempt + 1}/${waterfallUnits.size}, Index $actualIndex) on-demand")

        val nativeAdRequest = buildHighCpmNativeRequest(adUnitToLoad)
        NativeAdLoader.load(
            nativeAdRequest,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    val net = nativeAd.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                    extraNativeUnitIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(appContext, KEY_IDX_EXTRA_NATIVE, extraNativeUnitIndex)
                    Log.e(TAG, "Extra-Screen Native Waterfall SUCCESS at Index $actualIndex! NextIndex=$extraNativeUnitIndex. Network=$net, UnitId=${nativeAd.adUnitId}")

                    val pendingCont = pendingExtraNativeContainer?.get()
                    val pendingAct = pendingExtraNativeActivity?.get()
                    val pendingCompact = pendingExtraNativeIsCompact
                    pendingExtraNativeContainer = null
                    pendingExtraNativeActivity = null

                    val delivered = pendingCont != null && pendingAct != null && !pendingAct.isFinishing && !pendingAct.isDestroyed
                    synchronized(AdMobManager) {
                        isPreloadingExtraNative = false
                        if (!delivered) {
                            try { preloadedExtraNativeAd?.destroy() } catch (_: Exception) {}
                            preloadedExtraNativeAd = nativeAd
                        }
                    }

                    if (delivered && pendingCont != null && pendingAct != null) {
                        mainHandler.post {
                            if (!pendingAct.isFinishing && !pendingAct.isDestroyed) {
                                val hasExisting = (0 until pendingCont.childCount).any { pendingCont.getChildAt(it) is NativeAdView }
                                if (!hasExisting) {
                                    renderNativeAdView(pendingAct, pendingCont, nativeAd, isCompact = pendingCompact)
                                }
                            }
                        }
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Log.e(TAG, "Extra-Screen Native Waterfall FAILED at Index $actualIndex (${loadAdError.message}, code ${loadAdError.code}). Advancing...")
                    mainHandler.post {
                        preloadExtraScreenNativeAd(appContext, attempt + 1, startIndex)
                    }
                }
            }
        )
    }

    fun waitForOrLoadNative(activity: Activity, callback: (Boolean) -> Unit) {
        if (preloadedNativeAd != null) {
            callback.invoke(true)
            return
        }
        synchronized(pendingNativeListeners) {
            pendingNativeListeners.add(callback)
        }
        if (!isPreloadingNative) {
            preloadNativeAd(activity, forceOnDemand = true)
        }
    }

    fun preloadNativeAd(
        context: Context,
        forceOnDemand: Boolean = false,
        attempt: Int = 0,
        startIndex: Int = nativeUnitIndex
    ) {
        val appContext = context.applicationContext
        val fg = currentForegroundActivity?.get() ?: pendingNativeActivity?.get()
        val isInGuideActivity = fg is app.lawnchair.game.ArrowPuzzleActivity || (context is app.lawnchair.game.ArrowPuzzleActivity) || (pendingNativeActivity?.get() is app.lawnchair.game.ArrowPuzzleActivity)
        val hasPending = synchronized(pendingNativeListeners) { pendingNativeListeners.isNotEmpty() } || pendingNativeContainer != null
        val effectiveForceOnDemand = forceOnDemand || hasPending

        if (!effectiveForceOnDemand && !isOnboardingActive) {
            Log.d(TAG, "Onboarding complete; skipping background native preload (on-demand only).")
            return
        }

        if (!isInGuideActivity) {
            synchronized(pendingNativeListeners) {
                val copy = pendingNativeListeners.toList()
                pendingNativeListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        if (!isAdRequestAllowed(context)) {
            synchronized(pendingNativeListeners) {
                val copy = pendingNativeListeners.toList()
                pendingNativeListeners.clear()
                copy.forEach { it.invoke(false) }
            }
            return
        }

        if (!effectiveForceOnDemand && System.currentTimeMillis() - lastNativeFailTime < AD_FAILURE_COOLDOWN_MS) {
            Log.d(TAG, "Native ad preload throttled by failure cooldown (${AD_FAILURE_COOLDOWN_MS}ms).")
            return
        }

        if (preloadedNativeAd != null) {
            synchronized(pendingNativeListeners) {
                val copy = pendingNativeListeners.toList()
                pendingNativeListeners.clear()
                copy.forEach { it.invoke(true) }
            }
            return
        }

        if (isPreloadingNative) {
            return
        }

        val waterfallUnits = organicNativeUnits.ifEmpty { listOfNotNull(nativeAdUnitId.takeIf { it.isNotBlank() }) }
        if (waterfallUnits.isEmpty() || attempt >= waterfallUnits.size) {
            synchronized(AdMobManager) {
                isPreloadingNative = false
            }
            if (waterfallUnits.isNotEmpty()) {
                nativeUnitIndex = (startIndex + 1) % waterfallUnits.size
                saveRoundRobinIndex(appContext, KEY_IDX_NATIVE, nativeUnitIndex)
            }
            lastNativeFailTime = System.currentTimeMillis()

            synchronized(pendingNativeListeners) {
                val copy = pendingNativeListeners.toList()
                pendingNativeListeners.clear()
                copy.forEach { it.invoke(false) }
            }

            val pendingCont = pendingNativeContainer?.get()
            val pendingAct = pendingNativeActivity?.get()
            pendingNativeContainer = null
            pendingNativeActivity = null

            if (pendingCont != null && pendingAct != null && !pendingAct.isFinishing && !pendingAct.isDestroyed) {
                mainHandler.post {
                    if (!pendingAct.isFinishing && !pendingAct.isDestroyed) {
                        val hasExistingNative = (0 until pendingCont.childCount).any { pendingCont.getChildAt(it) is NativeAdView }
                        if (!hasExistingNative) {
                            loadMediumRectangle(pendingAct, pendingCont)
                        }
                    }
                }
            }
            return
        }

        isPreloadingNative = true
        val actualIndex = (startIndex + attempt) % waterfallUnits.size
        val adUnitToLoad = waterfallUnits[actualIndex]

        Log.e(TAG, "Native Waterfall: Attempt ${attempt + 1}/${waterfallUnits.size} at unit $adUnitToLoad (Index $actualIndex)")

        val nativeAdRequest = buildHighCpmNativeRequest(adUnitToLoad)
        NativeAdLoader.load(
            nativeAdRequest,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    nativeUnitIndex = (actualIndex + 1) % waterfallUnits.size
                    saveRoundRobinIndex(appContext, KEY_IDX_NATIVE, nativeUnitIndex)
                    Log.e(TAG, "Native Waterfall SUCCESS at Index $actualIndex/${waterfallUnits.size}! NextIndex=$nativeUnitIndex.")
                    lastNativeFailTime = 0L

                    var deliveredToPending = false
                    val pendingCont = pendingNativeContainer?.get()
                    val pendingAct = pendingNativeActivity?.get()
                    val pendingCompact = pendingNativeIsCompact
                    pendingNativeContainer = null
                    pendingNativeActivity = null

                    if (pendingCont != null && pendingAct != null && !pendingAct.isFinishing && !pendingAct.isDestroyed) {
                        mainHandler.post {
                            if (!pendingAct.isFinishing && !pendingAct.isDestroyed) {
                                val hasExistingNative = (0 until pendingCont.childCount).any { pendingCont.getChildAt(it) is NativeAdView }
                                if (!hasExistingNative) {
                                    renderNativeAdView(pendingAct, pendingCont, nativeAd, isCompact = pendingCompact)
                                }
                            }
                        }
                        deliveredToPending = true
                    }

                    synchronized(AdMobManager) {
                        isPreloadingNative = false
                        if (!deliveredToPending) {
                            try { preloadedNativeAd?.destroy() } catch (_: Exception) {}
                            preloadedNativeAd = nativeAd
                        }
                    }

                    synchronized(pendingNativeListeners) {
                        val copy = pendingNativeListeners.toList()
                        pendingNativeListeners.clear()
                        copy.forEach { it.invoke(true) }
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    synchronized(AdMobManager) {
                        isPreloadingNative = false
                    }
                    Log.e(TAG, "Native Waterfall FAILED on unit $adUnitToLoad (Attempt ${attempt + 1}/${waterfallUnits.size}): ${loadAdError.message} (code ${loadAdError.code})")

                    mainHandler.post {
                        preloadNativeAd(
                            context = appContext,
                            forceOnDemand = true,
                            attempt = attempt + 1,
                            startIndex = startIndex
                        )
                    }
                }
            }
        )
    }

    @Volatile
    private var lastNativeShownTime: Long = 0L
    @Volatile
    private var extraScreenNativeUnitIndex: Int = 0

    fun displayNativeAd(activity: Activity, container: ViewGroup, isExtraScreen: Boolean = false, isCompact: Boolean = false): View? {
        if (activity.isFinishing || activity.isDestroyed || !isAdRequestAllowed(activity)) return null
        try {
            // Keep an un-impressed NativeAdView visible until onAdImpression() fires once;
            // once its impression is counted, destroy it so the next index unit loads immediately.
            val existingNativeView = (0 until container.childCount)
                .map { container.getChildAt(it) }
                .firstOrNull { it is NativeAdView } as? NativeAdView
            if (existingNativeView != null) {
                val impressionCounted = nativeAdImpressionMap[existingNativeView]?.get() ?: true
                if (!impressionCounted) {
                    if (!isExtraScreen) {
                        pendingNativeContainer = null
                        pendingNativeActivity = null
                    }
                    return existingNativeView
                }
                try { existingNativeView.destroy() } catch (_: Exception) {}
                container.removeAllViews()
            }

            if (isExtraScreen) {
                lastNativeShownTime = System.currentTimeMillis()
                val cachedAd = synchronized(AdMobManager) {
                    val ad = preloadedExtraNativeAd
                    preloadedExtraNativeAd = null
                    ad
                }
                if (cachedAd != null) {
                    pendingExtraNativeContainer = null
                    pendingExtraNativeActivity = null
                    return renderNativeAdView(activity, container, cachedAd, isCompact)
                }
                renderNativeLoadingPlaceholder(activity, container, isCompact)
                pendingExtraNativeContainer = WeakReference(container)
                pendingExtraNativeActivity = WeakReference(activity)
                pendingExtraNativeIsCompact = isCompact
                if (!isPreloadingExtraNative) {
                    preloadExtraScreenNativeAd(activity.applicationContext)
                }
                return null
            }

            pendingNativeContainer = WeakReference(container)
            pendingNativeActivity = WeakReference(activity)
            pendingNativeIsCompact = isCompact

            val cachedAd = synchronized(AdMobManager) {
                val ad = preloadedNativeAd
                preloadedNativeAd = null
                ad
            }
            if (cachedAd != null) {
                pendingNativeContainer = null
                pendingNativeActivity = null
                return renderNativeAdView(activity, container, cachedAd, isCompact)
            }
            renderNativeLoadingPlaceholder(activity, container, isCompact)
            if (!isPreloadingNative) {
                preloadNativeAd(activity.applicationContext, forceOnDemand = true)
            }
            return null
        } catch (e: Exception) {
            Log.e(TAG, "Error displaying native ad", e)
            return null
        }
    }

    private fun renderNativeLoadingPlaceholder(activity: Activity, container: ViewGroup, isCompact: Boolean = false) {
        val density = activity.resources.displayMetrics.density
        val cardHeight = if (isCompact) (48 * density).toInt() else (115 * density).toInt()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                cardHeight
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
        }
        val tv = TextView(activity).apply {
            text = if (isCompact) "✦ Sponsored recommendation loading... ✦" else "✦ Featured Recommendation ✦"
            textSize = if (isCompact) 10.5f else 12f
            setTextColor(Color.parseColor("#64748B"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        card.addView(tv)
        container.removeAllViews()
        container.addView(card)
    }

    private fun attachNativeAdCallbacks(
        activity: Activity,
        nativeAd: NativeAd,
        impressionFlag: java.util.concurrent.atomic.AtomicBoolean
    ) {
        nativeAd.adEventCallback = object : NativeAdEventCallback {
            private var paidFired = false

            override fun onAdPaid(adValue: AdValue) {
                paidFired = true
                impressionFlag.set(true)
                val net = nativeAd.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                logAdImpressionToFirebase(activity, nativeAd.adUnitId, "native", net, adValue)
            }

            override fun onAdImpression() {
                impressionFlag.set(true)
                val net = nativeAd.getResponseInfo().loadedAdSourceResponseInfo?.name ?: "AdMob/AdX"
                mainHandler.postDelayed({
                    if (!paidFired) {
                        logAdImpressionToFirebase(activity, nativeAd.adUnitId, "native", net)
                    }
                }, 300L)
            }

            override fun onAdClicked() {
                notifyAdClicked("native")
            }
        }
    }

    private fun createHighContrastAdBadge(activity: Activity, density: Float, textSizeSp: Float = 9.5f): TextView {
        // "AD" badge in the app's brand crimson so the ad blends with the UI. Solid fill + white
        // uppercase text. This IS a valid AdMob ad-attribution label on its own (shown together with
        // the AdChoices icon) — AdMob requires a clear "Ad" label, not a specific color.
        return TextView(activity).apply {
            text = "AD"
            textSize = textSizeSp
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((5 * density).toInt(), (1.5f * density).toInt(), (5 * density).toInt(), (1.5f * density).toInt())
            background = GradientDrawable().apply {
                setColor(app.lawnchair.theme.AppThemeColors.PRIMARY)
                cornerRadius = 3 * density
            }
        }
    }

    private fun renderNativeAdView(activity: Activity, container: ViewGroup, nativeAd: NativeAd, isCompact: Boolean = false): NativeAdView {
        val density = activity.resources.displayMetrics.density

        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is NativeAdView) {
                try { child.destroy() } catch (_: Exception) {}
            }
        }
        container.removeAllViews()

        val impressionFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val nativeAdView = NativeAdView(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        nativeAdImpressionMap[nativeAdView] = impressionFlag

        if (isCompact) {
            val compactCard = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = 12 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#CBD5E1"))
                }
            }

            val adBadge = createHighContrastAdBadge(activity, density, 8.5f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (6 * density).toInt()
                }
            }
            compactCard.addView(adBadge)

            val icon = nativeAd.icon
            if (icon != null) {
                val iconView = ImageView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams((34 * density).toInt(), (34 * density).toInt()).apply {
                        marginEnd = (8 * density).toInt()
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(icon.drawable)
                    background = GradientDrawable().apply {
                        cornerRadius = 8 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                    }
                    clipToOutline = true
                }
                compactCard.addView(iconView)
                nativeAdView.iconView = iconView
            }

            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val headlineView = TextView(activity).apply {
                text = nativeAd.headline
                textSize = 12.5f
                setTextColor(Color.parseColor("#0F172A"))
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(headlineView)
            nativeAdView.headlineView = headlineView

            val realAdvertiser = nativeAd.advertiser?.takeIf { it.isNotBlank() }
            // Advertiser/store line (no "Sponsored" text — the blue "AD" badge + AdChoices icon are
            // the ad attribution, matching the Google native-template reference).
            val advertiserView = TextView(activity).apply {
                text = realAdvertiser ?: nativeAd.store?.takeIf { it.isNotBlank() } ?: ""
                textSize = 10f
                setTextColor(Color.parseColor("#64748B"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(advertiserView)
            if (realAdvertiser != null) {
                nativeAdView.advertiserView = advertiserView
            }
            compactCard.addView(titleCol)

            val ctaView = TextView(activity).apply {
                text = nativeAd.callToAction ?: "Install"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                gravity = Gravity.CENTER
                setPadding((12 * density).toInt(), (5 * density).toInt(), (12 * density).toInt(), (5 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (32 * density).toInt()
                ).apply {
                    marginStart = (8 * density).toInt()
                    marginEnd = (6 * density).toInt()
                }
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(app.lawnchair.theme.AppThemeColors.PRIMARY, app.lawnchair.theme.AppThemeColors.PRIMARY_GRADIENT_END)
                ).apply {
                    cornerRadius = 8 * density
                }
            }
            compactCard.addView(ctaView)
            nativeAdView.callToActionView = ctaView

            val adChoicesView = com.google.android.libraries.ads.mobile.sdk.common.AdChoicesView(activity)
            compactCard.addView(adChoicesView)
            nativeAdView.adChoicesView = adChoicesView

            nativeAdView.addView(compactCard)
            nativeAdView.registerNativeAd(nativeAd, null)
            attachNativeAdCallbacks(activity, nativeAd, impressionFlag)
            container.addView(nativeAdView)
            return nativeAdView
        }

        // Standard card — Google native-template style (matches the reference):
        // header [ icon | (AD badge + headline) / body / star rating | AdChoices ], then big media,
        // then a full-width blue INSTALL button. No "Sponsored" text: the blue "AD" badge + the
        // AdChoices icon are the ad attribution, which is AdMob-policy compliant on their own.
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1.25f * density).toInt(), Color.parseColor("#CBD5E1"))
            }
            elevation = 3 * density
        }

        // 1. Header row: icon + title column + AdChoices (top-right)
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }

        val icon = nativeAd.icon
        if (icon != null) {
            val iconView = ImageView(activity).apply {
                layoutParams = LinearLayout.LayoutParams((46 * density).toInt(), (46 * density).toInt()).apply {
                    marginEnd = (10 * density).toInt()
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(icon.drawable)
                background = GradientDrawable().apply {
                    cornerRadius = 10 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
                clipToOutline = true
            }
            headerRow.addView(iconView)
            nativeAdView.iconView = iconView
        }

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Line 1: [AD] badge + headline on one line
        val headlineRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val adBadge = createHighContrastAdBadge(activity, density, 9f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
        }
        headlineRow.addView(adBadge)
        val headlineView = TextView(activity).apply {
            text = nativeAd.headline
            textSize = 14.5f
            setTextColor(Color.parseColor("#202124"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headlineRow.addView(headlineView)
        nativeAdView.headlineView = headlineView
        titleCol.addView(headlineRow)

        // Line 2: body
        val bodyText = nativeAd.body?.takeIf { it.isNotBlank() }
        if (bodyText != null) {
            val bodyView = TextView(activity).apply {
                text = bodyText
                textSize = 12f
                setTextColor(Color.parseColor("#5F6368"))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(2 * density, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            titleCol.addView(bodyView)
            nativeAdView.bodyView = bodyView
        }

        // Line 3: star rating (+ store / price when the ad provides them)
        val starRating = nativeAd.starRating?.takeIf { it > 0.0 }
        val storeName = nativeAd.store?.takeIf { it.isNotBlank() }
        val priceText = nativeAd.price?.takeIf { it.isNotBlank() }
        if (starRating != null || storeName != null || priceText != null) {
            val metaRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (3 * density).toInt()
                }
            }
            if (starRating != null) {
                val filled = Math.round(starRating).toInt().coerceIn(0, 5)
                val starView = TextView(activity).apply {
                    text = "★".repeat(filled) + "☆".repeat(5 - filled)
                    textSize = 12f
                    setTextColor(Color.parseColor("#FBBC04"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = (8 * density).toInt()
                    }
                }
                metaRow.addView(starView)
                nativeAdView.starRatingView = starView
            }
            if (storeName != null) {
                val storeView = TextView(activity).apply {
                    text = storeName
                    textSize = 11f
                    setTextColor(Color.parseColor("#5F6368"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = (8 * density).toInt()
                    }
                }
                metaRow.addView(storeView)
                nativeAdView.storeView = storeView
            }
            if (priceText != null) {
                val priceView = TextView(activity).apply {
                    text = priceText
                    textSize = 10f
                    setTextColor(Color.parseColor("#15803D"))
                    setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                    setPadding((6 * density).toInt(), (1.5f * density).toInt(), (6 * density).toInt(), (1.5f * density).toInt())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#DCFCE7"))
                        cornerRadius = 5 * density
                    }
                }
                metaRow.addView(priceView)
                nativeAdView.priceView = priceView
            }
            titleCol.addView(metaRow)
        }

        headerRow.addView(titleCol)

        // AdChoices pinned to the top-right of the header
        val adChoicesView = com.google.android.libraries.ads.mobile.sdk.common.AdChoicesView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (6 * density).toInt()
            }
        }
        headerRow.addView(adChoicesView)
        nativeAdView.adChoicesView = adChoicesView
        card.addView(headerRow)

        // 2. Media showcase with a FIXED height box. BOTH horizontal and vertical creatives/videos
        // load into the SAME fixed space and fill it via CENTER_CROP, so the card height is always
        // consistent and there is never any blank/letterbox space. If the ad has no media we skip the
        // frame entirely rather than show an empty box.
        var mediaView: MediaView? = null
        val mediaContent = nativeAd.mediaContent
        if (mediaContent != null) {
            val mediaHpx = (NATIVE_MEDIA_HEIGHT_DP * density).toInt()
            val mediaFrame = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    mediaHpx
                ).apply {
                    bottomMargin = (12 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F1F5F9"))
                    cornerRadius = 10 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
                clipToOutline = true
            }
            mediaView = MediaView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                // Fill the fixed box for every orientation (no blank bars); slight crop on extreme
                // vertical/ultra-wide creatives is intentional to keep the height constant.
                imageScaleType = ImageView.ScaleType.CENTER_CROP
            }
            mediaFrame.addView(mediaView)
            card.addView(mediaFrame)
        }

        // 3. Full-width CTA button in the app's brand crimson gradient (keeps the ad-provided
        // call-to-action text; never fabricated).
        val ctaView = TextView(activity).apply {
            text = nativeAd.callToAction ?: "Install"
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            isAllCaps = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (46 * density).toInt()
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(app.lawnchair.theme.AppThemeColors.PRIMARY, app.lawnchair.theme.AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 10 * density
            }
            elevation = 2 * density
        }
        card.addView(ctaView)
        nativeAdView.callToActionView = ctaView

        nativeAdView.addView(card)
        nativeAdView.registerNativeAd(nativeAd, mediaView)
        attachNativeAdCallbacks(activity, nativeAd, impressionFlag)
        container.addView(nativeAdView)

        return nativeAdView
    }
}
