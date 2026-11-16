package app.lawnchair.config

import android.content.Context
import android.net.Uri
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
        if (prefs.contains(KEY_REFERRER_URL)) {
            val savedReferrer = prefs.getString(KEY_REFERRER_URL, "")
            val isCampaign = matchesMarketingSignals(
                savedReferrer, RemoteConfigManager.getMarketingReferrerSignals(appContext)
            )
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

                                val isCampaign = matchesMarketingSignals(
                                    referrerUrl, RemoteConfigManager.getMarketingReferrerSignals(appContext)
                                )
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
                                onComplete?.invoke(false)
                            } finally {
                                try {
                                    referrerClient.endConnection()
                                } catch (_: Exception) {}
                            }
                        }
                        InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED -> {
                            Log.w(TAG, "Install referrer not supported on this device")
                            prefs.edit().putString(KEY_REFERRER_URL, "").apply()
                            onComplete?.invoke(false)
                        }
                        InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE -> {
                            Log.w(TAG, "Install referrer service unavailable")
                            onComplete?.invoke(false)
                        }
                        else -> {
                            Log.w(TAG, "Install referrer setup response: $responseCode")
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

    private fun parseReferrer(referrer: String?): Map<String, List<String>> {
        val query = referrer.orEmpty().substringAfter('?').substringBefore('#')
        return query.split('&').mapNotNull { field ->
            val separator = field.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val key = Uri.decode(field.substring(0, separator)).trim().lowercase()
            val value = Uri.decode(field.substring(separator + 1).replace('+', ' ')).trim()
            if (value.isEmpty()) null else key to value
        }.groupBy({ it.first }, { it.second })
    }

    fun isCampaignReferrer(referrer: String?): Boolean = hasPaidAttribution(parseReferrer(referrer))

    private fun matchesMarketingSignals(referrer: String?, signals: Set<String>?): Boolean {
        if (signals?.contains("google") == true && Uri.decode(referrer.orEmpty()).contains("google", ignoreCase = true)) {
            return true
        }
        return hasPaidAttribution(parseReferrer(referrer), signals)
    }

    private fun hasPaidAttribution(
        parameters: Map<String, List<String>>,
        signals: Set<String>? = null,
    ): Boolean {
        val sources = parameters["utm_source"].orEmpty()
        val mediums = parameters["utm_medium"].orEmpty()
        if (sources.any { it.equals("(not set)", ignoreCase = true) } ||
            mediums.any { it.equals("organic", ignoreCase = true) || it.equals("(not set)", ignoreCase = true) }
        ) return false

        val hasPaidMedium = mediums.any {
            it.lowercase() in setOf("cpi", "cpc", "ppc", "paid", "paid_social", "cpm")
        }
        val hasClickId = listOf("gclid", "gbraid", "wbraid", "fbclid", "click_id", "ad_id")
            .any { key -> (signals == null || key in signals) && !parameters[key].isNullOrEmpty() }
        val hasMatchingMedium = hasPaidMedium &&
            (signals == null || ("google" in signals && sources.any { it.equals("google", ignoreCase = true) }))
        return hasMatchingMedium || hasClickId
    }

    fun getSavedReferrerUrl(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_REFERRER_URL, "") ?: ""
    }

    fun isReferrerChecked(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.contains(KEY_REFERRER_URL)
    }

    fun isMarketingCampaignUser(context: Context): Boolean {
        if (!RemoteConfigManager.isLauncherMarketingEnabled(context)) return false
        val referrer = getSavedReferrerUrl(context)
        if (matchesMarketingSignals(referrer, RemoteConfigManager.getMarketingReferrerSignals(context))) return true
        val parameters = parseReferrer(referrer)

        val allowedIds = RemoteConfigManager.getCampaignIds(context).map { it.trim().lowercase() }.toSet()
        val matchesCampaign = listOf("utm_campaign", "campaign_id", "campaign_ids", "campaignid")
            .any { key -> parameters[key].orEmpty().any { it.lowercase() in allowedIds } }
        if (matchesCampaign) return true

        val allowedAdGroupIds = RemoteConfigManager.getAdGroupIds(context)
        return listOf("ad_group_id", "adgroup_id", "adgroupid", "ad_group_ids", "adgroup_ids")
            .any { key -> parameters[key].orEmpty().any { it in allowedAdGroupIds } }
    }
}
