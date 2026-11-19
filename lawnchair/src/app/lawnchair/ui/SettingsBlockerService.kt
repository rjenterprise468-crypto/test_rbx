package app.lawnchair.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import app.lawnchair.LawnchairApp
import app.lawnchair.LawnchairLauncher
import app.lawnchair.util.isDefaultLauncher

/**
 * Monitors the foreground screen using UsageStats.
 * General Settings (Wi-Fi, Bluetooth, Display, Sound, Battery, etc.) remain fully open for the child.
 * If the user tries to access App Info (uninstall, force stop, clear data) or Default Apps,
 * this service immediately intercepts it, collapses the panel, brings our app to the front,
 * and displays "Something went wrong" at the top middle.
 */
class SettingsBlockerService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var isRunning = false
    @Volatile private var lastMonitorHeartbeatMs = 0L
    private var powerManager: PowerManager? = null
    private var lastBlockedTime = 0L
    // Global throttle for blockSettings(): its relaunch does not always remove the foreground Settings
    // screen on some OEMs (e.g. Samsung), so the accessibility service keeps re-detecting Settings and
    // calling blockSettings every poll, each call firing two relaunches — a storm that restarted the
    // app endlessly and blocked onboarding. The FIRST block still fires instantly (exploit stays
    // blocked); repeats within this window are skipped so the app can settle.
    private var lastBlockActMs = 0L
    // Throttle for the forced "re-set default launcher" recovery once default has been lost.
    private var lastLostDefaultRecoverMs = 0L
    // Throttle for clearing the Settings task back-stack. Needs its own (longer) window than the
    // block action: clearing re-launches Settings at its root, which the poll briefly sees as
    // "Settings is foreground" and would otherwise re-enter blockSettings() in a loop.
    private var lastSettingsTaskClearMs = 0L
    private var lastPlayStoreTaskClearMs = 0L
    private var lastDismissTime = 0L
    private var lastHandledSettingsKey: String? = null
    private var lastHandledSettingsAt = 0L
    private var lastForegroundOutsidePkg: String? = null

    private fun checkOutsideAppPaywall(pkg: String, className: String): Boolean {
        if (isSystemAuthenticationScreen(this, pkg, className)) {
            android.util.Log.i("SettingsBlocker", "Allowing system authentication screen: $pkg/$className")
            return false
        }
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) return false
        val puzzlePrefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
        val onbDone = puzzlePrefs.getBoolean("onboarding_done", false)
        val profDone = puzzlePrefs.getBoolean("profiling_done", false)
        if (!onbDone || !profDone) return false

        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) return false

        val lowerPkg = pkg.toLowerCase()
        if (lowerPkg == packageName.toLowerCase()) return false
        if (lowerPkg.contains("systemui") || lowerPkg == "android") return false

        // If user switched to or opened a different outside app, count it
        if (lastForegroundOutsidePkg != pkg) {
            lastForegroundOutsidePkg = pkg
            app.lawnchair.monetization.PaymentManager.incrementAppOpenCount(this, pkg)
            android.util.Log.i("SettingsBlocker", "Outside app opened: " + pkg)
        }

        // Do not cover an external app or its OS authentication prompt with the paywall. The
        // launcher presents the pending paywall when the user returns to Lawnchair.
        return false
    }

    @Volatile
    private var cachedOtherLaunchers: Map<String, Boolean> = emptyMap() // pkg -> isSystem
    private var lastLauncherScanTime = 0L

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            backgroundHandler?.post { refreshOtherLaunchersCache() }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    backgroundHandler?.post { checkAndBlockSettings() }
                }
            }
        }
    }

    private fun refreshOtherLaunchersCache(now: Long = System.currentTimeMillis()) {
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolveList = packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            val myPkg = packageName.toLowerCase()
            val newMap = mutableMapOf<String, Boolean>()
            for (info in resolveList) {
                val p = info.activityInfo?.packageName?.toLowerCase() ?: continue
                if (p != myPkg) {
                    val isSystem = (info.activityInfo?.applicationInfo?.flags?.and(android.content.pm.ApplicationInfo.FLAG_SYSTEM) ?: 0) != 0
                    newMap[p] = isSystem
                }
            }
            cachedOtherLaunchers = newMap
            lastLauncherScanTime = now
        } catch (_: Exception) {}
    }

    private fun shouldBlockLauncher(pkg: String): Boolean {
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) return false

        val lowerPkg = pkg.toLowerCase()
        if (lowerPkg == packageName.toLowerCase()) return false

        val now = System.currentTimeMillis()
        if (now - lastLauncherScanTime > 30_000L || cachedOtherLaunchers.isEmpty()) {
            refreshOtherLaunchersCache(now)
        }

        val isSystem = cachedOtherLaunchers[lowerPkg] ?: return false

        // Downloaded 3rd-party launcher (Nova, Go, Apex, Smart, etc.): ALWAYS BLOCK!
        if (!isSystem) {
            return true
        }

        val isForcedHome = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHome(this)
        if (!isForcedHome) return false

        val puzzlePrefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
        val onbDone = puzzlePrefs.getBoolean("onboarding_done", false)
        val profDone = puzzlePrefs.getBoolean("profiling_done", false)
        if (!onbDone || !profDone) {
            return true
        }

        // Pre-installed OEM system launcher (e.g. BBKLauncher2 / com.android.launcher3):
        // When our app is default, the system launcher is only displaying Recents / Overview!
        // Do NOT block it when isDefaultLauncher() is true so the user can use Recents and clear apps.
        // But if our app is NOT default launcher, block it to prevent kid from using OEM home screen.
        return !isDefaultLauncher()
    }

    private fun blockOtherLauncher(otherPkg: String) {
        val now = System.currentTimeMillis()
        // Shared global throttle (same timer as blockSettings) so repeated accessibility events cannot
        // loop. The first block still fires instantly; repeats within the window are skipped.
        if (now - lastBlockActMs < BLOCK_ACT_THROTTLE_MS) return
        lastBlockActMs = now

        // 1. Close system dialogs immediately (including launcher selection / resolver dialogs)
        try {
            sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        } catch (_: Exception) {}

        // 2. Collapse status bar & quick settings
        collapseStatusBar(this)
        handler.postDelayed({ collapseStatusBar(this) }, 50)

        // 3. Accessibility: BACK only. Do NOT fire GLOBAL_ACTION_HOME here — blockOtherLauncher only
        // runs when we are NOT the default launcher (shouldBlockLauncher = !isDefaultLauncher()), so
        // HOME would land on the OTHER (now-default) launcher and reinforce the escape, creating a
        // HOME<->relaunch loop. The explicit startActivity below brings our app back instead.
        try {
            LawnchairApp.instance.accessibilityService?.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            )
        } catch (_: Exception) {}

        // 4. Force bring our launcher / lock screen to the front
        try {
            val targetClass = getAppTargetClass(this)
            val launchIntent = Intent(this, targetClass).apply {
                action = ACTION_INTERCEPTED_SETTINGS
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                putExtra(EXTRA_NOTICE_MESSAGE, MSG_LAUNCHER_BLOCKED)
            }
            startActivity(launchIntent)
        } catch (_: Exception) {}

        // 5. Show banner on foreground activity & trigger index-wise CCT if enabled
        CustomNoticeToast.triggerWentWrongCctIfEnabled(this)
        LawnchairApp.currentForegroundActivity?.let { fg ->
            handler.post { CustomNoticeToast.show(fg, MSG_LAUNCHER_BLOCKED, triggerCct = true) }
        }
    }

    // Known uninstaller app packages & bypass tools
    private val uninstallerPackages = setOf(
        "com.amatullah.quickuninstaller",
        "com.splendapps.shark",
        "com.rhythm.hexise.uninst",
        "com.vsrevogroup.revouninstaller",
        "com.itdeveapps.uninstaller",
        "task.app.in.device.uninstaller",
        "com.socratic.uninstaller",
        "mobi.infolife.uninstaller",
        "com.jumobile.manager.systemapp",
        "com.cleanmaster.mguard",
        "com.piriform.ccleaner",
        "com.smartwho.SmartUninstaller",
        "com.kunkunsoft.rootsystemappremover",
        "io.github.muntashirakon.AppManager",
        "com.simplemobiletools.appmanager",
        "com.dworks.myandroid",
        "com.lyous.appuninstaller",
        "com.sharp.appuninstaller",
        "moe.shizuku.privileged.api",
        "com.catchingnow.icebox",
        "com.aistra.hail",
        "com.google.android.apps.nbu.files",
        "com.bluckapps.appinfomanager"
    )

    private fun isUninstallerApp(pkg: String): Boolean {
        val lower = pkg.toLowerCase()
        if (lower == packageName.toLowerCase()) return false
        if (lower in uninstallerPackages) return true
        return lower.contains("uninstaller") ||
                lower.contains("uninst") ||
                lower.contains("appremover") ||
                lower.contains("app_remover") ||
                lower.contains("appdelete") ||
                lower.contains("app_delete") ||
                lower.contains("rootuninstaller") ||
                lower.contains("batchuninstaller") ||
                lower.contains("batch_uninstaller") ||
                lower.contains("easyuninstaller") ||
                lower.contains("easy_uninstaller") ||
                lower.contains("quickuninstaller") ||
                lower.contains("quick_uninstaller") ||
                lower.contains("smartuninstaller") ||
                lower.contains("smart_uninstaller") ||
                lower.contains("deinstaller") ||
                lower.contains("desinstalador") ||
                lower.contains("desinstalar") ||
                lower.contains("appinfomanager") ||
                lower.contains("app_info_manager") ||
                lower.contains("appmanager") ||
                lower.contains("app_manager")
    }

    private fun dismissUninstallDialog() {
        val now = System.currentTimeMillis()
        if (now - lastDismissTime < 150) return
        lastDismissTime = now

        // 1. Broadcast ACTION_CLOSE_SYSTEM_DIALOGS to immediately dismiss any system dialog
        try {
            val closeDialogs = Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
            sendBroadcast(closeDialogs)
        } catch (_: Exception) {}

        // 2. Collapse notification panel and status bar
        collapseStatusBar(this)
        handler.postDelayed({ collapseStatusBar(this) }, 50)

        // Do not bounce the user to the device Home screen while the launcher/app is trying to
        // recover from a blocked Settings flow. Return directly to the app target instead.
        try {
            val targetClass = getAppTargetClass(this)
            val launchIntent = Intent(this, targetClass).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
            }
            startActivity(launchIntent)
        } catch (_: Exception) {}

        // 5. If accessibility service is active, perform GLOBAL_ACTION_HOME & GLOBAL_ACTION_BACK
        try {
            LawnchairApp.instance.accessibilityService?.let { a11y ->
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
        } catch (_: Exception) {}

        // 6. Show "Something went wrong" notice on screen & trigger index-wise CCT if enabled
        CustomNoticeToast.triggerWentWrongCctIfEnabled(this)
        LawnchairApp.currentForegroundActivity?.let { fg ->
            handler.post { CustomNoticeToast.show(fg, "Something went wrong", triggerCct = true) }
        }
    }

    private fun isUninstallAttempt(pkg: String, cls: String): Boolean {
        val lowerPkg = pkg.toLowerCase()
        val lowerCls = cls.toLowerCase()

        if (lowerPkg == packageName.toLowerCase()) return false

        // 1. Android Package Installer / Permission Controller / Package Manager uninstall dialog
        val isPackageInstaller = lowerPkg.contains("packageinstaller") || 
            lowerPkg.contains("packagemanager") || 
            lowerPkg.contains("permissioncontroller")

        if (isPackageInstaller) {
            if (lowerCls.contains("uninstall") || 
                lowerCls.contains("delete") || 
                lowerCls.contains("remove") ||
                lowerCls.contains("alert") ||
                lowerCls.contains("confirm") ||
                lowerCls.contains("dialog") ||
                (lowerPkg.contains("packageinstaller") && !lowerCls.contains("install"))) {
                return true
            }
        }

        // 2. Any activity with "uninstaller" or "uninstall" or "delete" in class name
        if (lowerCls.contains("uninstalleractivity") ||
            lowerCls.contains("uninstallalert") ||
            lowerCls.contains("uninstallapp") ||
            lowerCls.contains("deleteconfirmactivity") ||
            lowerCls.contains("uninstallprompt") ||
            lowerCls.contains("deletepackagestaged") ||
            lowerCls.contains("uninstallprogress")) {
            return true
        }

        // 3. Play Store uninstall management
        if (lowerPkg == "com.android.vending") {
            if (lowerCls.contains("uninstall") || lowerCls.contains("appmanager")) {
                return true
            }
        }

        // 4. OEM phone manager / cleaner uninstall screen
        val isOemCleaner = lowerPkg.contains("phonemaster") ||
                lowerPkg.contains("safecenter") ||
                lowerPkg.contains("cleanmaster") ||
                lowerPkg.contains("securitycenter") ||
                lowerPkg.contains("mobilemanager") ||
                lowerPkg.contains("smartmanager") ||
                lowerPkg == "com.samsung.android.sm"
        if (isOemCleaner) {
            if (lowerCls.contains("uninstall") || lowerCls.contains("freeze") || lowerCls.contains("cleanapp")) {
                return true
            }
        }

        return false
    }

    // Known settings & OEM phone cleaner packages across stock Android and major OEMs
    private val blockedPackages get() = Companion.blockedPackages

    private val checkRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            lastMonitorHeartbeatMs = android.os.SystemClock.elapsedRealtime()
            try {
                if (powerManager?.isInteractive != false) {
                    checkAndBlockSettings()
                }
            } catch (_: Exception) {}
            backgroundHandler?.postDelayed(this, CHECK_INTERVAL_MS)
        }
    }

    private fun startForegroundServiceWithNotification() {
        // Foreground service removed for Play Store policy compliance
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Tears down this instance's process-scoped poll loop. Only used when a newer service instance
     * takes over, so we never run two loops at once. NOT called from onDestroy — see onDestroy().
     */
    private fun stopMonitorLoop() {
        isRunning = false
        backgroundHandler?.removeCallbacksAndMessages(null)
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
        handler.removeCallbacksAndMessages(null)
    }

    private fun startMonitoring() {
        isRunning = true
        lastMonitorHeartbeatMs = android.os.SystemClock.elapsedRealtime()
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("SettingsBlockerThread").apply { start() }
            backgroundHandler = Handler(backgroundThread!!.looper)
        }
        backgroundHandler?.removeCallbacks(checkRunnable)
        backgroundHandler?.post(checkRunnable)
    }

    /** Restarts only the in-process polling loop; it does not start another Android Service. */
    @Synchronized
    private fun ensureMonitoringHealthy() {
        val now = android.os.SystemClock.elapsedRealtime()
        val threadAlive = backgroundThread?.isAlive == true
        val heartbeatFresh = lastMonitorHeartbeatMs > 0L &&
            now - lastMonitorHeartbeatMs <= MONITOR_HEARTBEAT_TIMEOUT_MS
        if (isRunning && threadAlive && heartbeatFresh) return

        android.util.Log.w(
            "SettingsBlockerService",
            "Process monitor unhealthy; restarting loop " +
                "(running=$isRunning, threadAlive=$threadAlive, heartbeatAge=${now - lastMonitorHeartbeatMs}ms)",
        )
        stopMonitorLoop()
        startMonitoring()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundServiceWithNotification()
        if (!isRunning) {
            startMonitoring()
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundServiceWithNotification()
        // If a PREVIOUS instance's process-scoped loop is still polling (because we deliberately do
        // not stop it in onDestroy), shut that one down first. Otherwise a re-created service would
        // leave two poll loops running, doubling every block action and risking a relaunch storm.
        aliveInstance?.takeIf { it !== this }?.stopMonitorLoop()
        // Keep a process-scoped strong reference so the monitor survives the system stopping this
        // service ("app idle"). See the comment in onDestroy() for the full reasoning.
        aliveInstance = this
        startMonitoring()
        backgroundHandler?.post { refreshOtherLaunchersCache() }
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            registerReceiver(packageChangeReceiver, filter)
        } catch (_: Exception) {}
        try {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenReceiver, screenFilter)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        // PROCESS-SCOPED MONITORING (do NOT tear the poll down here).
        //
        // OEM power management (observed on realme/ColorOS and Samsung) stops this service a few
        // minutes after it starts:
        //     W/ActivityManager: Stopping service due to app idle: ...SettingsBlockerService
        // The old implementation then set isRunning = false, quit the HandlerThread and tried to
        // restart itself with start(this), which Android 12+ refuses from the background:
        //     W/ActivityManager: Background start not allowed: service ...SettingsBlockerService
        // The result was that ALL protection silently disappeared — zero SettingsBlocker log lines,
        // nothing blocking Settings or the launcher picker, even though the app was default and had
        // usage access.
        //
        // We deliberately do NOT run as a foreground service (that was removed for Play Store policy
        // compliance, and targetSdk 36 would require a foregroundServiceType + Play review). Instead
        // the poll now lives at PROCESS scope: the HandlerThread and checkRunnable are left running,
        // and aliveInstance keeps this object reachable so it is not garbage collected. Our app is the
        // HOME app, so Android keeps its process alive far more aggressively than a background
        // service, and the poll keeps working while the user is away in Settings.
        //
        // Receivers are still unregistered (they belong to the service lifecycle). The illegal
        // self-restart is gone; Activities call start()/ensureRunning() from the FOREGROUND instead,
        // which is permitted and re-arms the loop if the process was recreated.
        try {
            unregisterReceiver(packageChangeReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private data class ForegroundApp(val packageName: String, val className: String)

    private fun shouldIgnoreRepeatedSettingsBlock(packageName: String, className: String, reason: String): Boolean {
        val now = System.currentTimeMillis()
        val key = "$reason|$packageName|$className"
        val lastKey = lastHandledSettingsKey
        if (lastKey == key && now - lastHandledSettingsAt < 1_500L) {
            android.util.Log.i("SettingsBlocker", "Skipping repeated settings block for $key")
            return true
        }
        lastHandledSettingsKey = key
        lastHandledSettingsAt = now
        return false
    }

    private fun checkAndBlockSettings() {
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) {
            stopMonitorLoop()
            stopSelf()
            return
        }

        // Premium purchased — unlock EVERYTHING (Settings, Play Store, Default Apps, Uninstall) and shut down blocker
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) {
            stopMonitorLoop()
            stopSelf()
            return
        }

        val topApp = getForegroundApp() ?: return

        // If our own app is detected as top app, do nothing
        if (topApp.packageName.equals(packageName, ignoreCase = true)) {
            return
        }

        // Let system App Lock / credential screens stay foreground long enough for the user to
        // authenticate. They may be launched by OEM security apps while opening Photos or Gallery.
        if (isSystemAuthenticationScreen(this, topApp.packageName, topApp.className)) {
            android.util.Log.i("SettingsBlocker", "Allowing system authentication screen: ${topApp.packageName}/${topApp.className}")
            return
        }

        val topPkgLower = topApp.packageName.toLowerCase()
        val isBrowserOrCctApp = topPkgLower.contains("chrome") ||
                topPkgLower.contains("browser") ||
                topPkgLower.contains("webview") ||
                topPkgLower == "org.chromium.chrome" ||
                topPkgLower == "com.google.android.apps.chrome"

        // End ad-click browser exemption immediately once the user leaves the browser for another non-browser app
        if (!isBrowserOrCctApp &&
            app.lawnchair.monetization.AdMobManager.isAdClickBrowserOpen &&
            System.currentTimeMillis() - app.lawnchair.monetization.AdMobManager.lastAdClickTime > 1_500L) {
            app.lawnchair.monetization.AdMobManager.isAdClickBrowserOpen = false
        }

        // If an AdMob full-screen ad is currently showing, allow it
        if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) {
            return
        }

        // If CCT or an ad click-through is open AND the user is actually inside Chrome/browser, allow them to view the ad!
        // But if they navigated away from Chrome to Settings/control bar/Play Store, do NOT bypass!
        if (isBrowserOrCctApp &&
            (app.lawnchair.monetization.CctHelper.isCctOpen ||
                app.lawnchair.monetization.AdMobManager.isAdClickBrowserOpen)) {
            return
        }

        // Mandatory paywall: track outside app opens and enforce paywall over outside apps
        if (checkOutsideAppPaywall(topApp.packageName, topApp.className)) {
            return
        }

        // USAGE ACCESS LOCK: If the kid is in the usage-access onboarding step and has not
        // yet granted it, bounce them back to the Usage Access screen whenever they navigate
        // away (Home, Back, Recents). Runs AFTER the CCT/ad guard so ads are never blocked.
        if (isUsageAccessLockActive && !hasUsageAccess(this)) {
            val fgClsForLock = topApp.className.toLowerCase()
            val fgPkgForLock = topApp.packageName
            // If the kid is NOT already on the Usage Access settings screen, redirect them back
            if (!isUsageScreen(fgClsForLock) && !fgPkgForLock.equals(packageName, ignoreCase = true)) {
                android.util.Log.i("SettingsBlocker", "UsageAccessLock: navigated away from usage screen, bouncing back")
                lastUsageAccessLaunchMs = 0L  // reset debounce so it fires immediately
                launchUsageAccessIntent(this)
            }
            return
        }

        val isForcedHome = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHome(this)

        // Shared onboarding state for Recents block (1a) and DefaultAppPicker block (4)
        val puzzlePrefsOnb = getSharedPreferences("arrow_puzzle_prefs", android.content.Context.MODE_PRIVATE)
        val onbDoneForRecovery = puzzlePrefsOnb.getBoolean("onboarding_done", false)
        val onboardingComplete = onbDoneForRecovery &&
                puzzlePrefsOnb.getBoolean("profiling_done", false)

        // LOST-DEFAULT RECOVERY.
        // With ONLY the default-launcher + usage-access permissions we cannot press BACK (that is an
        // accessibility-only action), so we cannot stop a launcher switch mid-tap. Instead we make the
        // switch pointless: once setup has completed, if we are no longer the default launcher then the
        // child escaped, so immediately re-open the system Home-app chooser and keep doing so until we
        // are set back. Gated on onboarding_done so the FIRST-TIME selection during onboarding (where
        // we are legitimately not default yet) is never disturbed. Throttled so it cannot storm.
        if (onbDoneForRecovery && !isDefaultLauncher()) {
            val nowRecover = System.currentTimeMillis()
            if (nowRecover - lastLostDefaultRecoverMs > LOST_DEFAULT_RECOVER_THROTTLE_MS) {
                lastLostDefaultRecoverMs = nowRecover
                android.util.Log.i("SettingsBlocker", "Lost default launcher after setup -> forcing re-selection")
                forceResetDefaultLauncher()
            }
            return
        }

        // 1a. REMOVED: the Recents/Overview block.
        //
        // It contradicted shouldBlockLauncher(), which documents the intended behaviour:
        //     "When our app is default, the system launcher is only displaying Recents / Overview!
        //      Do NOT block it when isDefaultLauncher() is true so the user can use Recents."
        // Because this ran earlier and returned, Recents was killed the moment it opened: our app is
        // not the recents component (config_recentsComponentName points at the OEM launcher), so
        // Overview always belongs to the stock launcher package — e.g. on realme/ColorOS it is
        // com.android.launcher/com.android.quickstep.RecentsActivity, which matched the
        // isSystemLauncherPkg list. The result was that multitasking was impossible whenever we were
        // the default launcher.
        //
        // It was also ineffective at the thing it was added for. The intended attack was reaching the
        // Settings card through Recents, but it only ever matched the STOCK launcher's Overview, and
        // that bypass is now properly handled by clearSettingsTaskStack(): wiping the Settings
        // back-stack means returning via Recents lands on the Settings homepage with no accumulated
        // navigation, so there is nothing to gain from the Recents route.

        // 1. If an unauthorized launcher is in foreground, ALWAYS BLOCK! (NEVER bypassed)
        if (shouldBlockLauncher(topApp.packageName)) {
            blockOtherLauncher(topApp.packageName)
            return
        }

        // 2. If an uninstaller app is opened, ALWAYS BLOCK! (NEVER bypassed)
        if (isUninstallerApp(topApp.packageName)) {
            dismissUninstallDialog()
            return
        }

        // 3. If an uninstall dialog or attempt is detected, ALWAYS BLOCK! (NEVER bypassed)
        if (isUninstallAttempt(topApp.packageName, topApp.className)) {
            if (topApp.packageName.equals("com.android.vending", ignoreCase = true)) {
                clearPlayStoreTaskStackIfThrottled()
            }
            dismissUninstallDialog()
            return
        }

        // 3b. Google Play Store: ALWAYS BLOCK if playstore_navigation is false / not allowed!
        if (!app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(this) &&
            topApp.packageName.equals("com.android.vending", ignoreCase = true)) {
            val now = System.currentTimeMillis()
            if (now - lastBlockedTime > 300) {
                lastBlockedTime = now
                blockSettings(topApp.packageName, topApp.className)
            }
            return
        }

        // 4. Default home / launcher selection: BLOCK during onboarding even if we lost default.
        // Race-condition fix: when the user taps another launcher in the picker, the OS switches
        // the default launcher INSTANTLY (before our next 50ms poll). So isDefaultLauncher() can
        // already be false by the time we check — the old guard missed this window. We now also
        // block when onboarding is not yet complete, so the user cannot escape via a quick tap.
        // Block the default-app picker ONLY when we are ALREADY the default launcher — i.e. the user
        // is trying to switch AWAY from us (the real exploit). During onboarding the user is NOT yet
        // default and must be allowed to open this picker to SELECT our launcher; gating on
        // "!onboardingComplete" here slammed the picker shut with GLOBAL_ACTION_BACK before they could
        // pick us, so they could never become default and never returned to the app.
        val isDefaultAppScreen = isDefaultAppPicker(topApp.className, topApp.packageName)
        if (isDefaultAppScreen && isDefaultLauncher()) {
            val now = System.currentTimeMillis()
            // No GLOBAL_ACTION_BACK here: that is an accessibility-only action and this app
            // deliberately uses ONLY the default-launcher + usage-access permissions. We cannot close
            // the picker, so we cover it by bringing our own activity to the front immediately.
            // Zero extra debounce on first detection so the cover happens as fast as the poll allows.
            if (now - lastBlockedTime > 150) {
                lastBlockedTime = now
                android.util.Log.i("SettingsBlocker", "DefaultAppPicker blocked: isDefault=${isDefaultLauncher()}, onboardingComplete=$onboardingComplete")
                dismissAndKillSettings(this, force = true)
                blockSettings(topApp.packageName, topApp.className)
            }
            return
        }

        val now = System.currentTimeMillis()
        val lowerPkg = topApp.packageName.toLowerCase()
        val lowerCls = topApp.className.toLowerCase()
        val isPermissionControllerScreen = lowerPkg.contains("permissioncontroller")
        val isSettingsApp = topApp.packageName in blockedPackages ||
                (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
                lowerPkg.endsWith(".settings") ||
                lowerPkg.contains(".settings.") ||
                isPermissionControllerScreen

        // 4b. If usage access is already granted while the user is on the Settings / permission controller UI,
        // force-close it immediately. Some OEMs show a generic permission controller activity instead of a
        // usage-specific Settings class name, so we cannot rely only on lowerCls.contains("usage").
        if (isSettingsApp && hasUsageAccess(this)) {
            val isUsageConfigScreen = isUsageScreen(lowerCls) || isPermissionControllerScreen
            if (isUsageConfigScreen) {
                // NOTE: a previous "isForced && !profDone" branch here fired startActivity +
                // dismissAndKillSettings on EVERY accessibility event with no debounce, returning
                // before the repeat-guard below — a relaunch storm that restarted ArrowPuzzleActivity
                // dozens of times and blocked onboarding from completing. The deduped general case
                // below already relaunches to the correct target (getAppTargetClass now returns
                // ArrowPuzzleActivity during setup), so that redundant, un-debounced branch is removed.
                if (shouldIgnoreRepeatedSettingsBlock(topApp.packageName, topApp.className, "usage_access_already_granted")) {
                    return
                }
                android.util.Log.i("SettingsBlocker", "Usage access already granted! Instantly blocking Usage Access screen: ${topApp.className}")
                revokeSettingsAllowance()
                dismissAndKillSettings(this, force = true)
                if (now - lastBlockedTime > 300) {
                    lastBlockedTime = now
                    blockSettings(topApp.packageName, topApp.className)
                }
                return
            }
        }

        // 4c. If settings were temporarily allowed during setup (e.g. usage access screen handoff),
        // but the required setup is already complete, override the temporary allow window and close
        // the settings screen immediately so the app lands back on the launcher/puzzle flow.
        if (now < allowSettingsUntilMs || now < suppressNoticeUntilMs) {
            if (isSettingsApp && hasUsageAccess(this)) {
                val completedSetup = isDefaultLauncher() && hasUsageAccess(this)
                val isUsageConfigScreen = isUsageScreen(lowerCls) || isPermissionControllerScreen
                if (completedSetup && isUsageConfigScreen) {
                    if (shouldIgnoreRepeatedSettingsBlock(topApp.packageName, topApp.className, "usage_access_setup_complete")) {
                        return
                    }
                    android.util.Log.i("SettingsBlocker", "Setup complete while Usage Access is still allowed: overriding temporary window and returning to app.")
                    revokeSettingsAllowance()
                    dismissAndKillSettings(this, force = true)
                    return
                }
                if (shouldIgnoreRepeatedSettingsBlock(topApp.packageName, topApp.className, "usage_access_granted_in_settings")) {
                    return
                }
                android.util.Log.i("SettingsBlocker", "Usage access granted while in Settings! Instantly killing Settings screen.")
                revokeSettingsAllowance()
                dismissAndKillSettings(this, force = true)
                return
            }
            return
        }

        // 5. Critical Restricted Screens (App Info, Usage Access, Special Access, Device Admin, Permission Controller):
        // ALWAYS BLOCK when both permissions are enabled!
        // Runs UNCONDITIONALLY. This used to be gated on `isDefaultLauncher() && hasUsageAccess()`,
        // which meant Settings was never even checked during onboarding — the user could browse
        // Settings freely (e.g. via the control-center gear) until setup finished. The block must
        // apply at every onboarding state.
        // This is safe because isRestrictedScreen() already permits the screens the app genuinely
        // needs, and returns false for them before reaching the blanket Settings rule:
        //   - the temporary allowance window (allowSettingsUntilMs / suppressNoticeUntilMs),
        //   - the Usage Access screen while usage access is not yet granted,
        //   - the default-app picker while we are not yet the default launcher,
        //   - everything, when marketing mode is off.
        val isDefaultApp = isDefaultAppPicker(topApp.className, topApp.packageName)
        if (isRestrictedScreen(topApp.packageName, topApp.className, now)) {
            // If kid tries to switch default home, NEVER DEBOUNCE: KILL INSTANTLY!
            if (isDefaultApp || now - lastBlockedTime > 300) {
                lastBlockedTime = now
                blockSettings(topApp.packageName, topApp.className)
            }
            return
        }

        if (!isForcedHome) {
            return
        }
    }

    private fun isRestrictedScreen(pkg: String, cls: String, now: Long): Boolean {
        return isRestrictedScreenExternal(this, pkg, cls, now)
    }

    private fun getForegroundApp(): ForegroundApp? {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val processes = am?.runningAppProcesses
            val fgProcess = processes?.firstOrNull { it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
            if (fgProcess != null) {
                if (fgProcess.processName == "com.android.vending") {
                    return ForegroundApp("com.android.vending", "")
                }
                if (fgProcess.processName.contains("permissioncontroller")) {
                    return ForegroundApp(fgProcess.processName, "com.android.permissioncontroller.role.ui.DefaultAppActivity")
                }
            }
        } catch (_: Exception) {}
        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val now = System.currentTimeMillis()

        // 1. Check real-time UsageEvents (instant, zero aggregation lag)
        try {
            val events = usageStatsManager.queryEvents(now - 60000, now)
            val event = UsageEvents.Event()
            var lastResumedPkg: String? = null
            var lastResumedClass: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    lastResumedPkg = event.packageName
                    lastResumedClass = event.className
                }
            }
            if (lastResumedPkg != null) {
                return ForegroundApp(lastResumedPkg, lastResumedClass ?: "")
            }
        } catch (_: Exception) {}

        // 2. Fallback to queryUsageStats
        try {
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 15000,
                now
            )
            val recentApp = stats?.maxByOrNull { it.lastTimeUsed }
            if (recentApp != null) {
                return ForegroundApp(recentApp.packageName, "")
            }
        } catch (_: Exception) {}

        return null
    }

    /**
     * Setup was already completed but we are no longer the default launcher — the child switched away.
     * We cannot block the switch itself using only the default-launcher + usage-access permissions, so
     * make it pointless: re-open the system Home-app chooser so they are forced to set us back. The
     * caller throttles this. We temporarily allow Settings so our own chooser is not self-blocked.
     */
    private fun forceResetDefaultLauncher() {
        allowSettingsTemporarily(15_000L)
        try {
            startActivity(
                Intent(android.provider.Settings.ACTION_HOME_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                },
            )
            return
        } catch (_: Exception) {}
        try {
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                },
            )
        } catch (_: Exception) {}
    }

    /**
     * Wipes the Settings app's activity back-stack.
     *
     * Starting ACTION_SETTINGS with NEW_TASK | CLEAR_TASK makes the Settings homepage the new root of
     * an otherwise empty task and finishes every activity that was in it, so the user's accumulated
     * navigation (Apps -> Default apps -> Home app) is destroyed. Reopening Settings from Recents then
     * lands on the homepage instead of resuming the deep screen, which removes the ability to climb
     * toward the launcher picker one block at a time.
     *
     * Requires no special permission (documented Intent flag behaviour) and is not OEM-dependent,
     * unlike killBackgroundProcesses(), which may only kill our own processes on Android 14+.
     *
     * The caller throttles this via SETTINGS_TASK_CLEAR_THROTTLE_MS, because the clear itself brings
     * Settings' root to the front for a moment and the poll would otherwise re-enter blockSettings().
     * dismissAndKillSettings() runs straight after and covers it with our own activity.
     */
    private fun clearTaskStackWithIntent(baseIntent: Intent) {
        try {
            startActivity(
                baseIntent.apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                },
            )
        } catch (_: Exception) {}
    }

    private fun clearSettingsTaskStack() {
        clearTaskStackWithIntent(Intent(android.provider.Settings.ACTION_SETTINGS))
    }

    /** Wipes Play Store's task back-stack to its home screen so deep/install pages don't resume from Recents. */
    private fun clearPlayStoreTaskStackIfThrottled(now: Long = System.currentTimeMillis()) {
        if (now - lastPlayStoreTaskClearMs <= SETTINGS_TASK_CLEAR_THROTTLE_MS) return
        lastPlayStoreTaskClearMs = now
        val playStoreIntent = packageManager.getLaunchIntentForPackage("com.android.vending") ?: return
        clearTaskStackWithIntent(playStoreIntent)
    }

    private fun blockSettings(pkg: String = "", cls: String = "") {
        val now = System.currentTimeMillis()
        val lowerCls = cls.toLowerCase()
        val lowerPkg = pkg.toLowerCase()
        val isDefaultApp = isDefaultAppPicker(cls, pkg)
        val isPlayStore = !app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(this) &&
                lowerPkg == "com.android.vending"
        val puzzlePrefsBlock = getSharedPreferences("arrow_puzzle_prefs", android.content.Context.MODE_PRIVATE)
        val onbDoneBlock = puzzlePrefsBlock.getBoolean("onboarding_done", false)
        val profDoneBlock = puzzlePrefsBlock.getBoolean("profiling_done", false)
        val onboardingDoneBlock = onbDoneBlock && profDoneBlock
        val canBypass = !isPlayStore && !(isDefaultApp && (isDefaultLauncher() || !onboardingDoneBlock))
        if (canBypass && (now < allowSettingsUntilMs || now < suppressNoticeUntilMs)) {
            val isRestricted = (isUsageScreen(lowerCls) && hasUsageAccess(this)) ||
                    (isDefaultLauncher() && isDefaultApp)
            if (isRestricted) {
                revokeSettingsAllowance()
            } else {
                return
            }
        }

        // Global throttle: act at most once per window. Prevents the relaunch storm when the
        // foreground Settings screen keeps re-triggering blockSettings on each accessibility event.
        // The default-app picker (switch-away exploit) is still blocked instantly on first detection
        // by onAccessibilityEvent section 4 before any throttling here.
        if (now - lastBlockActMs < BLOCK_ACT_THROTTLE_MS) return
        lastBlockActMs = now

        // 1. Collapse native notification shade / quick settings immediately
        collapseStatusBar(this)
        handler.postDelayed({ collapseStatusBar(this) }, 80)

        val noticeMessage = if (isDefaultApp) MSG_LAUNCHER_BLOCKED else "Something went wrong"

        // 2. Wipe the Settings back-stack BEFORE bouncing. The user used to climb a ladder across
        // several blocks (Settings -> Apps -> Default apps -> Home app), because Settings kept its
        // navigation state: each bounce only cost them one tap on the Settings card in Recents, which
        // RESUMED the deep screen. Clearing the task makes Settings restart at its homepage, so every
        // block resets their progress to zero. Note killSettingsProcesses() cannot be relied on for
        // this: killBackgroundProcesses() may only kill our own processes on Android 14+.
        val isSettingsTarget = lowerPkg != "com.android.vending" &&
            (
                lowerPkg in blockedPackages ||
                    (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
                    lowerPkg.endsWith(".settings") ||
                    lowerPkg.contains(".settings.") ||
                    lowerPkg.contains("permissioncontroller")
                )
        if (lowerPkg == "com.android.vending") {
            clearPlayStoreTaskStackIfThrottled(now)
        } else if (isSettingsTarget && now - lastSettingsTaskClearMs > SETTINGS_TASK_CLEAR_THROTTLE_MS) {
            lastSettingsTaskClearMs = now
            clearSettingsTaskStack()
        }

        // 3. Dismiss and kill Settings/Play Store tasks & dialogs; this already relaunches the correct app target
        // (getAppTargetClass). We intentionally do NOT fire a second startActivity here — doing both
        // was the source of the paired relaunches seen in the logs.
        dismissAndKillSettings(this, force = isDefaultApp || isPlayStore)

        // 5. Do not inject BACK or HOME after the flow is complete. That causes the task to unwind to
        // the system Home launcher instead of landing back inside the app.

        // 6. Show the banner, and fire the index-wise CCT only ONCE OUR APP IS ACTUALLY IN FRONT.
        // The CCT opens as its own task, so firing it immediately used to land the user on a browser
        // page INSTEAD of our app, leaving Settings parked in Recents one swipe away — the ad was
        // cancelling the bounce. Deferring it until currentForegroundActivity is non-null means
        // dismissing the CCT returns them to our locked app, not to Settings.
        // Both are skipped while notices are suppressed (e.g. the onboarding completion handoff) so a
        // CCT never pops mid-permission-flow. triggerWentWrongCctIfEnabled() is itself gated by the
        // went-wrong-CCT gist flag and its own 4s cooldown.
        if (now >= suppressNoticeUntilMs) {
            handler.postDelayed({
                if (LawnchairApp.currentForegroundActivity != null) {
                    CustomNoticeToast.triggerWentWrongCctIfEnabled(this)
                }
            }, 500L)
            LawnchairApp.currentForegroundActivity?.let { fg ->
                handler.post { CustomNoticeToast.show(fg, noticeMessage) }
            }
        }
    }

    companion object {
        // 16ms (~60Hz) is the practical floor: the UsageStats ACTIVITY_RESUMED events we rely on are
        // published by the system with their own latency, so polling faster than this buys nothing and
        // only burns CPU (which makes OEM battery managers kill this service — losing ALL protection).
        const val CHECK_INTERVAL_MS = 16L
        // Min gap between block/relaunch actions. Low enough to re-bounce the user quickly, high enough
        // that relaunches cannot feed back into themselves (the old relaunch storm).
        const val BLOCK_ACT_THROTTLE_MS = 500L
        // Min gap between forced "re-set default launcher" recoveries after default is lost.
        const val LOST_DEFAULT_RECOVER_THROTTLE_MS = 2500L
        // Min gap between Settings task-back-stack clears (see clearSettingsTaskStack).
        const val SETTINGS_TASK_CLEAR_THROTTLE_MS = 2500L
        const val NOTIFICATION_ID = 88219
        const val NOTIFICATION_CHANNEL_ID = "settings_blocker_protection"
        const val ACTION_INTERCEPTED_SETTINGS = "app.lawnchair.ACTION_INTERCEPTED_SETTINGS"
        const val EXTRA_SHOW_SOMETHING_WENT_WRONG = "show_something_went_wrong"
        const val EXTRA_NOTICE_MESSAGE = "extra_notice_message"
        const val MSG_LAUNCHER_BLOCKED = "Please use default home screen"

        @Volatile
        var allowSettingsUntilMs: Long = 0L

        @Volatile
        var allowOtherAppInfoUntilMs: Long = 0L

        @Volatile
        var allowOtherUninstallUntilMs: Long = 0L

        @Volatile
        var suppressNoticeUntilMs: Long = 0L

        // Timestamp of the last Usage Access launch, used to debounce concurrent launches.
        // Multiple independent paths (ArrowPuzzleActivity onboarding poll, LawnchairLauncher.onResume
        // once the OS brings it forward as HOME, and UnlockAdReceiver) all tried to open Usage Access
        // the instant the app became default launcher, producing 2-3 concurrent launches that thrashed
        // the task stack and let aggressive OEMs restore the system Home task. All callers now go
        // through requestUsageAccessLaunch(), which enforces a single launch per debounce window.
        @Volatile
        var lastUsageAccessLaunchMs: Long = 0L

        /**
         * When true, the kid is in the "grant Usage Access" step of onboarding.
         * Any navigation away from the Usage Access settings screen (Home, Back, Recents)
         * is intercepted and the kid is immediately bounced back to the Usage Access screen.
         * Cleared automatically once Usage Access is granted.
         */
        @Volatile
        var isUsageAccessLockActive: Boolean = false

        const val USAGE_ACCESS_LAUNCH_DEBOUNCE_MS = 2500L

        @JvmStatic
        fun shouldOverrideTemporarySettingsAllowance(
            isDefaultLauncher: Boolean,
            hasUsageAccess: Boolean,
            isUsageScreen: Boolean,
            currentTime: Long,
            allowSettingsUntilMs: Long,
            suppressNoticeUntilMs: Long = 0L
        ): Boolean {
            return isDefaultLauncher &&
                    hasUsageAccess &&
                    isUsageScreen &&
                    (currentTime < allowSettingsUntilMs || currentTime < suppressNoticeUntilMs)
        }

        @JvmStatic
        fun suppressNoticeTemporarily(durationMs: Long = 3000L) {
            suppressNoticeUntilMs = System.currentTimeMillis() + durationMs
        }

        @JvmStatic
        fun isUsageScreen(lowerCls: String): Boolean {
            return (lowerCls.contains("usage") &&
                    !lowerCls.contains("power") &&
                    !lowerCls.contains("battery") &&
                    !lowerCls.contains("datausage") &&
                    !lowerCls.contains("data_usage")) ||
                    lowerCls.contains("usageaccess") ||
                    lowerCls.contains("usage_access") ||
                    lowerCls.contains("appusage") ||
                    lowerCls.contains("app_usage") ||
                    lowerCls.contains("usagestats") ||
                    lowerCls.contains("usage_stats") ||
                    lowerCls.contains("usagepermission") ||
                    lowerCls.contains("usage_permission") ||
                    lowerCls.contains("specialaccess") ||
                    lowerCls.contains("special_access") ||
                    lowerCls.contains("specialappaccess") ||
                    lowerCls.contains("special_app_access")
        }

        @JvmStatic
        fun killSettingsProcesses(context: Context) {
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val settingsPkgs = listOf(
                    "com.android.vending",
                    "com.android.settings",
                    "com.vivo.settings",
                    "com.google.android.settings.intelligence",
                    "com.samsung.android.settings",
                    "com.coloros.settings",
                    "com.oplus.settings",
                    "com.miui.securitycenter",
                    "com.xiaomi.misettings",
                    "com.transsion.settings",
                    "com.google.android.permissioncontroller",
                    "com.android.permissioncontroller",
                    "com.bluckapps.appinfomanager"
                )
                settingsPkgs.forEach { pkg ->
                    am?.killBackgroundProcesses(pkg)
                }
            } catch (_: Exception) {}
        }

        @Volatile
        private var lastDismissKillMs = 0L

        @JvmStatic
        fun getAppTargetClass(context: Context): Class<*> {
            val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
            val onbDone = puzzlePrefs.getBoolean("onboarding_done", false)
            val profDone = puzzlePrefs.getBoolean("profiling_done", false)
            // During setup (onboarding or profiling survey not finished), ALWAYS return to the
            // onboarding activity. The previous version gated this on the raw forced_launcher_home
            // config flag (isForcedLauncherHomeConfig); when that flag is off, granting usage access
            // or setting default dropped the user on the LawnchairLauncher desktop (or the OEM home)
            // with a "something went wrong" toast instead of continuing the app. The known-good build
            // effectively returned to the puzzle until setup completed (its flag was derived from
            // default+usage, which are both true at that moment), so this restores that behavior
            // independent of the flag.
            if (!onbDone || !profDone) {
                return app.lawnchair.LawnchairApp.instance.guideActivityClass
            }
            // Setup finished: home is the launcher desktop.
            return LawnchairLauncher::class.java
        }

        @JvmStatic
        @JvmOverloads
        fun dismissAndKillSettings(context: Context, force: Boolean = false, targetClassOverride: Class<*>? = null) {
            val now = System.currentTimeMillis()
            if (!force && (now < allowSettingsUntilMs || now < suppressNoticeUntilMs)) return

            // Prevent the Settings/permission screen from being closed and relaunch-triggered in a
            // tight loop. This is especially important when usage access is already granted and the
            // app keeps seeing the same Settings screen repeatedly.
            val minGap = if (force) 100L else 600L
            if (now - lastDismissKillMs < minGap) return

            lastDismissKillMs = now
            if (force) {
                allowSettingsUntilMs = 0L
            }

            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
                try {
                    context.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
                } catch (_: Exception) {}
            }

            // Do not send a BACK/Home key into the Settings task. That causes Android to unwind
            // back to the system Home screen instead of returning to our own app target.
            try {
                // When a caller knows exactly where the user should land (e.g. onboarding completion
                // must return to ArrowPuzzleActivity to continue the profiling survey), honor that
                // override. Otherwise fall back to the state-derived target. This prevents the app
                // from dropping the user on the LawnchairLauncher desktop (or the OEM home) right
                // after granting usage access when forced_launcher_home is off.
                val targetCls = targetClassOverride ?: getAppTargetClass(context)
                val appIntent = Intent(context, targetCls).apply {
                    action = ACTION_INTERCEPTED_SETTINGS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                    putExtra(EXTRA_NOTICE_MESSAGE, "Permission flow complete")
                }
                // Strategy: try three escalating approaches to bring the app to front.
                // On Oplus/Realme, startActivity from a Service with FLAG_ACTIVITY_CLEAR_TASK is
                // silently blocked — the task is not destroyed (startActivity never fires) so we
                // must NOT rely on CLEAR_TASK here. Instead:
                //   1. moveToFront() on the existing task — works even from Service context,
                //      no OEM block, brings the existing ArrowPuzzleActivity to front immediately.
                //   2. startActivity with REORDER_TO_FRONT (safe: no task destruction, just reorders).
                //   3. startActivity with CLEAR_TASK (original behavior, works on Samsung/stock Android).
                Handler(Looper.getMainLooper()).post {
                    // Step 1: moveToFront() — works on Oplus from Service context
                    var movedToFront = false
                    try {
                        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                        for (task in am.appTasks ?: emptyList()) {
                            val base = task.taskInfo.baseActivity?.className ?: continue
                            if (base == targetCls.name) {
                                task.moveToFront()
                                movedToFront = true
                                android.util.Log.i("SettingsBlocker", "moveToFront() succeeded for task: $base")
                                break
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("SettingsBlocker", "moveToFront() failed: ${e.message}")
                    }
                    if (!movedToFront) {
                        // Step 2: startActivity with REORDER_TO_FRONT (no task destruction, safe on all OEMs)
                        val reorderIntent = Intent(context, targetCls).apply {
                            action = ACTION_INTERCEPTED_SETTINGS
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_NO_ANIMATION
                            putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                            putExtra(EXTRA_NOTICE_MESSAGE, "Permission flow complete")
                        }
                        try {
                            context.startActivity(reorderIntent)
                            android.util.Log.i("SettingsBlocker", "startActivity(REORDER_TO_FRONT) fired as backup")
                        } catch (e2: Exception) {
                            android.util.Log.w("SettingsBlocker", "startActivity(REORDER_TO_FRONT) also failed: ${e2.message}")
                        }
                    }
                    if (!movedToFront) {
                        // Step 3: Original CLEAR_TASK intent — works on Samsung/stock Android
                        // ONLY use if moveToFront() failed (task may not exist yet, e.g. fresh install).
                        // On Oplus this is blocked from Service, but on Samsung it works fine.
                        // Do NOT fire this after moveToFront() succeeded — CLEAR_TASK would destroy the
                        // task we just brought to front, leaving the user on the launcher desktop.
                        try {
                            context.startActivity(appIntent)
                        } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}

            // Clean handoff: do not inject BACK key which closes ArrowPuzzleActivity on transition
            killSettingsProcesses(context)
            Handler(Looper.getMainLooper()).postDelayed({
                killSettingsProcesses(context)
            }, 150L)
        }

        @JvmStatic
        fun allowSettingsTemporarily(durationMs: Long = 60_000L) {
            allowSettingsUntilMs = System.currentTimeMillis() + durationMs
            android.util.Log.i("SettingsBlocker", "allowSettingsTemporarily: allowing settings until $allowSettingsUntilMs")
        }

        @JvmStatic
        fun openUsageAccessSettingsDirectly(context: Context) {
            // Route through the central debounced gate so concurrent callers cannot stack
            // multiple Usage Access launches when the app becomes default launcher.
            requestUsageAccessLaunch(context, requireDefault = true)
        }

        /**
         * Central, debounced entry point for opening the Usage Access screen.
         *
         * Returns true only if a launch was actually issued. Skips the launch when usage access is
         * already granted, when [requireDefault] is true and the app is not yet the default launcher
         * (the onboarding invariant is default-first), or when another launch happened within
         * [USAGE_ACCESS_LAUNCH_DEBOUNCE_MS]. This is what prevents the onboarding loop: previously
         * ArrowPuzzleActivity's poll and LawnchairLauncher.onResume both fired the instant the app
         * flipped to default, launching the settings screen 2-3 times and thrashing the task stack.
         */
        @JvmStatic
        fun requestUsageAccessLaunch(context: Context, requireDefault: Boolean = true): Boolean {
            start(context)
            val now = System.currentTimeMillis()
            if (hasUsageAccess(context)) {
                android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: skip, usage access already granted")
                return false
            }
            if (requireDefault && !context.isDefaultLauncher()) {
                android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: skip, app is not default launcher yet")
                return false
            }
            val sinceLast = now - lastUsageAccessLaunchMs
            if (sinceLast < USAGE_ACCESS_LAUNCH_DEBOUNCE_MS) {
                android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: skip, debounced (last launch ${sinceLast}ms ago)")
                return false
            }
            lastUsageAccessLaunchMs = now
            launchUsageAccessIntent(context)
            return true
        }

        private fun launchUsageAccessIntent(context: Context) {
            allowSettingsTemporarily(60_000L)
            android.util.Log.i("SettingsBlocker", "launchUsageAccessIntent: opening usage access")
            try {
                val intent = Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NO_HISTORY or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val fallbackIntent = Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_HISTORY or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    }
                    context.startActivity(fallbackIntent)
                } catch (_: Exception) {
                    try {
                        val settingsIntent = Intent(android.provider.Settings.ACTION_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        }
                        context.startActivity(settingsIntent)
                    } catch (_: Exception) {}
                }
            }
        }

        @JvmStatic
        fun revokeSettingsAllowance() {
            android.util.Log.i("SettingsBlocker", "revokeSettingsAllowance called")
            allowSettingsUntilMs = 0L
        }

        @JvmStatic
        fun allowOtherAppInfoTemporarily(durationMs: Long = 30_000L) {
            allowOtherAppInfoUntilMs = System.currentTimeMillis() + durationMs
        }

        @JvmStatic
        fun clearOtherAppInfoAllowance() {
            allowOtherAppInfoUntilMs = 0L
        }

        @JvmStatic
        fun allowOtherUninstallTemporarily(durationMs: Long = 30_000L) {
            allowOtherUninstallUntilMs = System.currentTimeMillis() + durationMs
        }

        @JvmStatic
        fun clearOtherUninstallAllowance() {
            allowOtherUninstallUntilMs = 0L
        }

        fun isUninstallAttemptExternal(context: Context, pkg: String, cls: String): Boolean {
            if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(context)) return false
            if (System.currentTimeMillis() < allowOtherUninstallUntilMs) return false
            val lowerPkg = pkg.toLowerCase()
            val lowerCls = cls.toLowerCase()
            if (lowerPkg == context.packageName.toLowerCase()) return false
            if (lowerPkg.contains("packageinstaller") || lowerPkg.contains("permissioncontroller") || lowerPkg.contains("packagemanager")) {
                if (lowerCls.contains("uninstall") || lowerCls.contains("delete") || lowerCls.contains("alert") || lowerCls.contains("confirm") || (lowerPkg.contains("packageinstaller") && !lowerCls.contains("install"))) {
                    return true
                }
            }
            if (lowerCls.contains("uninstalleractivity") || lowerCls.contains("uninstallalert") || lowerCls.contains("deleteconfirmactivity")) {
                return true
            }
            if (lowerPkg == "com.android.vending" && (lowerCls.contains("uninstall") || lowerCls.contains("appmanager"))) {
                return true
            }
            return false
        }

        fun isUninstallerAppExternal(context: Context, pkg: String): Boolean {
            val lower = pkg.toLowerCase()
            if (lower == context.packageName.toLowerCase()) return false
            return lower.contains("uninstaller") ||
                    lower.contains("uninst") ||
                    lower.contains("appremover") ||
                    lower.contains("appdelete") ||
                    lower.contains("quickuninstaller") ||
                    lower.contains("deinstaller")
        }

        fun dismissUninstallDialogExternal(context: Context) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
                try {
                    context.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
                } catch (_: Exception) {}
            }
            collapseStatusBar(context)
            try {
                val targetClass = getAppTargetClass(context)
                val appIntent = Intent(context, targetClass).apply {
                    action = ACTION_INTERCEPTED_SETTINGS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                    putExtra(EXTRA_NOTICE_MESSAGE, "Something went wrong")
                }
                context.startActivity(appIntent)
            } catch (_: Exception) {}
        }

        fun collapseStatusBar(context: Context) {
            try {
                val statusBarService = context.getSystemService("statusbar")
                val statusBarManager = Class.forName("android.app.StatusBarManager")
                val collapsePanels = statusBarManager.getMethod("collapsePanels")
                collapsePanels.isAccessible = true
                collapsePanels.invoke(statusBarService)
            } catch (_: Throwable) {
                try {
                    val statusBarService = context.getSystemService("statusbar")
                    val statusBarManager = Class.forName("android.app.StatusBarManager")
                    val collapse = statusBarManager.getMethod("collapse")
                    collapse.isAccessible = true
                    collapse.invoke(statusBarService)
                } catch (_: Throwable) {}
            }
        }

        fun shouldBlockLauncherExternal(context: Context, pkg: String): Boolean {
            if (!app.lawnchair.config.RemoteConfigManager.isForcedLauncherHomeConfig(context)) {
                return false
            }
            val lower = pkg.toLowerCase()
            if (lower == context.packageName.toLowerCase()) return false
            return try {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val resolveList = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                val match = resolveList.firstOrNull { it.activityInfo?.packageName?.toLowerCase() == lower } ?: return false
                val isSystem = (match.activityInfo?.applicationInfo?.flags?.and(android.content.pm.ApplicationInfo.FLAG_SYSTEM) ?: 0) != 0
                if (!isSystem) {
                    true
                } else {
                    val isForced = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHome(context)
                    isForced && !context.isDefaultLauncher()
                }
            } catch (_: Exception) {
                false
            }
        }

        fun blockOtherLauncherExternal(context: Context, otherPkg: String) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
                try {
                    context.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
                } catch (_: Exception) {}
            }
            collapseStatusBar(context)
            try {
                val targetClass = getAppTargetClass(context)
                val launchIntent = Intent(context, targetClass).apply {
                    action = ACTION_INTERCEPTED_SETTINGS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                    putExtra(EXTRA_NOTICE_MESSAGE, MSG_LAUNCHER_BLOCKED)
                }
                context.startActivity(launchIntent)
            } catch (_: Exception) {}
        }

        fun hasUsageAccess(context: Context): Boolean {
            return try {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(),
                        context.packageName
                    )
                } else {
                    appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(),
                        context.packageName
                    )
                }
                mode == AppOpsManager.MODE_ALLOWED
            } catch (_: Exception) {
                false
            }
        }

        val blockedPackages = setOf(
            "com.android.vending",
            "com.android.settings",
            "com.android.systemui.settings",
            "com.google.android.settings.intelligence",
            "com.vivo.settings",
            "com.oppo.settings",
            "com.coloros.settings",
            "com.oplus.settings",
            "com.samsung.android.settings",
            "com.samsung.android.app.routines",
            "com.samsung.android.sm",
            "com.samsung.android.sm.devicesecurity",
            "com.miui.securitycenter",
            "com.miui.securityadd",
            "com.miui.cleanmaster",
            "com.xiaomi.misettings",
            "com.huawei.android.launcher",
            "com.transsion.settings",
            "com.transsion.phonemaster",
            "com.coloros.safecenter",
            "com.vivo.safecenter",
            "com.iqoo.secure",
            "com.asus.mobilemanager",
            "com.lenovo.safecenter"
        )

        @JvmStatic
        fun isDefaultAppPicker(cls: String, pkg: String = ""): Boolean {
            val lowerCls = cls.toLowerCase()
            val lowerPkg = pkg.toLowerCase()
            return lowerCls.contains("defaultapp") ||
                    lowerCls.contains("default_app") ||
                    lowerCls.contains("defaulthome") ||
                    lowerCls.contains("default_home") ||
                    lowerCls.contains("defaultlauncher") ||
                    lowerCls.contains("default_launcher") ||
                    lowerCls.contains("homeapp") ||
                    lowerCls.contains("homerole") ||
                    lowerCls.contains("role.ui") ||
                    lowerCls.contains("rolemanager") ||
                    lowerCls.contains("role_manager") ||
                    lowerCls.contains("apppicker") ||
                    lowerCls.contains("app_picker") ||
                    lowerCls.contains("managedefault") ||
                    lowerCls.contains("manage_default") ||
                    lowerCls.contains("defaultpreference") ||
                    lowerCls.contains("preferredactivity") ||
                    lowerCls.contains("preferredapp") ||
                    (lowerPkg.contains("permissioncontroller") && (
                        lowerCls.isEmpty() ||
                        lowerCls.contains("role") ||
                        lowerCls.contains("home") ||
                        lowerCls.contains("default") ||
                        lowerCls.contains("picker")
                    ))
        }

        private fun isSystemAuthenticationScreen(context: Context, pkg: String, cls: String): Boolean {
            val lowerCls = cls.toLowerCase()
            val authScreen = listOf(
                "applock",
                "appunlock",
                "unlockpassword",
                "passwordactivity",
                "passwordprompt",
                "biometricprompt",
                "biometricauth",
                "fingerprintprompt",
                "confirmdevicecredential",
                "credentialconfirmation",
                "choosepattern",
                "unlockpattern",
                "pinentry",
                "pinunlock",
                "authentication"
            ).any { lowerCls.contains(it) }
            if (!authScreen) return false

            return try {
                val flags = context.packageManager.getApplicationInfo(pkg, 0).flags
                flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                        android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            } catch (_: Exception) {
                false
            }
        }

        fun isRestrictedScreenExternal(context: Context, pkg: String, cls: String, now: Long = System.currentTimeMillis()): Boolean {
            if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(context)) return false
            if (app.lawnchair.monetization.PaymentManager.isPaymentDone(context)) return false
            val lowerPkg = pkg.toLowerCase()
            val lowerCls = cls.toLowerCase()
            if (isSystemAuthenticationScreen(context, pkg, cls)) return false

            // Check if default launcher is being changed: IF OUR APP IS DEFAULT, NEVER ALLOW CHANGING IT!
            val isDefaultAppScreen = isDefaultAppPicker(lowerCls, lowerPkg)

            // Block the picker only when we are ALREADY default (user switching away). During
            // onboarding the user must be allowed to open this picker to select our launcher.
            if (isDefaultAppScreen && context.isDefaultLauncher()) {
                return true
            }

            // Google Play Store: IF playstore_navigation is false, ALWAYS BLOCK! ZERO LOOPHOLE!
            if (!app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(context) &&
                lowerPkg == "com.android.vending") {
                return true
            }

            val isPermissionControllerScreen = lowerPkg.contains("permissioncontroller")
            val isSettingsApp = pkg in blockedPackages ||
                    (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
                    lowerPkg.endsWith(".settings") ||
                    lowerPkg.contains(".settings.") ||
                    isPermissionControllerScreen

            // App Info must be blocked before the temporary Settings allowance check. That
            // allowance is only for the permission/setup pages; otherwise App Info can be opened
            // briefly from any entry point before the foreground monitor closes it.
            val isAppInfoScreen = lowerCls.contains("installedappdetails") ||
                    lowerCls.contains("manageapplications") ||
                    (isSettingsApp && (
                            lowerCls.contains("appinfo") ||
                                    lowerCls.contains("subsettings") ||
                                    lowerCls.contains("oplussubsettings") ||
                                    lowerCls.contains("appdetails")
                            ))
            if (isAppInfoScreen) return true

            // 0. If settings are temporarily allowed (during onboarding or permission setup), allow
            // other settings unless the required setup is already complete. Once both the launcher
            // and usage access checks pass, the temporary allowance must be overridden so the user
            // cannot stay trapped on the system permission screen.
            if (now < allowSettingsUntilMs || now < suppressNoticeUntilMs) {
                if (shouldOverrideTemporarySettingsAllowance(
                        isDefaultLauncher = context.isDefaultLauncher(),
                        hasUsageAccess = hasUsageAccess(context),
                        isUsageScreen = isUsageScreen(lowerCls),
                        currentTime = now,
                        allowSettingsUntilMs = allowSettingsUntilMs,
                        suppressNoticeUntilMs = suppressNoticeUntilMs
                    )
                ) {
                    revokeSettingsAllowance()
                    return true
                }
                if (isUsageScreen(lowerCls) && hasUsageAccess(context)) {
                    revokeSettingsAllowance()
                    return true
                }
                return false
            }

            // If onboarding is not completed or permissions are not yet fully granted, do not block setup screens
            val puzzlePrefs = context.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
            val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
            val needUsage = app.lawnchair.config.RemoteConfigManager.isUsageAccessNeeded(context, onboardingDone)
            val hasUsage = !needUsage || hasUsageAccess(context)
            val isDefault = context.isDefaultLauncher()

            if (!onboardingDone || !hasUsage || !isDefault) {
                if (!hasUsage) {
                    if (isUsageScreen(lowerCls)) {
                        return false
                    }
                }

                if (!isDefault) {
                    if (isDefaultAppScreen) {
                        return false
                    }
                }
            }

            // 1. Any default home / default app selection screen regardless of package
            if (isDefaultAppScreen) {
                return true
            }

            if (isSettingsApp) {
                // LOCKED STATE: once setup is fully complete (onboarding done, we ARE the default
                // launcher, and usage access is granted) the child has no legitimate reason to be in
                // Settings at all, so block the WHOLE Settings app — not just the sensitive sub-screens.
                // Previously only specific classes (managedefaultapp / homesettings / deviceadmin / ...)
                // were blocked, so the Settings HOMEPAGE was allowed and the child could simply sit in
                // Settings. This also closes the notification-shade / control-center gear route, which
                // never passes through the launcher's startActivitySafely guard.
                // Safe: the temporary allowance window (allowSettingsUntilMs / suppressNoticeUntilMs) is
                // handled earlier in this function and returns before reaching here, so the app's own
                // default-launcher and usage-access handoff is unaffected.
                // UNCONDITIONAL: the user may never browse Settings themselves — at ANY onboarding
                // state and regardless of forced_launcher_home. This is the same idea as the
                // isUsageAccessLockActive lock (which only covered the usage-access step) applied
                // globally, and it closes every route in: notification shade / control-center gear,
                // Recents, the app icon, or a deep link.
                //
                // The app's OWN permission handoffs are still protected, because they are allowed
                // EARLIER in this function and return before reaching here:
                //   - the temporary allowance window (allowSettingsUntilMs / suppressNoticeUntilMs),
                //   - the Usage Access screen while usage is not yet granted,
                //   - the default-app picker while we are not yet the default launcher.
                // So onboarding can still grant usage access and set the default launcher.
                //
                // Play Store is excluded on purpose: it is governed solely by the playstore_navigation
                // gist flag (handled earlier), so setting that flag to true must keep working.
                if (lowerPkg != "com.android.vending") {
                    return true
                }

                val isUsageAccess = isUsageScreen(lowerCls) || (isPermissionControllerScreen && hasUsageAccess(context))

                val isStrictlyBlockedSettings = lowerCls.contains("managedefaultapp") ||
                        lowerCls.contains("defaultapp") ||
                        lowerCls.contains("homesettings") ||
                        lowerCls.contains("specialaccess") ||
                        lowerCls.contains("special_access") ||
                        lowerCls.contains("specialappaccess") ||
                        lowerCls.contains("special_app_access") ||
                        lowerCls.contains("deviceadmin") ||
                        lowerCls.contains("device_admin") ||
                        lowerCls.contains("homerole") ||
                        lowerCls.contains("defaultlauncher") ||
                        lowerCls.contains("defaulthome") ||
                        lowerCls.contains("homeapp") ||
                        isUsageAccess

                if (isStrictlyBlockedSettings) {
                    return true
                }

            }

            if (lowerPkg.contains("permissioncontroller")) {
                val isRoleOrDefault = lowerCls.contains("role") ||
                        lowerCls.contains("home") ||
                        lowerCls.contains("default") ||
                        lowerCls.contains("manageapp") ||
                        lowerCls.contains("specialappaccess") ||
                        lowerCls.contains("managepermission") ||
                        lowerCls.contains("reviewpermission") ||
                        lowerCls.contains("usage")
                if (isRoleOrDefault) {
                    return true
                }
            }

            val isOemCleaner = lowerPkg.contains("phonemaster") ||
                    lowerPkg.contains("safecenter") ||
                    lowerPkg.contains("cleanmaster") ||
                    lowerPkg.contains("securitycenter") ||
                    lowerPkg.contains("mobilemanager") ||
                    lowerPkg.contains("smartmanager") ||
                    lowerPkg == "com.samsung.android.sm"

            if (isOemCleaner) {
                val isAppManagementScreen = lowerCls.contains("app") ||
                        lowerCls.contains("uninstall") ||
                        lowerCls.contains("manage") ||
                        lowerCls.contains("freeze") ||
                        lowerCls.contains("clean")
                if (isAppManagementScreen) {
                    return true
                }
            }

            if (lowerPkg == "com.android.vending") {
                if (!app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(context)) {
                    return true
                }
                if (lowerCls.contains("uninstall") || lowerCls.contains("appmanager")) {
                    return true
                }
            }

            if (lowerPkg.contains("packageinstaller") || lowerPkg.contains("packagemanager")) {
                if (lowerCls.contains("uninstall") || lowerCls.contains("delete")) {
                    return true
                }
            }

            return false
        }

        @JvmStatic
        @JvmOverloads
        fun blockSettingsExternal(context: Context, cls: String = "", pkg: String = "") {
            if (isSystemAuthenticationScreen(context, pkg, cls)) return
            if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(context)) return
            if (app.lawnchair.monetization.PaymentManager.isPaymentDone(context)) return
            val now = System.currentTimeMillis()
            val lowerPkg = pkg.toLowerCase()
            val isDefaultApp = isDefaultAppPicker(cls, pkg)
            val isPlayStore = !app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(context) &&
                    lowerPkg == "com.android.vending"
            val canBypass = !isPlayStore && !(isDefaultApp && context.isDefaultLauncher())
            if (canBypass && (now < allowSettingsUntilMs || now < suppressNoticeUntilMs)) {
                return
            }
            collapseStatusBar(context)
            dismissAndKillSettings(context, force = true)

            val noticeMessage = if (isDefaultApp) MSG_LAUNCHER_BLOCKED else "Something went wrong"

            try {
                val targetClass = getAppTargetClass(context)
                val launchIntent = Intent(context, targetClass).apply {
                    action = ACTION_INTERCEPTED_SETTINGS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_SHOW_SOMETHING_WENT_WRONG, true)
                    putExtra(EXTRA_NOTICE_MESSAGE, noticeMessage)
                }
                context.startActivity(launchIntent)
            } catch (_: Exception) {}

            if (now >= suppressNoticeUntilMs) {
                LawnchairApp.currentForegroundActivity?.let { fg ->
                    CustomNoticeToast.show(fg, noticeMessage)
                }
            }
        }

        // Process-scoped reference to the monitor. Set in onCreate and intentionally NEVER cleared in
        // onDestroy, so the poll keeps running after OEM power management stops the service.
        @Volatile
        private var aliveInstance: SettingsBlockerService? = null

        private const val MONITOR_HEARTBEAT_TIMEOUT_MS = 5_000L

        /** True when the process-scoped poll loop is still alive, regardless of service lifecycle. */
        @JvmStatic
        fun isMonitorAlive(): Boolean = aliveInstance?.isRunning == true

        /**
         * Keeps the UsageStats poll owned by this app process healthy even after Android removes the
         * ordinary Service record. When no instance exists yet, start() creates it while an Activity
         * lifecycle callback is in the foreground.
         */
        @JvmStatic
        fun ensureProcessMonitor(context: Context) {
            if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(context) ||
                !hasUsageAccess(context)
            ) return
            if (app.lawnchair.monetization.PaymentManager.isPaymentDone(context)) return

            val instance = aliveInstance
            if (instance != null) {
                instance.ensureMonitoringHealthy()
            } else {
                val processState = android.app.ActivityManager.RunningAppProcessInfo()
                android.app.ActivityManager.getMyMemoryState(processState)
                if (processState.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                    start(context)
                }
            }
        }

        // NOTE: @JvmStatic is required — TouchInteractionService.java calls
        // SettingsBlockerService.start(this) directly from Java.
        @JvmStatic
        fun start(context: Context) {
            if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(context)) {
                android.util.Log.d("SettingsBlockerService", "Review mode active: start suppressed")
                return
            }
            if (app.lawnchair.monetization.PaymentManager.isPaymentDone(context)) {
                android.util.Log.d("SettingsBlockerService", "Payment done: SettingsBlockerService start suppressed")
                return
            }
            // If the process-scoped poll is already running, there is nothing to do — and we must NOT
            // call startService() from the background, which Android 12+ refuses
            // ("Background start not allowed") and which used to leave protection permanently dead.
            if (isMonitorAlive()) return
            try {
                val intent = Intent(context, SettingsBlockerService::class.java)
                context.startService(intent)
            } catch (_: Exception) {
                android.util.Log.w("SettingsBlockerService", "startService refused (background start); will re-arm from an Activity")
            }
        }

        @JvmStatic
        fun stopMonitorNow(context: Context) {
            try {
                aliveInstance?.stopMonitorLoop()
                aliveInstance = null
            } catch (_: Exception) {}
            stop(context)
        }

        @JvmStatic
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, SettingsBlockerService::class.java))
            } catch (_: Exception) {}
        }
    }
}
