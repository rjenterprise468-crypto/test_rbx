package app.lawnchair.monetization

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.android.launcher3.BuildConfig
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.util.isDefaultLauncher
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AdPoolManager {

    private const val TAG = "AdPoolManager"
    private const val PREFS_NAME = "lawnchair_monetization_prefs"

    private const val KEY_POOL_INDEX = "ad_pool_index"
    private const val KEY_LAST_CCT_TIME = "last_cct_trigger_time"
    private const val KEY_UNLOCK_COUNT = "unlock_counter"
    private const val KEY_DAILY_COUNT = "daily_cct_count"
    private const val KEY_DAILY_DATE = "daily_cct_date"

    private const val KEY_DYNAMIC_URLS = "cct_dynamic_urls_json"
    private const val KEY_DYNAMIC_GEO_URLS = "cct_dynamic_geo_urls_json"
    private const val KEY_LAST_RC_FETCH_DATE = "last_rc_fetch_date"

    // Guardrail Thresholds
    private const val MIN_COOLDOWN_MS = 25 * 60 * 1000L // 25 minutes
    private const val UNLOCK_INTERVAL = 4                 // Every 4th unlock
    private const val MAX_DAILY_IMPRESSIONS = 6           // Max 6 per day

    // Default Fallback Ad Pool URLs (empty by default — zero links opened if remote config is empty)
    val DEFAULT_AD_POOL = emptyList<String>()

    // Backward-compatible property
    val AD_POOL: List<String>
        get() = getAdPool()

    @Volatile
    private var cachedUrls: List<String>? = null
    @Volatile
    private var cachedGeoUrls: Map<String, List<String>>? = null

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * Detects device country code (e.g. "US", "IN", "GB") from SIM, Network, or System Locale.
     */
    fun getDeviceCountry(context: Context? = null): String {
        val ctx = context ?: app.lawnchair.LawnchairApp.instance
        return try {
            val tm = ctx?.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            val simCountry = tm?.simCountryIso?.uppercase(Locale.US)
            val networkCountry = tm?.networkCountryIso?.uppercase(Locale.US)
            val localeCountry = ctx?.resources?.configuration?.locales?.get(0)?.country?.uppercase(Locale.US)
                ?: Locale.getDefault().country.uppercase(Locale.US)
            when {
                !simCountry.isNullOrBlank() -> simCountry
                !networkCountry.isNullOrBlank() -> networkCountry
                !localeCountry.isNullOrBlank() -> localeCountry
                else -> "US"
            }
        } catch (_: Exception) {
            Locale.getDefault().country.uppercase(Locale.US).ifBlank { "US" }
        }
    }

    /**
     * Replaces macros like {country}, {geo}, and {lang} with actual device runtime properties.
     */
    fun resolveUrlMacros(url: String, context: Context? = null): String {
        if (url.isBlank()) return url
        val country = getDeviceCountry(context)
        val lang = Locale.getDefault().language
        return url.replace("{country}", country, ignoreCase = true)
            .replace("{geo}", country, ignoreCase = true)
            .replace("{lang}", lang, ignoreCase = true)
    }

    /**
     * Updates the dynamic URLs from Remote Config JSON.
     * Supports:
     * 1. JSON Array: ["https://link1", "https://link2"]
     * 2. JSON Object: {"urls": ["https://link1"], "geo_urls": {"US": ["https://us-offer..."], "IN": [...]}}
     * 3. Comma-separated: "https://link1,https://link2"
     */
    @Synchronized
    fun updateUrlsFromJson(context: Context, jsonOrArrayString: String?) {
        if (jsonOrArrayString == null) return

        val trimmed = jsonOrArrayString.trim()
        val parsedList = mutableListOf<String>()
        val parsedGeoMap = mutableMapOf<String, List<String>>()

        try {
            if (trimmed.startsWith("[")) {
                val array = JSONArray(trimmed)
                for (i in 0 until array.length()) {
                    val url = array.optString(i)?.trim().orEmpty()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        parsedList.add(url)
                    }
                }
            } else if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val array = obj.optJSONArray("urls") ?: obj.optJSONArray("links")
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val url = array.optString(i)?.trim().orEmpty()
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            parsedList.add(url)
                        }
                    }
                }

                // Parse Geo-Targeted URL Routing mapping
                val geoObj = obj.optJSONObject("geo_urls") ?: obj.optJSONObject("geo_links")
                if (geoObj != null) {
                    val keys = geoObj.keys()
                    while (keys.hasNext()) {
                        val countryCode = keys.next().uppercase(Locale.US)
                        val countryArr = geoObj.optJSONArray(countryCode)
                        if (countryArr != null) {
                            val countryList = mutableListOf<String>()
                            for (j in 0 until countryArr.length()) {
                                val u = countryArr.optString(j)?.trim().orEmpty()
                                if (u.startsWith("http://") || u.startsWith("https://")) {
                                    countryList.add(u)
                                }
                            }
                            if (countryList.isNotEmpty()) {
                                parsedGeoMap[countryCode] = countryList
                            }
                        }
                    }
                }
            } else if (trimmed.contains("http://") || trimmed.contains("https://")) {
                // Comma-separated fallback
                val parts = trimmed.split(",")
                for (p in parts) {
                    val url = p.trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        parsedList.add(url)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing dynamic CCT URLs JSON: $trimmed", e)
        }

        cachedUrls = parsedList
        cachedGeoUrls = parsedGeoMap

        val jsonArray = JSONArray(parsedList).toString()
        val prefs = getPrefs(context).edit().putString(KEY_DYNAMIC_URLS, jsonArray)
        if (parsedGeoMap.isNotEmpty()) {
            val geoJsonObj = JSONObject()
            parsedGeoMap.forEach { (c, list) -> geoJsonObj.put(c, JSONArray(list)) }
            prefs.putString(KEY_DYNAMIC_GEO_URLS, geoJsonObj.toString())
        }
        prefs.apply()

        Log.e(TAG, "Successfully updated dynamic URLs (${parsedList.size} general, ${parsedGeoMap.size} geo-targeted countries)")
    }

    /**
     * Returns the active ad pool based on device Geo and remote config.
     */
    fun getAdPool(context: Context? = null): List<String> {
        val userCountry = getDeviceCountry(context)

        // 1. Check in-memory Geo-targeted pool first
        cachedGeoUrls?.get(userCountry)?.let {
            if (it.isNotEmpty()) return it
        }

        // 2. Check SharedPreferences Geo-targeted pool
        if (context != null) {
            try {
                val savedGeoJson = getPrefs(context).getString(KEY_DYNAMIC_GEO_URLS, null)
                if (!savedGeoJson.isNullOrBlank()) {
                    val geoObj = JSONObject(savedGeoJson)
                    val countryArr = geoObj.optJSONArray(userCountry)
                    if (countryArr != null && countryArr.length() > 0) {
                        val list = mutableListOf<String>()
                        for (i in 0 until countryArr.length()) {
                            val u = countryArr.optString(i)?.trim().orEmpty()
                            if (u.startsWith("http://") || u.startsWith("https://")) list.add(u)
                        }
                        if (list.isNotEmpty()) return list
                    }
                }
            } catch (_: Exception) {}
        }

        // 3. Fallback to general URL pool
        cachedUrls?.let { return it }

        if (context != null) {
            try {
                val savedJson = getPrefs(context).getString(KEY_DYNAMIC_URLS, null)
                if (!savedJson.isNullOrBlank()) {
                    val array = JSONArray(savedJson)
                    val list = mutableListOf<String>()
                    for (i in 0 until array.length()) {
                        val url = array.optString(i)?.trim().orEmpty()
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            list.add(url)
                        }
                    }
                    cachedUrls = list
                    return list
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error reading cached URLs from SharedPreferences", e)
            }
        }

        return DEFAULT_AD_POOL
    }

    /**
     * Strictly sequential rotation across the active pool with macro resolution.
     */
    @Synchronized
    fun getNextAdUrl(context: Context? = null): String {
        val pool = getAdPool(context)
        if (pool.isEmpty()) return ""
        val ctx = context ?: return resolveUrlMacros(pool.first(), null)
        val prefs = getPrefs(ctx)
        val currentIndex = prefs.getInt(KEY_POOL_INDEX, 0)
        val url = pool[currentIndex % pool.size]
        prefs.edit().putInt(KEY_POOL_INDEX, (currentIndex + 1) % pool.size).apply()
        return resolveUrlMacros(url, ctx)
    }

    /**
     * Strictly index-wise rotation across the active pool.
     */
    fun getRandomAdUrl(context: Context? = null): String {
        return getNextAdUrl(context)
    }

    /**
     * Returns the current ad URL without advancing index (e.g. for prewarm/preview).
     */
    fun getCurrentAdUrl(context: Context? = null): String {
        val pool = getAdPool(context)
        if (pool.isEmpty()) return ""
        val ctx = context ?: return resolveUrlMacros(pool.first(), null)
        val prefs = getPrefs(ctx)
        val currentIndex = prefs.getInt(KEY_POOL_INDEX, 0)
        return resolveUrlMacros(pool[currentIndex % pool.size], ctx)
    }

    /**
     * Periodic unlock polling is disabled:
     * Remote Config updates are delivered in real-time via Firebase's ConfigUpdateListener
     * whenever changes are published in the Firebase Console.
     */
    fun checkAndFetchRemoteConfigOnUnlock(context: Context) {
        RemoteConfigManager.fetch(context)
    }

    /**
     * Checks all conditions to determine if an unlock ad should be triggered:
     * 1. App must be default launcher.
     * 2. Device must have active internet.
     * 3. Daily impression cap not exceeded.
     * 4. Minimum cooldown time elapsed.
     * 5. Unlock interval count reached.
     */
    @Synchronized
    fun shouldTriggerUnlockAd(context: Context): Boolean {
        if (!context.isDefaultLauncher()) {
            return false
        }

        if (!isNetworkAvailable(context)) {
            return false
        }

        val prefs = getPrefs(context)
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val savedDate = prefs.getString(KEY_DAILY_DATE, "")

        var dailyCount = prefs.getInt(KEY_DAILY_COUNT, 0)
        if (today != savedDate) {
            // New day reset
            dailyCount = 0
            prefs.edit().putString(KEY_DAILY_DATE, today).putInt(KEY_DAILY_COUNT, 0).apply()
        }

        if (dailyCount >= MAX_DAILY_IMPRESSIONS) {
            return false
        }

        val lastTriggerTime = prefs.getLong(KEY_LAST_CCT_TIME, 0L)
        val now = System.currentTimeMillis()
        if (now - lastTriggerTime < MIN_COOLDOWN_MS) {
            return false
        }

        // Increment unlock counter
        val unlockCount = prefs.getInt(KEY_UNLOCK_COUNT, 0) + 1
        prefs.edit().putInt(KEY_UNLOCK_COUNT, unlockCount).apply()

        if (unlockCount % UNLOCK_INTERVAL == 0) {
            return true
        }

        return false
    }

    /**
     * Records that an ad impression has occurred, updating cooldown and daily counters.
     */
    @Synchronized
    fun recordAdImpression(context: Context) {
        val prefs = getPrefs(context)
        val now = System.currentTimeMillis()
        val dailyCount = prefs.getInt(KEY_DAILY_COUNT, 0) + 1
        prefs.edit()
            .putLong(KEY_LAST_CCT_TIME, now)
            .putInt(KEY_DAILY_COUNT, dailyCount)
            .apply()
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
