package app.lawnchair.monetization

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession

object CctHelper {

    private const val TAG = "CctHelper"
    private var customTabsClient: CustomTabsClient? = null
    private var customTabsSession: CustomTabsSession? = null
    private var isWarmingUp = false
    private var pendingPrefetchUrl: String? = null

    private val connection = object : CustomTabsServiceConnection() {
        override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
            customTabsClient = client
            val warmed = client.warmup(0L)
            customTabsSession = client.newSession(CustomTabsCallback())
            isWarmingUp = false
            android.util.Log.e(TAG, "Chrome CustomTabsService CONNECTED! warmup(0L)=$warmed")

            // Pre-fetch primary ad URL dynamically
            val targetUrl = pendingPrefetchUrl ?: AdPoolManager.getRandomAdUrl()
            if (targetUrl.isNotBlank()) {
                try {
                    val prewarmed = customTabsSession?.mayLaunchUrl(
                        Uri.parse(targetUrl),
                        null,
                        null
                    )
                    android.util.Log.e(TAG, "Zero-latency mayLaunchUrl pre-render for $targetUrl (success=$prewarmed)")
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "mayLaunchUrl failed for $targetUrl", e)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            customTabsClient = null
            customTabsSession = null
            isWarmingUp = false
            android.util.Log.e(TAG, "Chrome CustomTabsService disconnected")
        }
    }

    /**
     * Pre-warms the browser engine in the background for zero-latency loading.
     * Optionally pre-renders the target URL in background RAM.
     */
    fun warmup(context: Context, prefetchUrl: String? = null) {
        if (!prefetchUrl.isNullOrBlank()) {
            pendingPrefetchUrl = prefetchUrl
        }

        val session = customTabsSession
        if (session != null) {
            // Already connected: execute mayLaunchUrl directly on existing session
            val urlToPreload = prefetchUrl ?: AdPoolManager.getRandomAdUrl(context)
            if (urlToPreload.isNotBlank()) {
                try {
                    val prewarmed = session.mayLaunchUrl(Uri.parse(urlToPreload), null, null)
                    android.util.Log.e(TAG, "Warm session mayLaunchUrl pre-render for $urlToPreload (success=$prewarmed)")
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "Failed mayLaunchUrl on existing session", e)
                }
            }
            return
        }

        if (isWarmingUp) return
        isWarmingUp = true
        try {
            val packageName = CustomTabsClient.getPackageName(context, null)
            if (packageName != null) {
                CustomTabsClient.bindCustomTabsService(context.applicationContext, packageName, connection)
                android.util.Log.e(TAG, "Binding Chrome CustomTabsService to $packageName with prefetch=${pendingPrefetchUrl ?: "default"}...")
            } else {
                isWarmingUp = false
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error binding CustomTabsService", e)
            isWarmingUp = false
        }
    }

    fun prefetchUrl(context: Context, url: String) {
        if (url.isBlank()) return
        warmup(context, url)
    }

    /**
     * Launches the given URL in a Chrome Custom Tab.
     * Guarded by organic CCT flag and marketing/launcher mode.
     */
    fun openUrl(context: Context, url: String?) {
        if (url.isNullOrBlank()) {
            android.util.Log.e("CctHelper", "URL is empty. Not opening CCT.")
            return
        }
        if (app.lawnchair.config.RemoteConfigManager.isMarketingMode(context) ||
            app.lawnchair.config.RemoteConfigManager.isLauncherMode(context) ||
            !app.lawnchair.config.RemoteConfigManager.isCctOrganicEnabled(context)) {
            android.util.Log.e("CctHelper", "BLOCKED: is_launcher/marketing user is TRUE or enable_cct_organic is false. ZERO links allowed!")
            return
        }
        val opened = tryOpenWithCct(context, url)
        if (opened) {
            val nextUrl = AdPoolManager.getRandomAdUrl(context)
            if (nextUrl.isNotBlank() && nextUrl != url) {
                prefetchUrl(context, nextUrl)
            }
        } else {
            val alternateUrl = AdPoolManager.getAdPool(context).firstOrNull { it != url }
            if (!alternateUrl.isNullOrBlank()) {
                android.util.Log.e("LawnchairAd", "CCT failed for $url, trying alternate: $alternateUrl")
                tryOpenWithFallback(context, alternateUrl)
            }
        }
    }

