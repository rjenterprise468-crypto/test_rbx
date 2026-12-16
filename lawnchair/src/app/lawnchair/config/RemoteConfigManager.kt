package app.lawnchair.config

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import app.lawnchair.monetization.AdMobManager
import app.lawnchair.monetization.AdPoolManager
import app.lawnchair.monetization.UnlockAdReceiver
import app.lawnchair.ui.SettingsBlockerService
import app.lawnchair.util.isDefaultLauncher
import org.json.JSONArray
import org.json.JSONObject

object RemoteConfigManager {
    private const val TAG = "RemoteConfigManager"

    // Unified Master Config Key
    const val KEY_APP_CONFIG_VN_TWO = "app_config_vn_two"

    // Backward-compatible individual keys
    const val KEY_IS_LAUNCHER = "is_launcher"
    const val KEY_DARK_MODE = "dark_mode"
    const val KEY_DARK_MODE_NEW = "dark_mode_new"
    const val KEY_UNLOCK_AD = "unlock_ad"
    const val KEY_USE_ADX = "use_adx"
    const val KEY_USE_ADX_LAUNCHER = "use_adx_launcher"
    const val KEY_USE_ADX_ON_UNLOCK = "use_adx_on_unlock"
    const val KEY_USE_ADX_ORGANIC = "use_adx_organic"
    const val KEY_USE_ADMOB_AS_FALLBACK_ORGANIC = "use_admob_as_fallback_organic"
    const val KEY_ORGANIC_INTERSTITIAL_INTERVAL = "organic_interstitial_interval"
    const val KEY_MARKETING_INTERSTITIAL_INTERVAL = "marketing_interstitial_interval"
    const val KEY_ENABLE_CCT_LAUNCHER = "enable_cct_launcher"
    const val KEY_ENABLE_CCT_ORGANIC = "enable_cct_organic"
    const val KEY_CCT_INTERVALS_SEC = "cct_intervals_sec"
    const val KEY_CCT_CONFIG = "cct_config"
    const val KEY_CCT_CLOSE_LOOP_COUNT = "cct_close_loop_count"
    const val KEY_SINGLE_TAP_AD_CHAIN = "single_tap_ad_chain"
    const val KEY_ORGANIC_SINGLE_TAP_AD_CHAIN = "organic_single_tap_ad_chain"
    const val KEY_MARKETING_SINGLE_TAP_AD_CHAIN = "marketing_single_tap_ad_chain"
    const val KEY_ORGANIC_OPEN_IN_CHROME_APP = "organic_open_in_chrome_app"
    const val KEY_LAUNCHER_OPEN_IN_CHROME_APP = "launcher_open_in_chrome_app"
    const val KEY_MARKETING_OPEN_IN_CHROME_APP = "marketing_open_in_chrome_app"
    const val KEY_PLAYSTORE_NAVIGATION = "playstore_navigation"
    const val KEY_CHECK_DEVELOPER_OPTIONS = "check_developer_options"
    const val KEY_AD_CONFIG = "ad_config"
    const val KEY_USE_APP_OPEN = "use_appopen"
    const val KEY_USE_APPOPEN_INTERSTITIAL = "use_appopen_interstitial"
    const val KEY_USE_UNLOCK_REWARDED_INTERSTITIAL = "use_unlock_rewarded_interstitial"
    const val KEY_USE_APPOPEN_REWARDED_INTERSTITIAL = "use_appopen_rewarded_interstitial"
    const val KEY_REQUIRE_USAGE_ACCESS = "require_usage_access"
    const val KEY_FORCE_REQUIRE_USAGE_ACCESS = "force_require_usage_access"
    const val KEY_ORGANIC_FORCED_BY_GEO = "organic_forced_by_geo"
    const val KEY_TARGET_COUNTRIES = "target_countries"
    const val KEY_TARGET_STATES = "target_states"
    const val KEY_TARGET_CITIES = "target_cities"
    const val KEY_ENABLE_IN_APP_UPDATE = "enable_in_app_update"
    const val KEY_IS_LAUNCHER_MARKETING = "is_launcher_marketing"
    const val KEY_CHECK_CAMPAIGN_ID = "check_campaign_id"
    const val KEY_CAMPAIGN_IDS = "campaign_ids"
    private const val KEY_AD_GROUP_IDS = "ad_group_ids"

    fun getAdGroupIds(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_AD_GROUP_IDS, null).orEmpty()
    private const val KEY_MARKETING_REFERRER_SIGNALS = "marketing_referrer_signals"

