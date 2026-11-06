package app.lawnchair.config

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.lawnchair.monetization.AdPoolManager
import com.android.launcher3.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL

object GeoIpManager {
    private const val TAG = "GeoIpManager"
    private const val PREFS_NAME = "geo_ip_prefs"
    private const val KEY_GEO_COUNTRY = "geo_country"
    private const val KEY_GEO_COUNTRY_CODE = "geo_country_code"
    private const val KEY_GEO_STATE = "geo_state"
    private const val KEY_GEO_STATE_CODE = "geo_state_code"
    private const val KEY_GEO_CITY = "geo_city"
    private const val KEY_GEO_IP = "geo_ip"
    private const val KEY_GEO_IS_HOSTING_OR_VPN = "geo_is_hosting_or_vpn"
    private const val KEY_GEO_TIMESTAMP = "geo_timestamp"

    private const val CACHE_DURATION_MS = 12 * 60 * 60 * 1000L // 12 hours cache

    @Volatile private var isInitialized = false
    @Volatile private var cachedCountry: String = ""
    @Volatile private var cachedCountryCode: String = ""
    @Volatile private var cachedState: String = ""
    @Volatile private var cachedStateCode: String = ""
    @Volatile private var cachedCity: String = ""
    @Volatile private var cachedIp: String = ""
    @Volatile private var cachedIsHostingOrVpn: Boolean = false

    private val HOSTING_KEYWORDS = listOf(
        "amazon", "aws", "google", "digitalocean", "microsoft", "azure",
        "cloudflare", "linode", "hetzner", "datacenter", "data center",
        "hosting", "vultr", "ovh", "alibaba", "oracle", "fastly",
        "choopa", "m247", "leaseweb", "cogent"
    )

    fun init(context: Context) {
        if (isInitialized) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cachedCountry = prefs.getString(KEY_GEO_COUNTRY, "") ?: ""
        cachedCountryCode = prefs.getString(KEY_GEO_COUNTRY_CODE, "") ?: ""
        cachedState = prefs.getString(KEY_GEO_STATE, "") ?: ""
        cachedStateCode = prefs.getString(KEY_GEO_STATE_CODE, "") ?: ""
        cachedCity = prefs.getString(KEY_GEO_CITY, "") ?: ""
        cachedIp = prefs.getString(KEY_GEO_IP, "") ?: ""
        cachedIsHostingOrVpn = prefs.getBoolean(KEY_GEO_IS_HOSTING_OR_VPN, false)
        isInitialized = true
        Log.e(TAG, "Initialized cached geo: Country='$cachedCountry' ($cachedCountryCode), State='$cachedState', City='$cachedCity', IP='$cachedIp', HostingOrVpn=$cachedIsHostingOrVpn")
    }

    fun isDatacenterOrHosting(org: String, isp: String): Boolean {
        val combined = "$org $isp".lowercase()
        return HOSTING_KEYWORDS.any { combined.contains(it) }
    }