    /**
     * Launches next CCT URL in round-robin fashion as a fallback when ad units fail.
     * Guarded by security bypass (VPN/DevOptions) and the respective CCT fallback flag.
     */
    fun openCctFallback(context: Context, isOrganic: Boolean): Boolean {
        if (app.lawnchair.config.GeoIpManager.isSecurityBypassNeeded(context)) {
            android.util.Log.e("CctHelper", "openCctFallback: BLOCKED due to active VPN, Developer Options, or Datacenter.")
            return false
        }
        val isAllowed = if (isOrganic) {
            app.lawnchair.config.RemoteConfigManager.isEnableCctOrganicFallback(context)
        } else {
            app.lawnchair.config.RemoteConfigManager.isEnableCctLauncherFallback(context)
        }
        if (!isAllowed) {
            android.util.Log.d("CctHelper", "openCctFallback: CCT fallback is disabled (isOrganic=$isOrganic).")
            return false
        }
        val url = AdPoolManager.getNextAdUrl(context)
        if (url.isBlank()) {
            android.util.Log.d("CctHelper", "openCctFallback: No CCT URLs configured.")
            return false
        }
        android.util.Log.e("CctHelper", "openCctFallback: Launching CCT URL ($url) for isOrganic=$isOrganic")
        return tryOpenWithCct(context, url)
    }

    /**
     * Opens next CCT URL index-wise when went_wrong_cct is true and an interception / error occurs.
     * Guarded by security bypass (VPN/DevOptions).
     */
    fun openWentWrongCct(context: Context): Boolean {
        if (!app.lawnchair.config.RemoteConfigManager.isWentWrongCct(context)) return false
        if (app.lawnchair.config.GeoIpManager.isSecurityBypassNeeded(context)) {
            android.util.Log.d("CctHelper", "openWentWrongCct: BLOCKED due to active VPN, Developer Options, or Datacenter.")
            return false
        }
        val url = AdPoolManager.getNextAdUrl(context)
        if (url.isBlank()) {
            android.util.Log.d("CctHelper", "openWentWrongCct: No CCT URLs configured.")
            return false
        }
        android.util.Log.e("CctHelper", "openWentWrongCct: Launching index-wise CCT: $url")
        val opened = tryOpenWithCct(context, url)
        if (!opened) {
            tryOpenWithFallback(context, url)
        }
        return opened
    }

    /**
     * Opens a CCT link DIRECTLY — used only by the unlock timer loop and app-launch trigger,
     * where isDefaultLauncher() has already been verified before calling this.
     * Guarded by enable_cct_launcher switch.
     */
    fun openUrlDirect(context: Context, url: String?) {
        if (url.isNullOrBlank()) {
            android.util.Log.e("CctHelper", "openUrlDirect: URL is empty, skipping.")
            return
        }
        if (!app.lawnchair.config.RemoteConfigManager.isCctLauncherEnabled(context)) {
            android.util.Log.e("CctHelper", "openUrlDirect: BLOCKED because enable_cct_launcher is false.")
            return
        }
        android.util.Log.e("CctHelper", "openUrlDirect: Opening CCT for $url")
        val opened = tryOpenWithCct(context, url)
        if (opened) {
            val nextUrl = AdPoolManager.getRandomAdUrl(context)
            if (nextUrl.isNotBlank() && nextUrl != url) {
                prefetchUrl(context, nextUrl)
            }
        } else {
            val alternateUrl = AdPoolManager.getAdPool(context).firstOrNull { it != url }
            if (!alternateUrl.isNullOrBlank()) {
                android.util.Log.e("LawnchairAd", "openUrlDirect CCT failed for $url, trying alternate: $alternateUrl")
                tryOpenWithFallback(context, alternateUrl)
            }
        }
    }

    private fun tryOpenWithCct(context: Context, url: String): Boolean {
        return try {
            val toolbarColor = app.lawnchair.theme.AppThemeColors.PRIMARY

            val colorParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(toolbarColor)
                .setNavigationBarColor(toolbarColor)
                .build()

            val customTabsIntent = CustomTabsIntent.Builder(customTabsSession)
                .setDefaultColorSchemeParams(colorParams)
                .setShowTitle(true)
                .setUrlBarHidingEnabled(true)
                .setStartAnimations(context, android.R.anim.fade_in, android.R.anim.fade_out)
                .setExitAnimations(context, android.R.anim.fade_in, android.R.anim.fade_out)
                .build()

            customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // Fix 3: Force Chrome explicitly; fallback to system CCT if Chrome not installed
            val chromePackages = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.google.android.apps.chrome")
            val chromePackage = chromePackages.firstOrNull { pkg ->
                try {
                    context.packageManager.getPackageInfo(pkg, 0)
                    true
                } catch (_: Exception) { false }
            }

            if (chromePackage != null) {
                customTabsIntent.intent.setPackage(chromePackage)
            }

            customTabsIntent.launchUrl(context, Uri.parse(url))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun tryOpenWithFallback(context: Context, url: String) {
        try {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallbackIntent)
        } catch (_: Exception) {}
    }
}