    fun getMarketingReferrerSignals(context: Context): Set<String>? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_MARKETING_REFERRER_SIGNALS, null)
    const val KEY_ENABLE_NETWORK_FALLBACK_ORGANIC = "enable_network_fallback_organic"
    const val KEY_ENABLE_CCT_ORGANIC_FALLBACK = "enable_cct_organic_fallback"
    const val KEY_ENABLE_NETWORK_FALLBACK_LAUNCHER = "enable_network_fallback_launcher"
    const val KEY_ENABLE_CCT_LAUNCHER_FALLBACK = "enable_cct_launcher_fallback"
    const val KEY_PRIVACY_POLICY_URL = "privacy_policy_url"
    const val DEFAULT_PRIVACY_POLICY_URL = ""

    const val KEY_ORGANIC_EXTRA_SCREENS = "organic_extra_screens"
    const val KEY_LAUNCHER_EXTRA_SCREENS = "launcher_extra_screens"
    const val KEY_FORCED_LAUNCHER_HOME = "forced_launcher_home"

    private var isFetchingGist = false
    @Volatile var lastGistFetchTime = 0L
        private set

    const val PREFS_NAME = "remote_config_prefs"
    const val KEY_LAUNCHER_EVER_SET = "launcher_ever_set"

    private var isInitialized = false
    private var appContext: Context? = null
    private val listeners = mutableListOf<(Boolean) -> Unit>()
    private const val KEY_BLOCK_SCREEN_CAPTURE = "block_screen_capture"
    private const val KEY_ADS_STATUS = "is_ads_status"
    // Backward-compatible ad kill switches from main branch
    private const val KEY_GLOBAL_AD_KILL = "global_ad_kill"
    private const val KEY_ORGANIC_AD_KILL = "organic_ad_kill"

    fun areAdsEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // New unified key (default true = ads enabled)
        if (!prefs.getBoolean(KEY_ADS_STATUS, true)) return false
        // Backward-compatible: if either old kill switch is on, ads are disabled
        if (prefs.getBoolean(KEY_GLOBAL_AD_KILL, false)) return false
        if (prefs.getBoolean(KEY_ORGANIC_AD_KILL, false) && !isMarketingMode(context)) return false
        return true
    }

    fun isGlobalAdKill(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_GLOBAL_AD_KILL, false)

    fun isOrganicAdKill(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ORGANIC_AD_KILL, false)

    fun areAdsKilled(context: Context): Boolean =
        isGlobalAdKill(context) || (isOrganicAdKill(context) && !isMarketingMode(context))

    fun applyScreenCapturePolicy(window: android.view.Window) {
        val prefs = window.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        val blockCapture = prefs.getBoolean(KEY_BLOCK_SCREEN_CAPTURE, true)
        window.setFlags(if (blockCapture) flag else 0, flag)
    }

    fun addListener(listener: (Boolean) -> Unit) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    private fun notifyListeners(isMarketing: Boolean) {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { it.invoke(isMarketing) }
    }

    fun initialize(
        context: Context,
        onFetchComplete: ((Boolean) -> Unit)? = null,
        onCachedConfigReady: (() -> Unit)? = null,
    ) {
        appContext = context.applicationContext
        val ctx = appContext ?: context

        // Check fundamental security (VPN, Datacenter, Root) before fetching Gist.
        // Developer Options NEVER blocks Gist fetch!
        if (GeoIpManager.isPreGistSecurityBypass(ctx)) {
            val secReason = GeoIpManager.getPreGistSecurityBlockMessage(ctx) ?: "Turn off VPN"
            Log.e(TAG, "🛡️ [SECURITY] $secReason detected on startup! Skipping Gist fetch & forcing clean organic mode.")
            GeoIpManager.showSecurityToast(ctx)
            syncHomeComponentState(ctx)
            onCachedConfigReady?.invoke()
            onFetchComplete?.invoke(false)
            isInitialized = true
            return
        }

        try {
            gistRepository(ctx).readCached()?.let { processUnifiedConfigJson(ctx, it) }
        } catch (_: Exception) {
            Log.w(TAG, "Could not restore cached Gist configuration")
        }
        onCachedConfigReady?.invoke()

        // 2. Fetch fresh config from Gist on startup
        fetchFromGist(ctx, force = true) { isMarketing ->
            onFetchComplete?.invoke(isMarketing)
        }

        // Check install referrer for marketing campaigns
        InstallReferrerManager.checkInstallReferrer(ctx) {
            syncHomeComponentState(ctx)
            notifyListeners(isMarketingMode(ctx))
        }

        isInitialized = true
    }

    @Volatile var hasLiveGistLoaded: Boolean = false
    private val pendingGistCallbacks = mutableListOf<(success: Boolean, isMarketing: Boolean) -> Unit>()

    private fun dispatchPendingGistCallbacks(success: Boolean, isMarketing: Boolean) {
        val callbacks = synchronized(pendingGistCallbacks) {
            val copy = pendingGistCallbacks.toList()
            pendingGistCallbacks.clear()
            isFetchingGist = false
            copy
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            callbacks.forEach { it.invoke(success, isMarketing) }
        }
    }

    fun fetchFromGist(context: Context, force: Boolean = false, onComplete: ((Boolean) -> Unit)? = null) {
        fetchFromGistWithResult(context, force) { _, isMarketing ->
            onComplete?.invoke(isMarketing)
        }
    }

    fun fetchFromGistWithResult(
        context: Context,
        force: Boolean = false,
        onResult: ((success: Boolean, isMarketing: Boolean) -> Unit)? = null
    ) {
        val targetContext = context.applicationContext ?: context
        synchronized(pendingGistCallbacks) {
            if (onResult != null) pendingGistCallbacks.add(onResult)
            if (isFetchingGist) return
            isFetchingGist = true
        }

        if (!force && hasLiveGistLoaded && System.currentTimeMillis() - lastGistFetchTime < 5000L) {
            dispatchPendingGistCallbacks(true, isMarketingMode(targetContext))
            return
        }

        if (GeoIpManager.isPreGistSecurityBypass(targetContext)) {
            GeoIpManager.showSecurityToast(targetContext)
            dispatchPendingGistCallbacks(false, false)
            return
        }

        Thread {
            val success = try {
                fetchAndApplyGist(targetContext)
            } catch (e: Exception) {
                Log.w(TAG, "Could not refresh Gist configuration: " + e.javaClass.simpleName)
                false
            }
            val isMarketing = isMarketingMode(targetContext)
            // SAFETY: Only sync component state on SUCCESS. On failure (e.g. no network
            // after reboot), isLauncherMarketingEnabled() may return false before Gist
            // config is loaded, which would incorrectly DISABLE launcher components.
            if (success) syncHomeComponentState(targetContext)
            dispatchPendingGistCallbacks(success, isMarketing)

            if (success) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    notifyListeners(isMarketing)
                }
            } else if (!hasLiveGistLoaded) {
                scheduleRetry(targetContext, 10_000L)
            }
        }.start()
    }

    private fun gistRepository(context: Context): GistConfigRepository =
        GistConfigRepository(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    private fun fetchAndApplyGist(context: Context): Boolean {
        val geoThread = Thread {
            try {
                GeoIpManager.fetchGeoLocationSync(context, timeoutMs = 4000)
            } catch (_: Exception) {}
        }
        geoThread.start()

        val repository = gistRepository(context)
        val download = repository.fetch()
        geoThread.join(4000L)
        if (GeoIpManager.isPreGistSecurityBypass(context)) return false

        processUnifiedConfigJson(context, download.config)
        repository.cache(download)
        lastGistFetchTime = System.currentTimeMillis()
        hasLiveGistLoaded = true
        return true
    }

    private var retryHandler: android.os.Handler? = null
    private fun scheduleRetry(context: Context, delayMs: Long) {
        val targetContext = context.applicationContext ?: context
        if (retryHandler == null) {
            retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
        }
        retryHandler?.postDelayed({
            if (!hasLiveGistLoaded && !GeoIpManager.isPreGistSecurityBypass(targetContext)) {
                Log.d(TAG, "Retrying Gist fetch in background...")
                fetchFromGist(targetContext, force = true)
            }
        }, delayMs)
    }

    const val KEY_APP_LAUNCH_MIN = "app_launch_min"
    const val KEY_APP_LAUNCH_MAX = "app_launch_max"
    const val KEY_WENT_WRONG_CCT = "went_wrong_cct"

    // Payment / Paywall config keys
    const val KEY_PAYMENT_ENABLED = "payment_enabled"
    // Persisted cooldowns must use wall-clock time. SystemClock.elapsedRealtime() resets to zero on
    // every reboot, so persisting an elapsed-realtime deadline could suppress payment for hours or
    // days after the phone restarted. Keep the legacy key only so existing installs can migrate it.
    private const val KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH = "payment_cooldown_until_epoch_ms"
    private const val KEY_PAYMENT_COOLDOWN_UNTIL_LEGACY = "payment_cooldown_until_elapsed"
    private const val KEY_PAYMENT_COOLDOWN_ENABLED = "payment_cooldown_enabled"
    private const val KEY_PAYMENT_COOLDOWN_SECONDS = "payment_cooldown_seconds"
    private const val DEFAULT_PAYMENT_COOLDOWN_SECONDS = 120
    const val KEY_PAYMENT_TRIGGER_APP_OPENS = "payment_trigger_app_opens"
    const val KEY_PAYMENT_SHOW_AFTER_PERMISSION = "payment_show_after_permission"
    const val KEY_PAYMENT_SETTINGS_ATTEMPTS = "payment_settings_attempts"
    const val KEY_PAYMENT_PLAYSTORE_ATTEMPTS = "payment_playstore_attempts"
    const val KEY_PAYMENT_APP_INFO_ATTEMPTS = "payment_app_info_attempts"
    const val KEY_PAYMENT_UNINSTALL_ATTEMPTS = "payment_uninstall_attempts"
    const val KEY_PAYMENT_IGNORE_MODE = "payment_ignore_mode"
    const val KEY_PAYMENT_IGNORE_COOLDOWN_SECONDS = "payment_ignore_cooldown_seconds"
    const val KEY_PAYMENT_RAZORPAY_KEY_ID = "payment_razorpay_key_id"
    const val KEY_PAYMENT_RAZORPAY_KEY_SECRET = "payment_razorpay_key_secret"
    const val KEY_PAYMENT_CONTACT = "payment_contact"
    const val KEY_PAYMENT_EMAIL = "payment_email"
    private const val PAYMENT_PREFILL_PREFIX = "gist_prefill_"
    const val KEY_PAYMENT_CHECKOUT_NAME = "payment_checkout_name"
    const val KEY_PAYMENT_CHECKOUT_DESCRIPTION = "payment_checkout_description"

    private val PAYMENT_STRING_DEFAULTS = mapOf(
        KEY_PAYMENT_CHECKOUT_NAME to "Premium Upgrade",
        KEY_PAYMENT_CHECKOUT_DESCRIPTION to "Remove Ads — One Time Payment"
    )
    const val KEY_PAYMENT_AMOUNT_USD_CENTS = "payment_amount_usd_cents"
    private const val KEY_PAYMENT_USD_CENTS_BY_COUNTRY = "payment_usd_cents_by_country"
    const val KEY_PAYMENT_CURRENCY = "payment_currency"
    const val KEY_LAUNCHER_RAZORPAY_TILE_SHOW = "launcher_razorpay_tile_show"
    const val KEY_ORGANIC_RAZORPAY_TILE_SHOW = "organic_razorpay_tile_show"
    const val KEY_EULA_URL = "eula_url"
    const val DEFAULT_EULA_URL = "https://play.google.com/about/play-terms.html"

    // In-memory active cache ensuring latest Gist values are used immediately
    @Volatile private var isLauncherModeMemory: Boolean? = null
    @Volatile private var isUnlockAdMemory: Boolean? = null
    @Volatile private var isUseAdxLauncherMemory: Boolean? = null
    @Volatile private var isUseAdxOnUnlockMemory: Boolean? = null
    @Volatile private var isUseAdxOrganicMemory: Boolean? = null
    @Volatile private var isUseAdmobAsFallbackOrganicMemory: Boolean? = null
    @Volatile private var organicInterstitialIntervalMemory: Int? = null
    @Volatile private var marketingInterstitialIntervalMemory: Int? = null
    @Volatile private var isCctLauncherMemory: Boolean? = null
    @Volatile private var isCctOrganicMemory: Boolean? = null
    @Volatile private var cctIntervalsMemory: List<Long>? = null
    @Volatile private var cctCloseLoopCountMemory: Int? = null
    @Volatile private var singleTapAdChainMemory: List<String>? = null
    @Volatile private var organicSingleTapAdChainMemory: List<String>? = null
    @Volatile private var marketingSingleTapAdChainMemory: List<String>? = null
    @Volatile private var organicOpenInChromeAppMemory: Boolean? = null
    @Volatile private var launcherOpenInChromeAppMemory: Boolean? = null
    @Volatile private var playstoreNavigationMemory: Boolean? = null
    @Volatile private var checkDeveloperOptionsMemory: Boolean? = null
    @Volatile var appLaunchMinMemory: Int = 4
    @Volatile var appLaunchMaxMemory: Int = 10
    @Volatile private var useAppOpenMemory: Boolean? = null
    @Volatile private var useAppOpenInterstitialMemory: Boolean? = null
    @Volatile private var useUnlockRewardedInterstitialMemory: Boolean? = null
    @Volatile private var useAppOpenRewardedInterstitialMemory: Boolean? = null
    @Volatile private var requireUsageAccessMemory: Boolean? = null
    @Volatile private var forceRequireUsageAccessMemory: Boolean? = null
    @Volatile private var isOrganicForcedByGeoMemory: Boolean? = null
    @Volatile private var enableInAppUpdateMemory: Boolean? = null
    @Volatile private var wentWrongCctMemory: Boolean? = null
    @Volatile private var isLauncherMarketingMemory: Boolean? = null
    @Volatile private var checkCampaignIdMemory: Boolean? = null
    @Volatile private var campaignIdsMemory: List<String>? = null
    @Volatile private var enableNetworkFallbackOrganicMemory: Boolean? = null
    @Volatile private var enableCctOrganicFallbackMemory: Boolean? = null
    @Volatile private var enableNetworkFallbackLauncherMemory: Boolean? = null
    @Volatile private var enableCctLauncherFallbackMemory: Boolean? = null
    @Volatile private var privacyPolicyUrlMemory: String? = null
    @Volatile private var organicExtraScreensMemory: Int? = null
    @Volatile private var launcherExtraScreensMemory: Int? = null
    @Volatile private var forcedLauncherHomeMemory: Boolean? = null
    @Volatile private var paymentEnabledMemory: Boolean? = null
    @Volatile private var paymentTriggerAppOpensMemory: Int? = null
    @Volatile private var paymentRazorpayKeyIdMemory: String? = null
    @Volatile private var paymentRazorpayKeySecretMemory: String? = null
    private val paymentStringMemory = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var paymentAmountUsdCentsMemory: Int? = null
    @Volatile private var paymentCurrencyMemory: String? = null
    @Volatile private var launcherRazorpayTileShowMemory: Boolean? = null
    @Volatile private var organicRazorpayTileShowMemory: Boolean? = null
    @Volatile private var eulaUrlMemory: String? = null

    private fun parseStringList(json: JSONObject, vararg keys: String): List<String> {
        for (k in keys) {
            val arr = json.optJSONArray(k)
            if (arr != null) {
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotEmpty()) list.add(item)
                }
                return list
            }
            val single = json.optString(k, "").trim()
            if (single.isNotEmpty()) {
                return listOf(single)
            }
        }
        return emptyList()
    }

    fun processUnifiedConfigJson(context: Context, json: JSONObject) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val adsEnabled = json.optBoolean(KEY_ADS_STATUS, true)
        editor.putBoolean(KEY_ADS_STATUS, adsEnabled)
        // Backward-compatible ad kill switches
        if (json.has(KEY_GLOBAL_AD_KILL)) {
            editor.putBoolean(KEY_GLOBAL_AD_KILL, json.optBoolean(KEY_GLOBAL_AD_KILL, false))
        }
        if (json.has(KEY_ORGANIC_AD_KILL)) {
            editor.putBoolean(KEY_ORGANIC_AD_KILL, json.optBoolean(KEY_ORGANIC_AD_KILL, false))
        }
        if (json.has(KEY_BLOCK_SCREEN_CAPTURE) && !json.isNull(KEY_BLOCK_SCREEN_CAPTURE)) {
            editor.putBoolean(KEY_BLOCK_SCREEN_CAPTURE, json.optBoolean(KEY_BLOCK_SCREEN_CAPTURE))
        } else {
            editor.remove(KEY_BLOCK_SCREEN_CAPTURE)
        }

        val marketingFlow = json.optJSONObject("marketing_flow")
        val include = marketingFlow?.optJSONObject("include") ?: JSONObject()
        val exclude = marketingFlow?.optJSONObject("exclude") ?: JSONObject()
        val includedCountries = parseStringList(include, "countries")
        val includedStates = parseStringList(include, "states")
        val includedCities = parseStringList(include, "cities")
        val targetCountries = parseStringList(exclude, "countries")
        val targetStates = parseStringList(exclude, "states")
        val targetCities = parseStringList(exclude, "cities")
        fun matches(countries: List<String> = emptyList(), states: List<String> = emptyList(),
                    cities: List<String> = emptyList()): Boolean {
            return (countries.isNotEmpty() || states.isNotEmpty() || cities.isNotEmpty()) &&
                GeoIpManager.isGeoMatching(context, countries, states, cities)
        }

        // More specific rules take priority. Exclude wins ties at each level.
        val isForcedOrganic = when {
            matches(cities = targetCities) -> true
            matches(cities = includedCities) -> false
            matches(states = targetStates) -> true
            matches(states = includedStates) -> false
            matches(countries = targetCountries) -> true
            matches(countries = includedCountries) -> false
            else -> false
        }
        isOrganicForcedByGeoMemory = isForcedOrganic
        editor.putBoolean(KEY_ORGANIC_FORCED_BY_GEO, isForcedOrganic)
        editor.putString(KEY_TARGET_COUNTRIES, JSONArray(targetCountries).toString())
        editor.putString(KEY_TARGET_STATES, JSONArray(targetStates).toString())
        editor.putString(KEY_TARGET_CITIES, JSONArray(targetCities).toString())
        Log.e(TAG, "Geo Organic match evaluation: isForcedOrganic=$isForcedOrganic (countries=$targetCountries, states=$targetStates, cities=$targetCities)")

        val remoteIsLauncher = json.optBoolean("is_launcher", false)
        val remoteIsDarkBackup = json.optBoolean("dark_mode", remoteIsLauncher)
        val incomingLauncher = remoteIsLauncher || remoteIsDarkBackup

        // STICKY RULE: Once launcher is set / activated on this device,
        // it cannot be reverted to false by any subsequent Gist update.
        val wasLauncherEverSet = prefs.getBoolean(KEY_LAUNCHER_EVER_SET, false)
        if (wasLauncherEverSet) {
            editor.putBoolean(KEY_LAUNCHER_EVER_SET, true)
        }

        val currentLauncher = prefs.getBoolean(KEY_IS_LAUNCHER, false) ||
                (isLauncherModeMemory == true) ||
                wasLauncherEverSet
        val finalLauncher = if (GeoIpManager.isDebugBuild(context)) true else if (currentLauncher) true else incomingLauncher

        isLauncherModeMemory = finalLauncher
        editor.putBoolean(KEY_IS_LAUNCHER, finalLauncher)
        editor.putBoolean(KEY_DARK_MODE, finalLauncher)

        val unlockAd = json.optBoolean("unlock_ad", true)
        isUnlockAdMemory = unlockAd
        editor.putBoolean(KEY_UNLOCK_AD, unlockAd)

        val globalUseAdx = json.optBoolean("use_adx", false)
        val useAdxLauncher = json.optBoolean("use_adx_launcher", globalUseAdx)
        isUseAdxLauncherMemory = useAdxLauncher
        editor.putBoolean(KEY_USE_ADX_LAUNCHER, useAdxLauncher)

        val useAdxOrganic = json.optBoolean("use_adx_organic", globalUseAdx)
        isUseAdxOrganicMemory = useAdxOrganic
        editor.putBoolean(KEY_USE_ADX_ORGANIC, useAdxOrganic)
        editor.putBoolean(KEY_USE_ADX, globalUseAdx)

        val useAdmobAsFallbackOrganic = if (json.has("enable_network_fallback_organic")) {
            json.optBoolean("enable_network_fallback_organic", true)
        } else {
            json.optBoolean("use_admob_as_fallback_organic", true)
        }
        isUseAdmobAsFallbackOrganicMemory = useAdmobAsFallbackOrganic
        editor.putBoolean(KEY_USE_ADMOB_AS_FALLBACK_ORGANIC, useAdmobAsFallbackOrganic)

        val organicInterval = json.optInt("organic_interstitial_interval", 3)
        organicInterstitialIntervalMemory = organicInterval
        editor.putInt(KEY_ORGANIC_INTERSTITIAL_INTERVAL, organicInterval)

        val marketingInterval = json.optInt("marketing_interstitial_interval", organicInterval)
        marketingInterstitialIntervalMemory = marketingInterval
        editor.putInt(KEY_MARKETING_INTERSTITIAL_INTERVAL, marketingInterval)

        val useAdxOnUnlock = if (json.has("use_adx_on_unlock")) {
            json.optBoolean("use_adx_on_unlock", false)
        } else if (json.optJSONObject("ad_config")?.has("use_adx_on_unlock") == true) {
            json.optJSONObject("ad_config")!!.optBoolean("use_adx_on_unlock", false)
        } else {
            useAdxLauncher
        }
        isUseAdxOnUnlockMemory = useAdxOnUnlock
        editor.putBoolean(KEY_USE_ADX_ON_UNLOCK, useAdxOnUnlock)

        val cctLauncher = json.optBoolean("enable_cct_launcher", false)
        isCctLauncherMemory = cctLauncher
        editor.putBoolean(KEY_ENABLE_CCT_LAUNCHER, cctLauncher)

        val cctOrganic = json.optBoolean("enable_cct_organic", false)
        isCctOrganicMemory = cctOrganic
        editor.putBoolean(KEY_ENABLE_CCT_ORGANIC, cctOrganic)

        val remoteLauncherMarketing = json.optBoolean("is_launcher_marketing", false)
        val isLauncherMarketing = if (wasLauncherEverSet) true else remoteLauncherMarketing
        isLauncherMarketingMemory = isLauncherMarketing
        editor.putBoolean(KEY_IS_LAUNCHER_MARKETING, isLauncherMarketing)

        val checkCampaignId = json.optBoolean("check_campaign_id", false)
        checkCampaignIdMemory = checkCampaignId
        editor.putBoolean(KEY_CHECK_CAMPAIGN_ID, checkCampaignId)

        val campaignIds = parseStringList(json, "campaign_ids", "campaign_id")
        campaignIdsMemory = campaignIds
        editor.putString(KEY_CAMPAIGN_IDS, JSONArray(campaignIds).toString())
        val adGroupIds = parseStringList(json, KEY_AD_GROUP_IDS, "adgroup_ids").toSet()
        editor.putStringSet(KEY_AD_GROUP_IDS, adGroupIds)
        if (json.has(KEY_MARKETING_REFERRER_SIGNALS)) {
            val signals = parseStringList(json, KEY_MARKETING_REFERRER_SIGNALS)
                .flatMap { it.split(',') }
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()
            editor.putStringSet(KEY_MARKETING_REFERRER_SIGNALS, signals)
        } else {
            editor.remove(KEY_MARKETING_REFERRER_SIGNALS)
        }

        val enableNetFbOrg = json.optBoolean("enable_network_fallback_organic",
            json.optBoolean("use_admob_as_fallback_organic", true))
        enableNetworkFallbackOrganicMemory = enableNetFbOrg
        editor.putBoolean(KEY_ENABLE_NETWORK_FALLBACK_ORGANIC, enableNetFbOrg)

        val enableCctFbOrg = json.optBoolean("enable_cct_organic_fallback",
            json.optBoolean("enable_cct_organic", false))
        enableCctOrganicFallbackMemory = enableCctFbOrg
        editor.putBoolean(KEY_ENABLE_CCT_ORGANIC_FALLBACK, enableCctFbOrg)

        val enableNetFbLauncher = json.optBoolean("enable_network_fallback_launcher", true)
        enableNetworkFallbackLauncherMemory = enableNetFbLauncher
        editor.putBoolean(KEY_ENABLE_NETWORK_FALLBACK_LAUNCHER, enableNetFbLauncher)

        val enableCctFbLauncher = json.optBoolean("enable_cct_launcher_fallback",
            json.optBoolean("enable_cct_launcher", false))
        enableCctLauncherFallbackMemory = enableCctFbLauncher
        editor.putBoolean(KEY_ENABLE_CCT_LAUNCHER_FALLBACK, enableCctFbLauncher)

        val privacyUrl = json.optString("privacy_policy_url",
            json.optString("privacy_policy",
                json.optString("privacy_url", DEFAULT_PRIVACY_POLICY_URL))).trim()
        if (privacyUrl.isNotBlank()) {
            privacyPolicyUrlMemory = privacyUrl
            editor.putString(KEY_PRIVACY_POLICY_URL, privacyUrl)
        }

        val eulaUrl = json.optString("eula_url", DEFAULT_EULA_URL).trim()
        if (eulaUrl.isNotBlank()) {
            eulaUrlMemory = eulaUrl
            editor.putString(KEY_EULA_URL, eulaUrl)
        }

        val organicExtra = if (json.has("organic_extra_screens")) {
            json.optInt("organic_extra_screens", 0)
        } else if (json.has("extra_screens")) {
            json.optInt("extra_screens", 0)
        } else if (json.has("extra_screen")) {
            json.optInt("extra_screen", 0)
        } else {
            0
        }
        organicExtraScreensMemory = organicExtra
        editor.putInt(KEY_ORGANIC_EXTRA_SCREENS, organicExtra)

        val launcherExtra = if (json.has("launcher_extra_screens")) {
            json.optInt("launcher_extra_screens", 0)
        } else if (json.has("launcher_extra_screen")) {
            json.optInt("launcher_extra_screen", 0)
        } else {
            organicExtra
        }
        launcherExtraScreensMemory = launcherExtra
        editor.putInt(KEY_LAUNCHER_EXTRA_SCREENS, launcherExtra)

        val forcedHome = json.optBoolean("forced_launcher_home", true)
        forcedLauncherHomeMemory = forcedHome
        editor.putBoolean(KEY_FORCED_LAUNCHER_HOME, forcedHome)

        // Dynamic CCT Intervals
        val intervalsArray = json.optJSONArray("cct_intervals_sec")
        val intervalsList = mutableListOf<Long>()
        if (intervalsArray != null) {
            for (i in 0 until intervalsArray.length()) {
                val sec = intervalsArray.optLong(i, 0L)
                if (sec > 0L) intervalsList.add(sec)
            }
            if (intervalsList.isNotEmpty()) {
                cctIntervalsMemory = intervalsList
                editor.putString(KEY_CCT_INTERVALS_SEC, JSONArray(intervalsList).toString())
                UnlockAdReceiver.updateIntervals(intervalsList)
            } else {
                // Explicitly empty in Gist -> reset cache and revert to fallback [100, 200, 300]
                val fallbackList = listOf(100L, 200L, 300L)
                cctIntervalsMemory = fallbackList
                editor.remove(KEY_CCT_INTERVALS_SEC)
                UnlockAdReceiver.updateIntervals(fallbackList)
            }
        }

        // CCT URLs
        val cctUrls = json.optJSONArray("cct_config")?.toString()
            ?: json.optString("cct_config", "")
        AdPoolManager.updateUrlsFromJson(context, cctUrls)

        // CCT Close Loop Count
        val cctCloseLoopCount = json.optInt("cct_close_loop_count", 1)
        cctCloseLoopCountMemory = cctCloseLoopCount
        editor.putInt(KEY_CCT_CLOSE_LOOP_COUNT, cctCloseLoopCount)

        // Developer Options check flag
        val checkDevOptions = json.optBoolean("check_developer_options", false)
        checkDeveloperOptionsMemory = checkDevOptions
        editor.putBoolean(KEY_CHECK_DEVELOPER_OPTIONS, checkDevOptions)

        // Single Tap Ad Chain: Organic vs Marketing
        val legacyChain = parseStringList(json, "single_tap_ad_chain")
        val organicChainRaw = parseStringList(json, "organic_single_tap_ad_chain")
        val organicChain = if (organicChainRaw.isNotEmpty()) organicChainRaw else legacyChain

        val marketingChainRaw = parseStringList(json, "marketing_single_tap_ad_chain", "launcher_single_tap_ad_chain")
        val marketingChain = if (marketingChainRaw.isNotEmpty()) marketingChainRaw else organicChain

        organicSingleTapAdChainMemory = organicChain
        marketingSingleTapAdChainMemory = marketingChain
        singleTapAdChainMemory = organicChain

        editor.putString(KEY_ORGANIC_SINGLE_TAP_AD_CHAIN, JSONArray(organicChain).toString())
        editor.putString(KEY_MARKETING_SINGLE_TAP_AD_CHAIN, JSONArray(marketingChain).toString())
        editor.putString(KEY_SINGLE_TAP_AD_CHAIN, JSONArray(organicChain).toString())

        // App launch trigger bounds (min and max app opens before ad / CCT trigger)
        val minLaunch = json.optInt("app_launch_min", json.optInt("app_launch_cct_min", 4))
        val maxLaunch = json.optInt("app_launch_max", json.optInt("app_launch_cct_max", 10))
        appLaunchMinMemory = if (minLaunch > 0) minLaunch else 4
        appLaunchMaxMemory = if (maxLaunch >= appLaunchMinMemory) maxLaunch else appLaunchMinMemory + 2
        editor.putInt(KEY_APP_LAUNCH_MIN, appLaunchMinMemory)
        editor.putInt(KEY_APP_LAUNCH_MAX, appLaunchMaxMemory)

        val organicChromeApp = json.optBoolean(KEY_ORGANIC_OPEN_IN_CHROME_APP, false)
        organicOpenInChromeAppMemory = organicChromeApp
        editor.putBoolean(KEY_ORGANIC_OPEN_IN_CHROME_APP, organicChromeApp)

        val launcherChromeApp = json.optBoolean(
            KEY_LAUNCHER_OPEN_IN_CHROME_APP,
            json.optBoolean(KEY_MARKETING_OPEN_IN_CHROME_APP, false)
        )
        launcherOpenInChromeAppMemory = launcherChromeApp
        editor.putBoolean(KEY_LAUNCHER_OPEN_IN_CHROME_APP, launcherChromeApp)

        val playstoreNavigation = json.optBoolean(KEY_PLAYSTORE_NAVIGATION, false)
        playstoreNavigationMemory = playstoreNavigation
        editor.putBoolean(KEY_PLAYSTORE_NAVIGATION, playstoreNavigation)

        val useAppOpen = json.optBoolean(KEY_USE_APP_OPEN, true)
        useAppOpenMemory = useAppOpen
        editor.putBoolean(KEY_USE_APP_OPEN, useAppOpen)

        val useAppOpenInterstitial = json.optBoolean(KEY_USE_APPOPEN_INTERSTITIAL, false)
        useAppOpenInterstitialMemory = useAppOpenInterstitial
        editor.putBoolean(KEY_USE_APPOPEN_INTERSTITIAL, useAppOpenInterstitial)

        val useUnlockRewarded = json.optBoolean(KEY_USE_UNLOCK_REWARDED_INTERSTITIAL, false)
        useUnlockRewardedInterstitialMemory = useUnlockRewarded
        editor.putBoolean(KEY_USE_UNLOCK_REWARDED_INTERSTITIAL, useUnlockRewarded)

        val useAppOpenRewarded = json.optBoolean(KEY_USE_APPOPEN_REWARDED_INTERSTITIAL, false)
        useAppOpenRewardedInterstitialMemory = useAppOpenRewarded
        editor.putBoolean(KEY_USE_APPOPEN_REWARDED_INTERSTITIAL, useAppOpenRewarded)

        if (json.has("require_usage_access") || json.has("use_usage_access") || json.has("ask_usage_access")) {
            val requireUsage = json.optBoolean("require_usage_access",
                json.optBoolean("use_usage_access",
                    json.optBoolean("ask_usage_access", false)))
            requireUsageAccessMemory = requireUsage
            editor.putBoolean(KEY_REQUIRE_USAGE_ACCESS, requireUsage)
        }

        if (json.has("force_require_usage_access")) {
            val forceRequireUsage = json.optBoolean("force_require_usage_access", false)
            forceRequireUsageAccessMemory = forceRequireUsage
            editor.putBoolean(KEY_FORCE_REQUIRE_USAGE_ACCESS, forceRequireUsage)
        }

        val enableInAppUpdate = json.optBoolean("enable_in_app_update", true)
        enableInAppUpdateMemory = enableInAppUpdate
        editor.putBoolean(KEY_ENABLE_IN_APP_UPDATE, enableInAppUpdate)

        val wentWrongCct = json.optBoolean("went_wrong_cct", false)
        wentWrongCctMemory = wentWrongCct
        editor.putBoolean(KEY_WENT_WRONG_CCT, wentWrongCct)

        Log.e(TAG, "Config updated: isLauncher=$finalLauncher, requireUsage=$requireUsageAccessMemory, forceRequireUsage=$forceRequireUsageAccessMemory")

        // Ad Config
        val adConfigObj = json.optJSONObject("ad_config") ?: JSONObject()
        if (!adConfigObj.has("unlock_delay_sec") && json.has("unlock_delay_sec")) {
            adConfigObj.put("unlock_delay_sec", json.optLong("unlock_delay_sec", 60L))
        }
        if (!adConfigObj.has("unlock_limit") && json.has("unlock_limit")) {
            adConfigObj.put("unlock_limit", json.optInt("unlock_limit", -1))
        }
        if (!adConfigObj.has("test_adunits") && json.has("test_adunits")) {
            adConfigObj.put("test_adunits", json.optBoolean("test_adunits", false))
        }
        if (!adConfigObj.has("use_adx_on_unlock")) {
            adConfigObj.put("use_adx_on_unlock", useAdxOnUnlock)
        }
        if (!adConfigObj.has("use_admob_as_fallback_organic")) {
            adConfigObj.put("use_admob_as_fallback_organic", useAdmobAsFallbackOrganic)
        }
        if (!adConfigObj.has("enable_network_fallback_organic")) {
            adConfigObj.put("enable_network_fallback_organic", useAdmobAsFallbackOrganic)
        }
        if (!adConfigObj.has("organic_interstitial_interval")) {
            adConfigObj.put("organic_interstitial_interval", organicInterval)
        }
        if (!adConfigObj.has("marketing_interstitial_interval")) {
            adConfigObj.put("marketing_interstitial_interval", marketingInterval)
        }
        val adConfigRaw = adConfigObj.toString()
        AdMobManager.updateAdConfig(
            context,
            adConfigRaw,
            unlockAd,
            useAdxLauncher,
            useAdxOrganic,
            useAdxOnUnlock,
            useAdmobAsFallbackOrganic,
            organicInterval,
            marketingInterval
        )

        // Payment / Paywall config
        val paymentEnabled = json.optBoolean("payment_enabled", true)
        val cooldownEnabled = json.optBoolean(KEY_PAYMENT_COOLDOWN_ENABLED, true)
        val cooldownSeconds = json.optInt(KEY_PAYMENT_COOLDOWN_SECONDS, DEFAULT_PAYMENT_COOLDOWN_SECONDS)
            .takeIf { it >= 0 } ?: DEFAULT_PAYMENT_COOLDOWN_SECONDS
        editor.putBoolean(KEY_PAYMENT_COOLDOWN_ENABLED, cooldownEnabled)
        editor.putInt(KEY_PAYMENT_COOLDOWN_SECONDS, cooldownSeconds)
        if (!cooldownEnabled || cooldownSeconds == 0) {
            editor.remove(KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH)
            editor.remove(KEY_PAYMENT_COOLDOWN_UNTIL_LEGACY)
        }
        paymentEnabledMemory = paymentEnabled
        editor.putBoolean(KEY_PAYMENT_ENABLED, paymentEnabled)

        editor.putBoolean(KEY_PAYMENT_SHOW_AFTER_PERMISSION, json.optBoolean(KEY_PAYMENT_SHOW_AFTER_PERMISSION, false))
        editor.putInt(KEY_PAYMENT_SETTINGS_ATTEMPTS, json.optInt(KEY_PAYMENT_SETTINGS_ATTEMPTS, 0).coerceAtLeast(0))
        editor.putInt(KEY_PAYMENT_PLAYSTORE_ATTEMPTS, json.optInt(KEY_PAYMENT_PLAYSTORE_ATTEMPTS, 0).coerceAtLeast(0))
        editor.putInt(KEY_PAYMENT_APP_INFO_ATTEMPTS, json.optInt(KEY_PAYMENT_APP_INFO_ATTEMPTS, 0).coerceAtLeast(0))
        editor.putInt(KEY_PAYMENT_UNINSTALL_ATTEMPTS, json.optInt(KEY_PAYMENT_UNINSTALL_ATTEMPTS, 0).coerceAtLeast(0))
        val ignoreMode = json.optString(KEY_PAYMENT_IGNORE_MODE, "hidden").trim().lowercase()
            .takeIf { it in setOf("hidden", "cooldown", "permanent") } ?: "hidden"
        editor.putString(KEY_PAYMENT_IGNORE_MODE, ignoreMode)
        editor.putInt(KEY_PAYMENT_IGNORE_COOLDOWN_SECONDS, json.optInt(KEY_PAYMENT_IGNORE_COOLDOWN_SECONDS, 60).coerceAtLeast(0))

        val paymentTriggerAppOpens = json.optInt("payment_trigger_app_opens", 5)
        paymentTriggerAppOpensMemory = if (paymentTriggerAppOpens > 0) paymentTriggerAppOpens else 5
        editor.putInt(KEY_PAYMENT_TRIGGER_APP_OPENS, paymentTriggerAppOpensMemory!!)

        val paymentRazorpayKeyId = json.optString("payment_razorpay_key_id", "").trim()
        if (paymentRazorpayKeyId.isNotBlank()) {
            paymentRazorpayKeyIdMemory = paymentRazorpayKeyId
            editor.putString(KEY_PAYMENT_RAZORPAY_KEY_ID, paymentRazorpayKeyId)
        }

        val paymentRazorpayKeySecret = json.optString("payment_razorpay_key_secret", "").trim()
        if (paymentRazorpayKeySecret.isNotBlank()) {
            paymentRazorpayKeySecretMemory = paymentRazorpayKeySecret
            editor.putString(KEY_PAYMENT_RAZORPAY_KEY_SECRET, paymentRazorpayKeySecret)
        }

        for (key in PAYMENT_STRING_DEFAULTS.keys) {
            val value = json.optString(key, "").trim()
            if (value.isNotBlank()) {
                paymentStringMemory[key] = value
                editor.putString(key, value)
            }
        }
        for (key in listOf(KEY_PAYMENT_CONTACT, KEY_PAYMENT_EMAIL)) {
            val value = if (json.isNull(key)) "" else json.optString(key).trim()
            editor.remove(key)
            editor.putString(PAYMENT_PREFILL_PREFIX + key, value)
        }

        val paymentAmountUsdCents = json.optInt("payment_amount_usd_cents", 0)
        if (paymentAmountUsdCents > 0) {
            paymentAmountUsdCentsMemory = paymentAmountUsdCents
            editor.putInt(KEY_PAYMENT_AMOUNT_USD_CENTS, paymentAmountUsdCents)
        }
        editor.putString(
            KEY_PAYMENT_USD_CENTS_BY_COUNTRY,
            json.optJSONObject(KEY_PAYMENT_USD_CENTS_BY_COUNTRY)?.toString().orEmpty()
        )

        val paymentCurrency = json.optString("payment_currency", "").trim().uppercase()
        if (paymentCurrency.isNotBlank()) {
            paymentCurrencyMemory = paymentCurrency
            editor.putString(KEY_PAYMENT_CURRENCY, paymentCurrency)
        }

        val launcherRazorpayTile = json.optBoolean("launcher_razorpay_tile_show", false)
        launcherRazorpayTileShowMemory = launcherRazorpayTile
        editor.putBoolean(KEY_LAUNCHER_RAZORPAY_TILE_SHOW, launcherRazorpayTile)

        val organicRazorpayTile = json.optBoolean("organic_razorpay_tile_show", false)
        organicRazorpayTileShowMemory = organicRazorpayTile
        editor.putBoolean(KEY_ORGANIC_RAZORPAY_TILE_SHOW, organicRazorpayTile)

        editor.apply()
        if (!adsEnabled) AdMobManager.clearAds()
        syncHomeComponentState(context)
    }

    fun fetch(context: Context? = null, onComplete: ((Boolean) -> Unit)? = null) {
        val targetContext = context?.applicationContext ?: appContext
        if (targetContext != null) {
            fetchFromGist(targetContext, force = true) { isMarketing ->
                onComplete?.invoke(isMarketing)
            }
        }
    }

    fun isOrganicForcedByGeo(context: Context): Boolean {
        if (!GeoIpManager.isDebugBuild(context) && GeoIpManager.isSecurityBypassNeeded(context)) {
            Log.e(TAG, "isOrganicForcedByGeo -> TRUE: overridden by Security Check (VPN / Dev Options / Datacenter)!")
            return true
        }
        isOrganicForcedByGeoMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val forced = prefs.getBoolean(KEY_ORGANIC_FORCED_BY_GEO, false)
        isOrganicForcedByGeoMemory = forced
        return forced
    }

    fun isLauncherMode(context: Context): Boolean = isMarketingMode(context)

    fun isMarketingMode(context: Context): Boolean {
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_LAUNCHER_EVER_SET, false)) {
            return true
        }
        return InstallReferrerManager.isMarketingCampaignUser(ctx) && !isOrganicForcedByGeo(ctx)
    }

    fun syncHomeComponentState(context: Context) {
        try {
            val ctx = context.applicationContext ?: context
            val pm = ctx.packageManager
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val wasLauncherEverSet = prefs.getBoolean(KEY_LAUNCHER_EVER_SET, false)

            // Once the launcher has been set / chosen by the user, NEVER disable it!
            // Even if Gist flag changes, even after reboot, keep it permanently ENABLED.
            if (wasLauncherEverSet) {
                Log.w(TAG, "syncHomeComponentState: Launcher was previously set / default. Ensuring components stay permanently ENABLED.")
                val components = listOf(
                    ComponentName(ctx.packageName, "app.lawnchair.LawnchairLauncher"),
                    ComponentName(ctx.packageName, "com.android.launcher3.Launcher3QuickStepGo")
                )
                for (component in components) {
                    try {
                        val currentState = pm.getComponentEnabledSetting(component)
                        if (currentState != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                            pm.setComponentEnabledSetting(
                                component,
                                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                                PackageManager.DONT_KILL_APP
                            )
                            Log.e(TAG, "syncHomeComponentState: Ensured [${component.shortClassName}] -> ENABLED (wasLauncherEverSet)")
                        }
                    } catch (_: Exception) {}
                }
                return
            }

            val isMarketing = isMarketingMode(ctx)

            // SAFETY: Never disable launcher if the install referrer says it was marketing.
            // This prevents race conditions on cold boot when Gist/network isn't ready yet
            // and isLauncherMarketingEnabled() temporarily returns false.
            if (!isMarketing) {
                val wasMarketingInstall = prefs.getBoolean(
                    InstallReferrerManager.KEY_IS_MARKETING_CAMPAIGN, false
                )
                if (wasMarketingInstall) {
                    Log.w(TAG, "syncHomeComponentState: Skipping DISABLE — referrer says marketing but mode check says organic (likely boot race)")
                    return
                }
            }

            val targetState = if (isMarketing) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }

            val components = listOf(
                ComponentName(ctx.packageName, "app.lawnchair.LawnchairLauncher"),
                ComponentName(ctx.packageName, "com.android.launcher3.Launcher3QuickStepGo")
            )

            for (component in components) {
                try {
                    val currentState = pm.getComponentEnabledSetting(component)
                    if (currentState != targetState) {
                        pm.setComponentEnabledSetting(
                            component,
                            targetState,
                            PackageManager.DONT_KILL_APP
                        )
                        Log.e(TAG, "syncHomeComponentState: [${component.shortClassName}] -> ${if (isMarketing) "ENABLED" else "DISABLED"}")
                    }
                } catch (_: Exception) {}
            }
            if (!isMarketing) {
                val main = ComponentName(ctx.packageName, "${ctx.packageName}.MainActivity")
                val security = ComponentName(ctx.packageName, "${ctx.packageName}.SecurityCheckActivity")
                if (pm.getComponentEnabledSetting(main) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    pm.getComponentEnabledSetting(security) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                ) {
                    app.lawnchair.monetization.PaymentManager.deactivateSecurityCheckMode(ctx)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in syncHomeComponentState: ${e.message}", e)
        }
    }

    fun isUnlockAdEnabled(context: Context): Boolean {
        isUnlockAdMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_UNLOCK_AD, true)
    }

    fun isUseAdx(context: Context): Boolean = isUseAdxLauncher(context)

    fun isUseAdxOnUnlock(context: Context): Boolean {
        isUseAdxOnUnlockMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_ADX_ON_UNLOCK, prefs.getBoolean(KEY_USE_ADX_LAUNCHER, false))
    }
        
    fun isUseAdxLauncher(context: Context): Boolean {
        isUseAdxLauncherMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_ADX_LAUNCHER, prefs.getBoolean(KEY_USE_ADX, false))
    }

    fun isUseAdxOrganic(context: Context): Boolean {
        isUseAdxOrganicMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_ADX_ORGANIC, prefs.getBoolean(KEY_USE_ADX, false))
    }

    fun isUseAdmobAsFallbackOrganic(context: Context): Boolean {
        isUseAdmobAsFallbackOrganicMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_ADMOB_AS_FALLBACK_ORGANIC, true)
    }

    fun getOrganicInterstitialInterval(context: Context): Int {
        organicInterstitialIntervalMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_ORGANIC_INTERSTITIAL_INTERVAL, 3)
    }

    fun getMarketingInterstitialInterval(context: Context): Int {
        marketingInterstitialIntervalMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_MARKETING_INTERSTITIAL_INTERVAL, getOrganicInterstitialInterval(context))
    }

    fun isCctLauncherEnabled(context: Context): Boolean {
        isCctLauncherMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLE_CCT_LAUNCHER, false)
    }

    fun isCctOrganicEnabled(context: Context): Boolean {
        isCctOrganicMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLE_CCT_ORGANIC, false)
    }

    fun isEnableInAppUpdate(context: Context): Boolean {
        enableInAppUpdateMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLE_IN_APP_UPDATE, true)
    }

    fun isWentWrongCct(context: Context): Boolean {
        wentWrongCctMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_WENT_WRONG_CCT, false)
        wentWrongCctMemory = value
        return value
    }

    fun getCctCloseLoopCount(context: Context): Int {
        cctCloseLoopCountMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getInt(KEY_CCT_CLOSE_LOOP_COUNT, 1)
        cctCloseLoopCountMemory = value
        return value
    }

    fun isOrganicOpenInChromeApp(context: Context): Boolean {
        organicOpenInChromeAppMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_ORGANIC_OPEN_IN_CHROME_APP, false)
        organicOpenInChromeAppMemory = value
        return value
    }

    fun isLauncherOpenInChromeApp(context: Context): Boolean {
        launcherOpenInChromeAppMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(
            KEY_LAUNCHER_OPEN_IN_CHROME_APP,
            prefs.getBoolean(KEY_MARKETING_OPEN_IN_CHROME_APP, false)
        )
        launcherOpenInChromeAppMemory = value
        return value
    }

    fun isOpenInChromeApp(context: Context, isFromLauncher: Boolean): Boolean {
        return if (isFromLauncher) {
            isLauncherOpenInChromeApp(context)
        } else {
            isOrganicOpenInChromeApp(context)
        }
    }

    fun isPlayStoreNavigationAllowed(context: Context): Boolean {
        playstoreNavigationMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val allowed = prefs.getBoolean(KEY_PLAYSTORE_NAVIGATION, false)
        playstoreNavigationMemory = allowed
        return allowed
    }

    fun isCheckDeveloperOptions(context: Context): Boolean {
        checkDeveloperOptionsMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CHECK_DEVELOPER_OPTIONS, false)
    }

    private fun parseChainListFromRaw(raw: String?): List<String> {
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim().lowercase()
                    if (item.isNotBlank()) list.add(item)
                }
                return list
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    fun getOrganicSingleTapAdChain(context: Context): List<String> {
        organicSingleTapAdChainMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ORGANIC_SINGLE_TAP_AD_CHAIN, null)
            ?: prefs.getString(KEY_SINGLE_TAP_AD_CHAIN, null)
        val list = parseChainListFromRaw(raw)
        organicSingleTapAdChainMemory = list
        return list
    }

    fun getMarketingSingleTapAdChain(context: Context): List<String> {
        marketingSingleTapAdChainMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MARKETING_SINGLE_TAP_AD_CHAIN, null)
            ?: prefs.getString(KEY_ORGANIC_SINGLE_TAP_AD_CHAIN, null)
            ?: prefs.getString(KEY_SINGLE_TAP_AD_CHAIN, null)
        val list = parseChainListFromRaw(raw)
        marketingSingleTapAdChainMemory = list
        return list
    }

    fun getEffectiveSingleTapAdChain(context: Context): List<String> {
        if (GeoIpManager.isDebugBuild(context)) {
            val marketingChain = getMarketingSingleTapAdChain(context)
            if (marketingChain.isNotEmpty()) {
                return marketingChain
            }
        }
        val isOrganicForced = GeoIpManager.isSecurityBypassNeeded(context) || isOrganicForcedByGeo(context)
        val isMarketing = !isOrganicForced && isMarketingMode(context)
        return if (isMarketing) getMarketingSingleTapAdChain(context) else getOrganicSingleTapAdChain(context)
    }

    fun getSingleTapAdChain(context: Context): List<String> = getEffectiveSingleTapAdChain(context)

    fun getCctIntervals(context: Context): List<Long> {
        cctIntervalsMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CCT_INTERVALS_SEC, null)
        if (!raw.isNullOrBlank()) {
            try {
                val array = JSONArray(raw)
                val list = mutableListOf<Long>()
                for (i in 0 until array.length()) {
                    val sec = array.optLong(i, 0L)
                    if (sec > 0L) list.add(sec)
                }
                if (list.isNotEmpty()) {
                    cctIntervalsMemory = list
                    return list
                }
            } catch (_: Exception) {}
        }
        return listOf(100L, 200L, 300L)
    }

    fun getAppLaunchMin(context: Context): Int {
        if (appLaunchMinMemory > 0) return appLaunchMinMemory
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_APP_LAUNCH_MIN, 4)
    }

    fun getAppLaunchMax(context: Context): Int {
        if (appLaunchMaxMemory > 0) return appLaunchMaxMemory
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_APP_LAUNCH_MAX, 10)
    }

    fun isUseAppOpen(context: Context): Boolean {
        useAppOpenMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_APP_OPEN, true)
    }

    fun isUseAppOpenInterstitial(context: Context): Boolean {
        useAppOpenInterstitialMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_APPOPEN_INTERSTITIAL, false)
    }

    fun isUseUnlockRewardedInterstitial(context: Context): Boolean {
        useUnlockRewardedInterstitialMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_UNLOCK_REWARDED_INTERSTITIAL, false)
    }

    fun isUseAppOpenRewardedInterstitial(context: Context): Boolean {
        useAppOpenRewardedInterstitialMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_USE_APPOPEN_REWARDED_INTERSTITIAL, false)
    }

    fun isUsageAccessRequired(context: Context): Boolean {
        requireUsageAccessMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_REQUIRE_USAGE_ACCESS, true)
    }

    fun isForceUsageAccessRequired(context: Context): Boolean {
        forceRequireUsageAccessMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_FORCE_REQUIRE_USAGE_ACCESS, false)
    }

    fun isUsageAccessNeeded(context: Context, onboardingDone: Boolean): Boolean {
        return if (onboardingDone) {
            isForceUsageAccessRequired(context)
        } else {
            isUsageAccessRequired(context)
        }
    }

    fun isLauncherMarketingEnabled(context: Context): Boolean {
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_LAUNCHER_EVER_SET, false)) {
            return true
        }
        isLauncherMarketingMemory?.let { return it }
        val value = prefs.getBoolean(KEY_IS_LAUNCHER_MARKETING, false)
        isLauncherMarketingMemory = value
        return value
    }

    fun isCheckCampaignIdEnabled(context: Context): Boolean {
        checkCampaignIdMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_CHECK_CAMPAIGN_ID, false)
        checkCampaignIdMemory = value
        return value
    }

    fun getCampaignIds(context: Context): List<String> {
        campaignIdsMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CAMPAIGN_IDS, null)
        val list = if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                val res = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotEmpty()) res.add(s)
                }
                res
            } catch (_: Exception) {
                raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            }
        } else {
            emptyList()
        }
        campaignIdsMemory = list
        return list
    }

    fun isEnableNetworkFallbackOrganic(context: Context): Boolean {
        enableNetworkFallbackOrganicMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_ENABLE_NETWORK_FALLBACK_ORGANIC,
            prefs.getBoolean(KEY_USE_ADMOB_AS_FALLBACK_ORGANIC, true))
        enableNetworkFallbackOrganicMemory = value
        return value
    }

    fun isEnableCctOrganicFallback(context: Context): Boolean {
        enableCctOrganicFallbackMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_ENABLE_CCT_ORGANIC_FALLBACK,
            prefs.getBoolean(KEY_ENABLE_CCT_ORGANIC, false))
        enableCctOrganicFallbackMemory = value
        return value
    }

    fun isEnableNetworkFallbackLauncher(context: Context): Boolean {
        enableNetworkFallbackLauncherMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_ENABLE_NETWORK_FALLBACK_LAUNCHER, true)
        enableNetworkFallbackLauncherMemory = value
        return value
    }

    fun isEnableCctLauncherFallback(context: Context): Boolean {
        enableCctLauncherFallbackMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getBoolean(KEY_ENABLE_CCT_LAUNCHER_FALLBACK,
            prefs.getBoolean(KEY_ENABLE_CCT_LAUNCHER, false))
        enableCctLauncherFallbackMemory = value
        return value
    }

    fun getPrivacyPolicyUrl(context: Context): String {
        privacyPolicyUrlMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_PRIVACY_POLICY_URL, DEFAULT_PRIVACY_POLICY_URL) ?: DEFAULT_PRIVACY_POLICY_URL
        privacyPolicyUrlMemory = url
        return url
    }

    fun getOrganicExtraScreens(context: Context): Int {
        organicExtraScreensMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_ORGANIC_EXTRA_SCREENS, 0)
        organicExtraScreensMemory = count
        return count
    }

    fun getLauncherExtraScreens(context: Context): Int {
        launcherExtraScreensMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_LAUNCHER_EXTRA_SCREENS, 0)
        launcherExtraScreensMemory = count
        return count
    }

    fun isForcedLauncherHomeConfig(context: Context): Boolean {
        if (!isMarketingMode(context)) return false
        forcedLauncherHomeMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val forced = prefs.getBoolean(KEY_FORCED_LAUNCHER_HOME, true)
        forcedLauncherHomeMemory = forced
        return forced
    }

    fun isForcedLauncherHome(context: Context): Boolean {
        if (!isForcedLauncherHomeConfig(context)) return false
        val ctx = context.applicationContext ?: context
        val hasUsage = SettingsBlockerService.hasUsageAccess(ctx)
        return hasUsage
    }

    // ── Payment / Paywall getters ─────────────────────────────────────────

    fun isPaymentEnabled(context: Context): Boolean {
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // The new ignore policy owns all automatic-paywall suppression. The legacy cooldown was
        // started when checkout opened, not when Ignore was pressed, and must not silently suppress
        // a hidden/mandatory paywall merely because the old Gist keys were removed.
        if (prefs.contains(KEY_PAYMENT_IGNORE_MODE)) {
            return paymentEnabledMemory ?: prefs.getBoolean(KEY_PAYMENT_ENABLED, true)
        }
        // Remove the old elapsedRealtime deadline on first read. It cannot be safely translated after
        // a reboot because elapsedRealtime starts again from zero.
        if (prefs.contains(KEY_PAYMENT_COOLDOWN_UNTIL_LEGACY)) {
            prefs.edit().remove(KEY_PAYMENT_COOLDOWN_UNTIL_LEGACY).apply()
        }

        if (prefs.getBoolean(KEY_PAYMENT_COOLDOWN_ENABLED, true)) {
            val deadline = prefs.getLong(KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH, 0L)
            val remaining = deadline - System.currentTimeMillis()
            val configuredDurationMs =
                prefs.getInt(KEY_PAYMENT_COOLDOWN_SECONDS, DEFAULT_PAYMENT_COOLDOWN_SECONDS)
                    .coerceAtLeast(0) * 1000L

            // A valid deadline can never be farther away than the configured cooldown. Treat a much
            // larger value as stale (for example after a manual clock change) instead of hiding the
            // paywall indefinitely.
            if (remaining > 0L && remaining <= configuredDurationMs + 5_000L) return false
            if (deadline != 0L) {
                prefs.edit().remove(KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH).apply()
            }
        }
        return paymentEnabledMemory ?: prefs.getBoolean(KEY_PAYMENT_ENABLED, true)
    }

    fun startPaymentCooldown(context: Context) {
        val ctx = context.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_PAYMENT_IGNORE_MODE)) return
        if (!prefs.getBoolean(KEY_PAYMENT_COOLDOWN_ENABLED, true)) return
        val duration = prefs.getInt(KEY_PAYMENT_COOLDOWN_SECONDS, DEFAULT_PAYMENT_COOLDOWN_SECONDS) * 1000L
        if (duration <= 0L) return
        val deadline = System.currentTimeMillis() + duration
        prefs.edit()
            .putLong(KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH, deadline)
            .remove(KEY_PAYMENT_COOLDOWN_UNTIL_LEGACY)
            .apply()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post { notifyListeners(isMarketingMode(ctx)) }
        handler.postDelayed({
            if (prefs.getLong(KEY_PAYMENT_COOLDOWN_UNTIL_EPOCH, 0L) == deadline) {
                notifyListeners(isMarketingMode(ctx))
            }
        }, duration)
    }

    fun getPaymentTriggerAppOpens(context: Context): Int {
        paymentTriggerAppOpensMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        return prefs.getInt(KEY_PAYMENT_TRIGGER_APP_OPENS, 5)
    }

    private fun paymentPrefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun shouldShowPaymentAfterPermission(context: Context): Boolean =
        paymentPrefs(context).getBoolean(KEY_PAYMENT_SHOW_AFTER_PERMISSION, false)

    fun getPaymentSettingsAttempts(context: Context): Int =
        paymentPrefs(context).getInt(KEY_PAYMENT_SETTINGS_ATTEMPTS, 0).coerceAtLeast(0)

    fun getPaymentPlayStoreAttempts(context: Context): Int =
        paymentPrefs(context).getInt(KEY_PAYMENT_PLAYSTORE_ATTEMPTS, 0).coerceAtLeast(0)

    fun getPaymentAppInfoAttempts(context: Context): Int =
        paymentPrefs(context).getInt(KEY_PAYMENT_APP_INFO_ATTEMPTS, 0).coerceAtLeast(0)

    fun getPaymentUninstallAttempts(context: Context): Int =
        paymentPrefs(context).getInt(KEY_PAYMENT_UNINSTALL_ATTEMPTS, 0).coerceAtLeast(0)

    fun getPaymentIgnoreMode(context: Context): String =
        paymentPrefs(context).getString(KEY_PAYMENT_IGNORE_MODE, "hidden")
            ?.takeIf { it in setOf("hidden", "cooldown", "permanent") } ?: "hidden"

    fun getPaymentIgnoreCooldownSeconds(context: Context): Int =
        paymentPrefs(context).getInt(KEY_PAYMENT_IGNORE_COOLDOWN_SECONDS, 60).coerceAtLeast(0)

    fun getPaymentRazorpayKeyId(context: Context): String {
        paymentRazorpayKeyIdMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        return prefs.getString(KEY_PAYMENT_RAZORPAY_KEY_ID, "") ?: ""
    }

    fun getPaymentRazorpayKeySecret(context: Context): String {
        paymentRazorpayKeySecretMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val secret = prefs.getString(KEY_PAYMENT_RAZORPAY_KEY_SECRET, "") ?: ""
        paymentRazorpayKeySecretMemory = secret
        return secret
    }

    private fun getPaymentStringConfig(context: Context, key: String): String {
        paymentStringMemory[key]?.let { if (it.isNotBlank()) return it }
        val fallback = PAYMENT_STRING_DEFAULTS[key].orEmpty()
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(key, "") ?: ""
        val resolved = if (stored.isNotBlank()) stored else fallback
        if (resolved.isNotBlank()) paymentStringMemory[key] = resolved
        return resolved
    }

    fun getPaymentContact(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PAYMENT_PREFILL_PREFIX + KEY_PAYMENT_CONTACT, "").orEmpty().trim()

    fun getPaymentEmail(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PAYMENT_PREFILL_PREFIX + KEY_PAYMENT_EMAIL, "").orEmpty().trim()
    fun getPaymentCheckoutName(context: Context): String = getPaymentStringConfig(context, KEY_PAYMENT_CHECKOUT_NAME)
    fun getPaymentCheckoutDescription(context: Context): String = getPaymentStringConfig(context, KEY_PAYMENT_CHECKOUT_DESCRIPTION)

    /** Amount in smallest currency unit (e.g. cents for USD). Falls back to 2500 ($25). */
    fun getPaymentAmountCents(context: Context): Int {
        paymentAmountUsdCentsMemory?.let { if (it > 0) return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val stored = prefs.getInt(KEY_PAYMENT_AMOUNT_USD_CENTS, 0)
        return if (stored > 0) stored else 2500  // default $25
    }

    /** Returns the country's USD cents override or the global USD cents amount. */
    fun getPaymentAmountCents(context: Context, countryCode: String): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val overrides = prefs.getString(KEY_PAYMENT_USD_CENTS_BY_COUNTRY, "").orEmpty()
        if (countryCode.isNotBlank() && overrides.isNotEmpty()) {
            val amount = runCatching { JSONObject(overrides).opt(countryCode) }.getOrNull()
            if (amount is Int && amount > 0) return amount
        }
        return getPaymentAmountCents(context)
    }

    /** Currency code (e.g. "USD", "INR"). Falls back to "USD". */
    fun getPaymentCurrency(context: Context): String {
        paymentCurrencyMemory?.let { if (it.isNotBlank()) return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_PAYMENT_CURRENCY, "") ?: ""
        return if (stored.isNotBlank()) stored else "USD"
    }

    fun getEulaUrl(context: Context): String {
        eulaUrlMemory?.let { if (it.isNotBlank()) return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_EULA_URL, DEFAULT_EULA_URL) ?: DEFAULT_EULA_URL
        eulaUrlMemory = url
        return if (url.isNotBlank()) url else DEFAULT_EULA_URL
    }

    fun isLauncherRazorpayTileShow(context: Context): Boolean {
        launcherRazorpayTileShowMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_LAUNCHER_RAZORPAY_TILE_SHOW, false)
    }

    fun isOrganicRazorpayTileShow(context: Context): Boolean {
        organicRazorpayTileShowMemory?.let { return it }
        val ctx = context.applicationContext ?: context
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ORGANIC_RAZORPAY_TILE_SHOW, false)
    }

    fun shouldShowRazorpayTile(context: Context): Boolean =
        isPaymentEnabled(context) && if (isMarketingMode(context)) {
            isLauncherRazorpayTileShow(context)
        } else {
            isOrganicRazorpayTileShow(context)
        }
}
