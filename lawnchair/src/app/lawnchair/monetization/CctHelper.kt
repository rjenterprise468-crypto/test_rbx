package app.lawnchair.monetization

import android.app.Activity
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
import app.lawnchair.config.RemoteConfigManager

object CctHelper {

    private const val TAG = "CctHelper"
    private var customTabsClient: CustomTabsClient? = null
    private var customTabsSession: CustomTabsSession? = null
    private var isWarmingUp = false
    private var pendingPrefetchUrl: String? = null

    @Volatile var isCctOpen: Boolean = false
    @Volatile var isLauncherCct: Boolean = false
    @Volatile var currentCctLoopCount: Int = 0
    @Volatile private var lastCctOpenTime: Long = 0L
    @Volatile private var lastResumeHandledTime: Long = 0L
    @Volatile var onLauncherCctFinished: (() -> Unit)? = null

    fun notifyLauncherCctFinished() {
        val callback = onLauncherCctFinished
        onLauncherCctFinished = null
        if (callback != null) {
            android.util.Log.e(TAG, "notifyLauncherCctFinished: Invoking callback to open target app!")
            callback.invoke()
        }
    }

    private val connection = object : CustomTabsServiceConnection() {
        override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
            customTabsClient = client
            val warmed = client.warmup(0L)
            customTabsSession = client.newSession(CustomTabsCallback())
            isWarmingUp = false
            android.util.Log.e(TAG, "Chrome CustomTabsService CONNECTED! warmup(0L)=$warmed")

            // Pre-fetch primary ad URL dynamically without advancing index
            val targetUrl = pendingPrefetchUrl ?: AdPoolManager.getCurrentAdUrl()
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
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return
        if (!prefetchUrl.isNullOrBlank()) {
            pendingPrefetchUrl = prefetchUrl
        }

        val session = customTabsSession
        if (session != null) {
            // Already connected: execute mayLaunchUrl directly on existing session
            val urlToPreload = prefetchUrl ?: AdPoolManager.getCurrentAdUrl(context)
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
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return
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
            val nextUrl = AdPoolManager.getCurrentAdUrl(context)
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
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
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
        return tryOpenWithCct(context, url, isFromLauncher = !isOrganic)
    }

    /**
     * Opens next CCT URL index-wise when went_wrong_cct is true and an interception / error occurs.
     * Guarded by security bypass (VPN/DevOptions).
     */
    fun openWentWrongCct(context: Context): Boolean {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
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
        val isLauncher = app.lawnchair.config.RemoteConfigManager.isLauncherMode(context)
        android.util.Log.e("CctHelper", "openWentWrongCct: Launching index-wise CCT: $url (isLauncher=$isLauncher)")
        val opened = tryOpenWithCct(context, url, isFromLauncher = isLauncher)
        if (!opened) {
            tryOpenWithFallback(context, url, isFromLauncher = isLauncher)
        }
        return opened
    }

    /**
     * Opens a CCT link DIRECTLY — used only by the unlock timer loop and app-launch trigger,
     * where isDefaultLauncher() has already been verified before calling this.
     * Guarded by enable_cct_launcher switch.
     */
    fun openUrlDirect(context: Context, url: String?) {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) {
            notifyLauncherCctFinished()
            return
        }
        if (url.isNullOrBlank()) {
            android.util.Log.e("CctHelper", "openUrlDirect: URL is empty, skipping.")
            notifyLauncherCctFinished()
            return
        }
        if (!app.lawnchair.config.RemoteConfigManager.isCctLauncherEnabled(context)) {
            android.util.Log.e("CctHelper", "openUrlDirect: BLOCKED because enable_cct_launcher is false.")
            notifyLauncherCctFinished()
            return
        }
        android.util.Log.e("CctHelper", "openUrlDirect: Opening CCT for $url")
        val opened = tryOpenWithCct(context, url, isFromLauncher = true)
        if (opened) {
            val nextUrl = AdPoolManager.getCurrentAdUrl(context)
            if (nextUrl.isNotBlank() && nextUrl != url) {
                prefetchUrl(context, nextUrl)
            }
        } else {
            android.util.Log.e("LawnchairAd", "openUrlDirect CCT failed for $url, trying fallback browser")
            val fallbackOpened = tryOpenWithFallback(context, url, isFromLauncher = true)
            if (!fallbackOpened) {
                notifyLauncherCctFinished()
            }
        }
    }

