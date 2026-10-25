package app.lawnchair.config

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.android.installreferrer.api.ReferrerDetails

object InstallReferrerManager {
    private const val TAG = "InstallReferrerManager"
    private const val PREFS_NAME = "remote_config_prefs"
    const val KEY_IS_MARKETING_CAMPAIGN = "is_marketing_campaign"
    const val KEY_REFERRER_URL = "install_referrer_url"
    const val KEY_REFERRER_CHECKED = "install_source_checked"

    fun checkInstallReferrer(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Zero Delay: If already checked and saved, re-evaluate instantly from cache
        if (prefs.getBoolean(KEY_REFERRER_CHECKED, false) || prefs.contains(KEY_REFERRER_URL)) {
            val savedReferrer = prefs.getString(KEY_REFERRER_URL, "")
            val isCampaign = isCampaignReferrer(savedReferrer)
            prefs.edit().putBoolean(KEY_IS_MARKETING_CAMPAIGN, isCampaign).apply()
            Log.d(TAG, "Cached referrer evaluated in 0ms: isCampaign=$isCampaign (url=$savedReferrer)")
            onComplete?.invoke(isCampaign)
            return
        }

        try {
            val referrerClient = InstallReferrerClient.newBuilder(appContext).build()
            val mainHandler = Handler(Looper.getMainLooper())
            var isHandled = false

            // Timeout safety: Never freeze or block execution if Play Store service hangs
            val timeoutRunnable = Runnable {
                synchronized(this) {
                    if (!isHandled) {
                        isHandled = true
                        Log.w(TAG, "Install referrer check timed out after 2.0s - falling back to organic safe default")
                        try {
                            referrerClient.endConnection()
                        } catch (_: Exception) {}
                        prefs.edit()
                            .putBoolean(KEY_REFERRER_CHECKED, true)
                            .putBoolean(KEY_IS_MARKETING_CAMPAIGN, false)
                            .apply()
                        onComplete?.invoke(false)
                    }
                }
            }
            mainHandler.postDelayed(timeoutRunnable, 2000)

            referrerClient.startConnection(object : InstallReferrerStateListener {
                override fun onInstallReferrerSetupFinished(responseCode: Int) {
                    synchronized(this@InstallReferrerManager) {
                        if (isHandled) return
                        isHandled = true
                        mainHandler.removeCallbacks(timeoutRunnable)
                    }

                    when (responseCode) {
                        InstallReferrerClient.InstallReferrerResponse.OK -> {
                            try {
                                val response: ReferrerDetails = referrerClient.installReferrer
                                val referrerUrl = response.installReferrer ?: ""
                                Log.e(TAG, "Install referrer received: $referrerUrl")

                                val isCampaign = isCampaignReferrer(referrerUrl)
                                prefs.edit()
                                    .putString(KEY_REFERRER_URL, referrerUrl)
                                    .putBoolean(KEY_IS_MARKETING_CAMPAIGN, isCampaign)
                                    .putBoolean(KEY_REFERRER_CHECKED, true)
                                    .apply()

                                if (isCampaign) {
                                    Log.e(TAG, "Google Ads / CPI marketing campaign detected: $referrerUrl")
                                } else {
                                    Log.e(TAG, "Organic install detected: $referrerUrl")
                                }
                                onComplete?.invoke(isCampaign)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error reading referrer details", e)
                                prefs.edit().putBoolean(KEY_REFERRER_CHECKED, true).apply()
                                onComplete?.invoke(false)
                            } finally {
                                try {
                                    referrerClient.endConnection()
                                } catch (_: Exception) {}
                            }
                        }
                        InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED -> {
                            Log.w(TAG, "Install referrer not supported on this device")
                            prefs.edit().putBoolean(KEY_REFERRER_CHECKED, true).apply()
                            onComplete?.invoke(false)
                        }
                        InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE -> {
                            Log.w(TAG, "Install referrer service unavailable")
                            prefs.edit().putBoolean(KEY_REFERRER_CHECKED, true).apply()
                            onComplete?.invoke(false)
                        }
                        else -> {
                            Log.w(TAG, "Install referrer setup response: $responseCode")
                            prefs.edit().putBoolean(KEY_REFERRER_CHECKED, true).apply()
                            onComplete?.invoke(false)
                        }
                    }
                }

                override fun onInstallReferrerServiceDisconnected() {
                    Log.d(TAG, "Install referrer service disconnected")
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing InstallReferrerClient", e)
            onComplete?.invoke(false)
        }
    }

    /**
     * Strict Google Ads Referrer Parser:
     * - Organic Filter (CRITICAL): utm_medium=organic or (not set) returns false.
     * - Paid Google Ads Signals: gclid, gbraid, wbraid, or utm_medium=cpi/cpc/ppc/paid returns true.
     * - Safety Fallback: empty/null returns false.
     */
    fun isCampaignReferrer(referrer: String?): Boolean {
        if (referrer.isNullOrBlank()) return false
        val lower = referrer.lowercase()

        // 1. ORGANIC FILTER (CRITICAL - Never treat organic or unset users as Google Ads!)
        if (lower.contains("utm_medium=organic") ||
            lower.contains("utm_source=(not set)") ||
            lower.contains("utm_source=(not%20set)") ||
            lower.contains("utm_medium=(not set)") ||
            lower.contains("utm_medium=(not%20set)")
        ) {
            return false
        }

        // 2. PAID GOOGLE ADS CLICK IDS (Google Ads CPI, Search, Display, YouTube, App Campaigns)
        if (lower.contains("gclid=") || lower.contains("gclid") ||
            lower.contains("gbraid=") || lower.contains("wbraid=")
        ) {
            return true
        }

        // 3. PAID META / FACEBOOK CLICK ID
        if (lower.contains("fbclid=") || lower.contains("fbclid")) {
            return true
        }

        // 4. PAID MEDIUM SIGNALS (CPI, CPC, PPC, PAID)
        if (lower.contains("utm_medium=cpi") ||
            lower.contains("utm_medium=cpc") ||
            lower.contains("utm_medium=ppc") ||
            lower.contains("utm_medium=paid")
        ) {
            return true
        }

        // 5. PAID CAMPAIGN WITH NON-ORGANIC SOURCE
        if (lower.contains("utm_campaign=") &&
            !lower.contains("utm_campaign=(not set)") &&
            !lower.contains("utm_campaign=(not%20set)") &&
            !lower.contains("utm_source=google-play")
        ) {
            return true
        }

        // 6. OTHER KNOWN AD IDENTIFIERS
        if (lower.contains("click_id=") || lower.contains("ad_id=") || lower.contains("campaign_id=")) {
            return true
        }

        return false
    }

    fun getSavedReferrerUrl(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_REFERRER_URL, "") ?: ""
    }

    fun isReferrerChecked(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_REFERRER_CHECKED, false) || prefs.contains(KEY_REFERRER_URL)
    }

    fun isMarketingCampaignUser(context: Context): Boolean {
        // Master switch: if is_launcher_marketing is false, marketing flow is strictly disabled
        if (!RemoteConfigManager.isLauncherMarketingEnabled(context)) {
            Log.d(TAG, "is_launcher_marketing is FALSE. Suppressing marketing flow.")
            return false
        }

        val savedReferrer = getSavedReferrerUrl(context)
        val lowerReferrer = savedReferrer.lowercase()

        // If specific campaign IDs are required, check matching
        if (RemoteConfigManager.isCheckCampaignIdEnabled(context)) {
            val targetIds = RemoteConfigManager.getCampaignIds(context)
            if (targetIds.isNotEmpty()) {
                val hasMatch = targetIds.any { id ->
                    val cleanId = id.trim().lowercase()
                    cleanId.isNotEmpty() && (
                        lowerReferrer.contains("utm_campaign=$cleanId") ||
                        lowerReferrer.contains("campaign_id=$cleanId") ||
                        lowerReferrer.contains("campaign_ids=$cleanId") ||
                        lowerReferrer.contains("campaignid=$cleanId") ||
                        lowerReferrer.contains(cleanId)
                    )
                }
                if (!hasMatch) {
                    Log.d(TAG, "Referrer ($savedReferrer) did not match any allowed campaign IDs: $targetIds")
                    return false
                }
            }
        }

        if (savedReferrer.isNotBlank()) {
            return isCampaignReferrer(savedReferrer)
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_IS_MARKETING_CAMPAIGN, false)
    }
}