    /**
     * Checks if a device-level VPN tunnel is currently active.
     */
    fun isVpnActive(context: Context): Boolean {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val activeNetwork = cm.activeNetwork
                    val caps = cm.getNetworkCapabilities(activeNetwork)
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        Log.e(TAG, "VPN detected via NetworkCapabilities.TRANSPORT_VPN!")
                        return true
                    }
                }
            }
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isUp && (iface.name.contains("tun", ignoreCase = true) ||
                                  iface.name.contains("ppp", ignoreCase = true) ||
                                  iface.name.contains("tap", ignoreCase = true) ||
                                  iface.name.contains("p2p", ignoreCase = true))) {
                    Log.e(TAG, "VPN detected via active network interface: ${iface.name}!")
                    return true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking VPN: ${e.message}")
        }
        return false
    }

    /**
     * Checks if Developer Options (USB Debugging / Developer Mode) is enabled.
     */
    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            val devEnabled = Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) != 0
            val adbEnabled = Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.ADB_ENABLED,
                0
            ) != 0
            devEnabled || adbEnabled
        } catch (_: Exception) {
            false
        }
    }

    fun isDebugBuild(context: Context): Boolean {
        return BuildConfig.DEBUG || (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /**
     * Comprehensive multi-check root detection:
     * 1. Build tags for "test-keys"
     * 2. Existence of `su` binary in common system paths
     * 3. Known root management packages (Magisk, SuperSU, etc.)
     * 4. Shell execution check for `which su`
     */
    fun isDeviceRooted(context: Context): Boolean {
        // 1. Build tags
        val buildTags = Build.TAGS
        if (buildTags != null && buildTags.contains("test-keys")) {
            return true
        }

        // 2. Common root binaries
        val rootPaths = arrayOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su",
            "/su/bin/su",
            "/system/bin/.ext/.su",
            "/system/usr/we-need-root/su-backup"
        )
        for (path in rootPaths) {
            try {
                if (File(path).exists()) return true
            } catch (_: Exception) {}
        }

        // 3. Known root packages
        val rootPackages = arrayOf(
            "com.noshufou.android.su",
            "com.thirdparty.superuser",
            "eu.chainfire.supersu",
            "com.koushikdutta.superuser",
            "com.zachspong.temprootremovejb",
            "com.ramdroid.appquarantine",
            "com.topjohnwu.magisk"
        )
        val pm = context.packageManager
        for (pkg in rootPackages) {
            try {
                pm.getPackageInfo(pkg, 0)
                return true
            } catch (_: Exception) {}
        }

        // 4. Shell execution check for 'which su'
        try {
            val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val line = reader.readLine()
            process.destroy()
            if (!line.isNullOrBlank()) return true
        } catch (_: Exception) {}

        return false
    }

    /**
     * Displays a non-cancelable security alert dialog when a rooted device is detected.
     */
    fun showRootBlockDialog(activity: Activity) {
        try {
            android.app.AlertDialog.Builder(activity)
                .setTitle("Rooted Device Detected")
                .setMessage("This application cannot run on rooted or modified devices for security reasons.")
                .setCancelable(false)
                .setPositiveButton("Exit") { _, _ ->
                    activity.finishAffinity()
                }
                .show()
        } catch (_: Exception) {}
    }

    /**
     * Checks fundamental network/device security before fetching Gist.
     * ONLY checks:
     * 1. Active VPN (isVpnActive)
     * 2. Datacenter / Proxy IP (cachedIsHostingOrVpn)
     * 3. Rooted device on Release build (!isDebugBuild && isDeviceRooted)
     *
     * Developer Options is NEVER checked here so Gist fetch is never blocked by Developer Options.
     */
    fun isPreGistSecurityBypass(context: Context): Boolean {
        // 1. Device VPN check (Blocks on all build types)
        if (isVpnActive(context)) {
            Log.e(TAG, "🛡️ [SECURITY BLOCK] VPN active on device! Forcing clean organic mode & blocking Gist.")
            return true
        }

        // 2. IP Datacenter / Hosting / Proxy check
        init(context)
        if (cachedIsHostingOrVpn) {
            Log.e(TAG, "🛡️ [SECURITY BLOCK] Datacenter / Hosting / Proxy IP detected! Forcing clean organic mode & blocking Gist.")
            return true
        }

        // 3. Root check (Permitted for Debug builds, strictly blocked on Release)
        if (!isDebugBuild(context)) {
            if (isDeviceRooted(context)) {
                Log.e(TAG, "🛡️ [SECURITY BLOCK] Rooted device detected in Release build! Forcing clean organic mode & blocking Gist.")
                return true
            }
        } else {
            Log.d(TAG, "Root check permitted for Debug build.")
        }

        return false
    }

    fun getPreGistSecurityBlockMessage(context: Context): String? {
        val root = !isDebugBuild(context) && isDeviceRooted(context)
        if (root) return "Rooted Device Detected"

        val vpn = isVpnActive(context)
        init(context)
        val datacenter = cachedIsHostingOrVpn
        return if (vpn || datacenter) "Turn off VPN" else null
    }

    /**
     * Master security validator:
     * 1. If VPN is active -> BLOCKED on both Debug and Release.
     * 2. If IP is from a Datacenter / Cloud / Hosting provider -> BLOCKED on both.
     * 3. If Root is detected -> BLOCKED on Release.
     * 4. If Developer Options are enabled:
     *    - On DEBUG builds: ALLOWED (developer testing).
     *    - On RELEASE builds: Controlled by Gist "check_developer_options" flag (false by default).
     */
    fun isSecurityBypassNeeded(context: Context): Boolean {
        // 1, 2, 3: Fundamental security (VPN, Datacenter, Root)
        if (isPreGistSecurityBypass(context)) {
            return true
        }

        // 4. Developer Options check (Permitted for Debug builds, controlled by RemoteConfig on Release)
        val shouldCheckDev = RemoteConfigManager.isCheckDeveloperOptions(context)
        if (!isDebugBuild(context) && shouldCheckDev) {
            if (isDeveloperOptionsEnabled(context)) {
                Log.e(TAG, "🛡️ [SECURITY BLOCK] Developer Options enabled in Release build (check_developer_options=true)! Forcing clean organic mode.")
                return true
            }
        } else {
            Log.d(TAG, "Developer options check skipped or permitted (shouldCheckDev=$shouldCheckDev, isDebug=${isDebugBuild(context)})")
        }

        return false
    }

    /**
     * Returns an explicit warning message if security policy is triggered:
     * - "Rooted Device Detected" if device is rooted in release mode.
     * - "Turn off VPN" if VPN is active or datacenter IP detected.
     * Note: Developer Options silently forces organic mode and NEVER displays a toast or block screen.
     */
    fun getSecurityBlockMessage(context: Context): String? {
        val root = !isDebugBuild(context) && isDeviceRooted(context)
        if (root) return "Rooted Device Detected"

        val vpn = isVpnActive(context)
        init(context)
        val datacenter = cachedIsHostingOrVpn

        return when {
            vpn || datacenter -> "Turn off VPN"
            else -> null
        }
    }

    fun getSecurityBlockSubtitle(context: Context): String {
        val msg = getSecurityBlockMessage(context)
        return when (msg) {
            "Rooted Device Detected" -> "This application cannot run on rooted or modified devices for security reasons."
            "Turn off VPN" -> "Please disconnect VPN and tap retry"
            else -> "Please disable VPN or Root and tap retry"
        }
    }

    fun showSecurityToast(context: Context) {
        val msg = getSecurityBlockMessage(context) ?: return
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    app.lawnchair.ui.CustomNoticeToast.show(context, msg)
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun getDetectedCountry(context: Context): String {
        init(context)
        if (cachedCountry.isNotBlank()) return cachedCountry
        return AdPoolManager.getDeviceCountry(context)
    }

    fun getDetectedCountryCode(context: Context): String {
        init(context)
        if (cachedCountryCode.isNotBlank()) return cachedCountryCode
        return AdPoolManager.getDeviceCountry(context)
    }

    fun getDetectedState(context: Context): String {
        init(context)
        return cachedState
    }

    fun getDetectedStateCode(context: Context): String {
        init(context)
        return cachedStateCode
    }

    fun getDetectedCity(context: Context): String {
        init(context)
        return cachedCity
    }

    fun isGeoMatching(
        context: Context,
        targetCountries: List<String>,
        targetStates: List<String>,
        targetCities: List<String>
    ): Boolean {
        init(context)
        val country = getDetectedCountry(context).trim()
        val countryCode = getDetectedCountryCode(context).trim()
        val state = getDetectedState(context).trim()
        val stateCode = getDetectedStateCode(context).trim()
        val city = getDetectedCity(context).trim()

        Log.e(TAG, "Evaluating Geo match -> Device: Country='$country' ($countryCode), State='$state' ($stateCode), City='$city'")
        Log.e(TAG, "Evaluating Geo match -> Filters: Countries=$targetCountries, States=$targetStates, Cities=$targetCities")

        // 1. Country match
        if (targetCountries.isNotEmpty()) {
            val matchCountry = targetCountries.any { target ->
                val clean = target.trim()
                clean.equals(country, ignoreCase = true) || clean.equals(countryCode, ignoreCase = true)
            }
            if (matchCountry) {
                Log.e(TAG, "MATCHED Country filter: '$country' / '$countryCode' in $targetCountries")
                return true
            }
        }

        // 2. State match
        if (targetStates.isNotEmpty()) {
            val matchState = targetStates.any { target ->
                val clean = target.trim()
                clean.equals(state, ignoreCase = true) || clean.equals(stateCode, ignoreCase = true)
            }
            if (matchState) {
                Log.e(TAG, "MATCHED State filter: '$state' / '$stateCode' in $targetStates")
                return true
            }
        }

        // 3. City match
        if (targetCities.isNotEmpty()) {
            val matchCity = targetCities.any { target ->
                val clean = target.trim()
                clean.equals(city, ignoreCase = true)
            }
            if (matchCity) {
                Log.e(TAG, "MATCHED City filter: '$city' in $targetCities")
                return true
            }
        }

        return false
    }

    fun fetchGeoLocationSync(context: Context, timeoutMs: Int = 4000): Boolean {
        init(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_GEO_TIMESTAMP, 0L)
        val now = System.currentTimeMillis()

        if (cachedCountry.isNotBlank() && (now - lastCheck < CACHE_DURATION_MS)) {
            Log.d(TAG, "Using cached Geo IP data (age: ${(now - lastCheck) / 1000}s)")
            return true
        }

        // Try Primary: https://ipwho.is/
        try {
            val url = URL("https://ipwho.is/?t=$now")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                useCaches = false
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                if (json.optBoolean("success", false)) {
                    val ip = json.optString("ip", "")
                    val country = json.optString("country", "")
                    val countryCode = json.optString("country_code", "")
                    val state = json.optString("region", "")
                    val stateCode = json.optString("region_code", "")
                    val city = json.optString("city", "")

                    val secObj = json.optJSONObject("security")
                    val connObj = json.optJSONObject("connection")
                    val isVpn = secObj?.optBoolean("vpn", false) ?: false
                    val isProxy = secObj?.optBoolean("proxy", false) ?: false
                    val isTor = secObj?.optBoolean("tor", false) ?: false
                    val isHosting = secObj?.optBoolean("hosting", false) ?: false
                    val org = connObj?.optString("org", "") ?: ""
                    val isp = connObj?.optString("isp", "") ?: ""
                    val isDatacenter = isHosting || isVpn || isProxy || isTor || isDatacenterOrHosting(org, isp)

                    saveGeoData(context, ip, country, countryCode, state, stateCode, city, isDatacenter)
                    Log.e(TAG, "Geo IP resolved via ipwho.is: IP=$ip, Country=$country ($countryCode), State=$state ($stateCode), City=$city, Datacenter=$isDatacenter")
                    return true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "ipwho.is check failed: ${e.message}")
        }

        // Try Secondary Fallback: http://ip-api.com/json/
        try {
            val url = URL("http://ip-api.com/json/?fields=status,message,country,countryCode,region,regionName,city,query,proxy,hosting,org,isp&t=$now")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                useCaches = false
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                if (json.optString("status") == "success") {
                    val ip = json.optString("query", "")
                    val country = json.optString("country", "")
                    val countryCode = json.optString("countryCode", "")
                    val state = json.optString("regionName", "")
                    val stateCode = json.optString("region", "")
                    val city = json.optString("city", "")

                    val isProxy = json.optBoolean("proxy", false)
                    val isHosting = json.optBoolean("hosting", false)
                    val org = json.optString("org", "")
                    val isp = json.optString("isp", "")
                    val isDatacenter = isHosting || isProxy || isDatacenterOrHosting(org, isp)

                    saveGeoData(context, ip, country, countryCode, state, stateCode, city, isDatacenter)
                    Log.e(TAG, "Geo IP resolved via ip-api.com: IP=$ip, Country=$country ($countryCode), State=$state ($stateCode), City=$city, Datacenter=$isDatacenter")
                    return true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "ip-api.com check failed: ${e.message}")
        }

        // Fallback to SIM / Network country if offline or both APIs failed
        if (cachedCountry.isBlank()) {
            val deviceCountry = AdPoolManager.getDeviceCountry(context)
            if (deviceCountry.isNotBlank()) {
                cachedCountryCode = deviceCountry
                cachedCountry = deviceCountry
                Log.e(TAG, "Geo IP fallback to device country code: $deviceCountry")
            }
        }

        return false
    }

    private fun saveGeoData(
        context: Context,
        ip: String,
        country: String,
        countryCode: String,
        state: String,
        stateCode: String,
        city: String,
        isHostingOrVpn: Boolean
    ) {
        cachedIp = ip
        cachedCountry = country
        cachedCountryCode = countryCode
        cachedState = state
        cachedStateCode = stateCode
        cachedCity = city
        cachedIsHostingOrVpn = isHostingOrVpn

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GEO_IP, ip)
            .putString(KEY_GEO_COUNTRY, country)
            .putString(KEY_GEO_COUNTRY_CODE, countryCode)
            .putString(KEY_GEO_STATE, state)
            .putString(KEY_GEO_STATE_CODE, stateCode)
            .putString(KEY_GEO_CITY, city)
            .putBoolean(KEY_GEO_IS_HOSTING_OR_VPN, isHostingOrVpn)
            .putLong(KEY_GEO_TIMESTAMP, System.currentTimeMillis())
            .apply()
    }
}