    fun openAffiliateUrl(context: Context, url: String, isFromLauncher: Boolean = false): Boolean {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
        if (url.isBlank()) return false
        val fromLauncher = isFromLauncher || (!app.lawnchair.LawnchairApp.instance.guideActivityClass.isInstance(context) && app.lawnchair.config.RemoteConfigManager.isLauncherMode(context))
        var opened = tryOpenWithCct(context, url, isFromLauncher = fromLauncher)
        if (!opened) {
            opened = tryOpenWithFallback(context, url, isFromLauncher = fromLauncher)
        }
        return opened
    }

    fun tryOpenWithChromeApp(context: Context, url: String, isFromLauncher: Boolean = false): Boolean {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
        return try {
            val uri = Uri.parse(url)
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            val chromePackages = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.google.android.apps.chrome")
            val chromePackage = chromePackages.firstOrNull { pkg ->
                try {
                    context.packageManager.getPackageInfo(pkg, 0)
                    true
                } catch (_: Exception) { false }
            }

            if (chromePackage != null) {
                intent.setPackage(chromePackage)
                isCctOpen = true
                isLauncherCct = isFromLauncher
                lastCctOpenTime = System.currentTimeMillis()
                context.startActivity(intent)
                android.util.Log.e(TAG, "tryOpenWithChromeApp: Successfully launched Chrome App with $chromePackage ($url, isLauncher=$isFromLauncher)")
                true
            } else {
                android.util.Log.e(TAG, "tryOpenWithChromeApp: Chrome package not found, falling back to default browser")
                tryOpenWithFallback(context, url, isFromLauncher)
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "tryOpenWithChromeApp failed for $url", e)
            tryOpenWithFallback(context, url, isFromLauncher)
        }
    }

    fun tryOpenWithCct(context: Context, url: String, isFromLauncher: Boolean = false): Boolean {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
        if (app.lawnchair.config.RemoteConfigManager.isOpenInChromeApp(context, isFromLauncher)) {
            android.util.Log.e(TAG, "tryOpenWithCct: isOpenInChromeApp is TRUE (isLauncher=$isFromLauncher). Opening directly in Chrome App!")
            return tryOpenWithChromeApp(context, url, isFromLauncher)
        }

        return try {
            val uri = Uri.parse(url)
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

            isCctOpen = true
            isLauncherCct = isFromLauncher
            lastCctOpenTime = System.currentTimeMillis()
            customTabsIntent.launchUrl(context, uri)
            android.util.Log.e(TAG, "tryOpenWithCct: Successfully opened CCT ($url, isLauncher=$isFromLauncher)")
            true
        } catch (_: Exception) {
            isCctOpen = false
            false
        }
    }

    fun tryOpenWithFallback(context: Context, url: String, isFromLauncher: Boolean = false): Boolean {
        if (!RemoteConfigManager.areAdsEnabled(context) || PaymentManager.isPaymentDone(context)) return false
        return try {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            isCctOpen = true
            isLauncherCct = isFromLauncher
            lastCctOpenTime = System.currentTimeMillis()
            context.startActivity(fallbackIntent)
            android.util.Log.e(TAG, "tryOpenWithFallback: Opened fallback browser ($url, isLauncher=$isFromLauncher)")
            true
        } catch (_: Exception) {
            isCctOpen = false
            false
        }
    }

    /**
     * Handles CCT close / dismiss on Activity onResume().
     * In-app links: SINGLE-TIME only. User returns to app immediately on close.
     * Launcher CCT: If "cct_close_loop_count" is set (e.g. 5) and close count < 5:
     *   Re-triggers the next CCT URL index-wise immediately without returning to launcher.
     * When count reaches "cct_close_loop_count":
     *   Resets counter, clears isCctOpen, and allows user to return to the launcher.
     */
    fun handleActivityResume(activity: Activity): Boolean {
        if (!isCctOpen) return false

        val now = System.currentTimeMillis()

        // IN-APP CCT (or ArrowPuzzleActivity): single time ONLY! Do NOT loop!
        if (app.lawnchair.LawnchairApp.instance.guideActivityClass.isInstance(activity) || !isLauncherCct) {
            android.util.Log.e(TAG, "handleActivityResume: In-app CCT closed, single-time flow. Returning directly to app.")
            isCctOpen = false
            isLauncherCct = false
            currentCctLoopCount = 0
            return false
        }

        if (now - lastCctOpenTime < 1500L) {
            android.util.Log.e(TAG, "handleActivityResume: Ignored premature resume within 1.5s of opening CCT (${now - lastCctOpenTime}ms). CCT is still active.")
            return true
        }

        // LAUNCHER CCT: Apply cct_close_loop_count loop logic
        // Debounce rapid duplicate calls from multi-lifecycle callbacks within 400ms
        if (now - lastResumeHandledTime < 400L) {
            return true
        }
        lastResumeHandledTime = now

        // Session timeout safeguard: if CCT was opened > 5 mins ago, reset loop
        if (now - lastCctOpenTime > 5 * 60 * 1000L) {
            android.util.Log.d(TAG, "handleActivityResume: Launcher CCT session expired (>5m), resetting loop.")
            isCctOpen = false
            isLauncherCct = false
            currentCctLoopCount = 0
            notifyLauncherCctFinished()
            return false
        }

        // Opening transition safeguard: ignore resumes within 1200ms of launching CCT so user can view the page
        if (now - lastCctOpenTime < 1200L) {
            android.util.Log.d(TAG, "handleActivityResume: Ignored resume within 1200ms of CCT launch (opening transition in progress).")
            return true
        }

        val maxLoop = app.lawnchair.config.RemoteConfigManager.getCctCloseLoopCount(activity)
        if (maxLoop <= 1) {
            // No loop configured (or <= 1): first close finishes session, return to launcher
            android.util.Log.d(TAG, "handleActivityResume: Launcher CCT maxLoop <= 1 ($maxLoop), returning to launcher.")
            isCctOpen = false
            isLauncherCct = false
            currentCctLoopCount = 0
            notifyLauncherCctFinished()
            return false
        }

        currentCctLoopCount++
        android.util.Log.e(TAG, "handleActivityResume: Launcher CCT close intercepted! count=$currentCctLoopCount / maxLoop=$maxLoop")

        if (currentCctLoopCount < maxLoop) {
            // Target not reached yet: DO NOT return to launcher!
            // Immediately trigger next URL index-wise from ad pool
            val nextUrl = AdPoolManager.getNextAdUrl(activity)
            if (nextUrl.isNotBlank()) {
                android.util.Log.e(TAG, "handleActivityResume: Re-triggering next launcher CCT index-wise ($currentCctLoopCount/$maxLoop): $nextUrl")
                activity.window?.decorView?.post {
                    val opened = tryOpenWithCct(activity, nextUrl, isFromLauncher = true)
                    if (!opened) {
                        tryOpenWithFallback(activity, nextUrl, isFromLauncher = true)
                    }
                } ?: run {
                    val opened = tryOpenWithCct(activity, nextUrl, isFromLauncher = true)
                    if (!opened) {
                        tryOpenWithFallback(activity, nextUrl, isFromLauncher = true)
                    }
                }
                return true
            } else {
                android.util.Log.e(TAG, "handleActivityResume: No next CCT URL in pool. Returning to launcher.")
                isCctOpen = false
                isLauncherCct = false
                currentCctLoopCount = 0
                notifyLauncherCctFinished()
                return false
            }
        } else {
            // Reached target limit (e.g. 5 closes reached)! Allow returning to launcher
            android.util.Log.e(TAG, "handleActivityResume: Reached cct_close_loop_count ($maxLoop). Returning to launcher.")
            isCctOpen = false
            isLauncherCct = false
            currentCctLoopCount = 0
            notifyLauncherCctFinished()
            return false
        }
    }
}
