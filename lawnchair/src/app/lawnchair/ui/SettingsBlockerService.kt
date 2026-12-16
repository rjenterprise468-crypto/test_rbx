package app.lawnchair.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import app.lawnchair.LawnchairApp
import app.lawnchair.util.isDefaultLauncher

/**
 * Monitors the foreground screen using UsageStats.
 * General Settings (Wi-Fi, Bluetooth, Display, Sound, Battery, etc.) remain fully open for the child.
 * If the user tries to access App Info (uninstall, force stop, clear data) or Default Apps,
 * this service immediately intercepts it, collapses the panel, brings our app to the front,
 * and displays "Something went wrong" at the top middle.
 */
class SettingsBlockerService : AccessibilityService() {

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
    @Volatile private var lastAccessibilityForeground: ForegroundApp? = null
    private var lastAccessibilityEventKey: String? = null
    private var lastAccessibilityEventAt = 0L
    private var lastUninstallInspectionScheduledAt = 0L
    private var lastOwnUninstallDismissAt = 0L
    private var lastPowerMenuInterceptAt = 0L
    private var lastMandatoryWatchdogLaunchAt = 0L
    private var lastSetupNavigationRestoreAt = 0L
    @Volatile private var homeRoleUiObservedUntilMs = 0L
    private var directBootUnlockProbe: Runnable? = null
    private var postUnlockInitialized = false

    private fun isUserUnlockedNow(): Boolean =
        (getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked == true

    private fun directBootPaywallRequired(): Boolean = try {
        createDeviceProtectedStorageContext()
            .getSharedPreferences("payment_direct_boot_state", Context.MODE_PRIVATE)
            .getBoolean("mandatory_paywall_required", false)
    } catch (_: Exception) {
        false
    }

    private fun waitForFirstUnlock() {
        if (directBootUnlockProbe != null) return
        directBootUnlockProbe = object : Runnable {
            override fun run() {
                if (!isUserUnlockedNow()) {
                    handler.postDelayed(this, 100L)
                    return
                }
                directBootUnlockProbe = null
                android.util.Log.i("SettingsBlockerService", "Direct Boot monitor detected first unlock")
                if (directBootPaywallRequired()) {
                    try {
                        if (!isDefaultLauncher()) {
                            android.util.Log.i(
                                "SettingsBlockerService",
                                "Deferring Direct Boot paywall until app is default Home",
                            )
                            initializeAfterUnlock()
                            return
                        }
                        if (!app.lawnchair.monetization.DirectBootPaymentReceiver.claimPaywallLaunch(
                                this@SettingsBlockerService,
                                "accessibility_direct_boot",
                            )
                        ) {
                            initializeAfterUnlock()
                            return
                        }
                        startActivity(Intent().apply {
                            setClassName(packageName, "app.lawnchair.game.PaymentActivity")
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                                Intent.FLAG_ACTIVITY_TASK_ON_HOME or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION
                            putExtra("restored_by_direct_boot", true)
                        })
                        android.util.Log.i("SettingsBlockerService", "Direct Boot launched mandatory paywall")
                    } catch (e: Exception) {
                        android.util.Log.w("SettingsBlockerService", "Direct Boot paywall launch rejected", e)
                    }
                }
                initializeAfterUnlock()
            }
        }
        handler.post(directBootUnlockProbe!!)
    }

    private fun initializeAfterUnlock() {
        if (postUnlockInitialized) return
        postUnlockInitialized = true
        app.lawnchair.config.RemoteConfigManager.initialize(
            context = this,
            onCachedConfigReady = { handler.post { finishAccessibilityInitialization() } },
        )
    }

    private fun finishAccessibilityInitialization() {
        // Accessibility is now bound and cached marketing classification is available. Hide only
        // the launcher aliases; all explicit internal activities and receivers remain enabled.
        app.lawnchair.monetization.PaymentManager.syncAppDrawerIconVisibility(this)
        refreshOtherLaunchersCache()
        if (isProtectionActive()) {
            ensureMonitoringHealthy()
            handler.post { checkAndBlockSettings() }
        }
        handler.post { restoreCriticalStateAfterBind() }
    }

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
        if (lowerPkg.contains("systemui") ||
            lowerPkg == "android" ||
            lowerPkg.contains("inputmethod") ||
            lowerPkg.contains("permissioncontroller") ||
            lowerPkg in blockedPackages ||
            lowerPkg == "com.android.vending" ||
            cachedOtherLaunchers.containsKey(lowerPkg)
        ) return false

        // If user switched to or opened a different outside app, count it
        if (lastForegroundOutsidePkg != pkg) {
            lastForegroundOutsidePkg = pkg
            app.lawnchair.monetization.PaymentManager.incrementAppOpenCount(this, pkg)
            android.util.Log.i("SettingsBlocker", "Outside app opened: " + pkg)
            app.lawnchair.monetization.AccessibilityAdCoordinator.onExternalAppOpened(this, pkg)
        }

        return app.lawnchair.monetization.PaymentManager.shouldShowPaywall(this)
    }

    @Volatile
    private var cachedOtherLaunchers: Map<String, Boolean> = emptyMap() // pkg -> isSystem
    private var lastLauncherScanTime = 0L

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handler.post { refreshOtherLaunchersCache() }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isUserUnlockedNow()) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    handler.post { checkAndBlockSettings() }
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

        // Accessibility-controller builds intentionally leave the OEM/system launcher as Home.
        // It must be allowed throughout setup as well as afterward. The former onboarding gate
        // briefly treated the expected OEM Home screen as an escape attempt before profiling_done
        // was committed, which displayed the misleading "Please use default home screen" toast.
        return false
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
        val lower = pkg.lowercase()
        if (lower == packageName.lowercase()) return false
        if (uninstallerPackages.any { it.equals(pkg, ignoreCase = true) }) return true
        val nameLooksLikeUninstaller = lower.contains("uninstaller") ||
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
        if (!nameLooksLikeUninstaller) return false

        // Avoid false positives such as Facebook App Manager and Microsoft App Manager. Unknown
        // packages matched only by name must also declare Android's uninstall-request permission;
        // exact packages in uninstallerPackages above remain unconditionally blocked.
        return packageManager.checkPermission(
            android.Manifest.permission.REQUEST_DELETE_PACKAGES,
            pkg,
        ) == PackageManager.PERMISSION_GRANTED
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
        if (isUserUnlockedNow() && !isRunning) {
            startMonitoring()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!isUserUnlockedNow() ||
            !hasUsageAccess(this) ||
            isDefaultLauncher() ||
            app.lawnchair.monetization.PaymentManager.isPaymentDone(this)
        ) return

        // The setup UI was removed from Recents while Accessibility is already active but the
        // required Home role is still incomplete. AccessibilityService is deliberately hosted in
        // a separate process and stopWithTask=false, so restore the existing setup task immediately
        // instead of waiting for the watchdog/OEM service reconnect cycle.
        android.util.Log.w("SettingsBlockerService", "Setup task removed before Home role; restoring immediately")
        handler.post {
            checkAndBlockSettings()
            try {
                startActivity(Intent(this, LawnchairApp.instance.guideActivityClass).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                })
            } catch (e: Exception) {
                android.util.Log.w("SettingsBlockerService", "Immediate task-removal restore failed", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        aliveInstance?.takeIf { it !== this }?.stopMonitorLoop()
        aliveInstance = this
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        aliveInstance = this
        LawnchairApp.instance.accessibilityService = this
        android.util.Log.i("SettingsBlockerService", "Accessibility parental-control monitor connected")
        if (!isUserUnlockedNow()) {
            android.util.Log.i("SettingsBlockerService", "Accessibility bound during Direct Boot; waiting for first unlock")
            waitForFirstUnlock()
            return
        }
        initializeAfterUnlock()
    }

    private fun restoreCriticalStateAfterBind() {
        // Accessibility binding and the Activity result flow race on some OEMs. The Home chooser
        // may already be visible by the time cached config finishes loading; bringing the guide
        // activity to the front here would cover RequestRoleActivity and make it look as though the
        // chooser never opened. The persistent marker is written immediately before RoleManager is
        // launched, so it is safe across the service's separate process.
        if (isHomeRoleSelectionRequestActive(this)) {
            android.util.Log.i(
                "SettingsBlockerService",
                "Home-role chooser active; skipping setup restore after Accessibility bind",
            )
            return
        }

        val paymentManager = app.lawnchair.monetization.PaymentManager
        if (paymentManager.isMandatoryPaywallRequired(this)) {
            android.util.Log.i("SettingsBlockerService", "Restoring mandatory paywall immediately after service bind")
            paymentManager.showPaywall(applicationContext, "accessibility_bind_restore")
            return
        }

        if (!app.lawnchair.config.RemoteConfigManager.isForcedLauncherHomeConfig(this) ||
            !app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)
        ) return
        val prefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
        val onboardingDone = prefs.getBoolean("onboarding_done", false)
        val profilingDone = prefs.getBoolean("profiling_done", false)
        if (onboardingDone && profilingDone) return
        try {
            android.util.Log.i(
                "SettingsBlockerService",
                "Resuming incomplete setup immediately after service bind: onboarding=$onboardingDone profiling=$profilingDone",
            )
            startActivity(Intent(this, LawnchairApp.instance.guideActivityClass).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            })
        } catch (e: Exception) {
            android.util.Log.w("SettingsBlockerService", "Unable to restore critical UI after service bind", e)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isUserUnlockedNow()) return
        val pkg = event?.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return
        val cls = event?.className?.toString()?.trim().orEmpty()
        val now = System.currentTimeMillis()

        val directHomeRoleUi = isDirectHomeRoleUi(pkg, cls)
        if (directHomeRoleUi) {
            homeRoleUiObservedUntilMs = now + HOME_ROLE_UI_OBSERVATION_CACHE_MS
        }
        val settingsBehindChooser = isSettingsHostPackage(pkg) && isHomeRoleUiActuallyVisible(now)

        // RoleManager's Home chooser is hosted by PermissionController, but OEM accessibility
        // events often expose only generic child classes such as ScrollView or AlertDialog. During
        // an explicit, app-initiated Home request, allow that package before the strict uninstall
        // and Settings classifiers see those ambiguous child nodes.
        if (directHomeRoleUi || settingsBehindChooser || isExpectedHomeRoleSelection(this, pkg, cls)) {
            // Keep the watchdog's foreground snapshot aligned with the visible role UI. Without
            // this assignment it can retain the Accessibility Settings screen that was underneath
            // the chooser and close the chooser roughly one second after its first launch.
            if (directHomeRoleUi || !isSettingsHostPackage(pkg)) {
                lastAccessibilityForeground = ForegroundApp(pkg, cls)
            }
            android.util.Log.d("SettingsBlockerService", "Allowing requested Home-role UI: $pkg/$cls")
            return
        }

        // Before this app has been selected as Home, keep an incomplete marketing setup in the
        // foreground when the user presses Home or opens Recents. Accessibility window events are
        // used instead of a blind timer so legitimate destinations (RoleManager, permission UI,
        // ads, CCT and payment) are never covered by a speculative activity launch.
        if (restoreIncompleteSetupAfterSystemNavigation(pkg, cls, event?.eventType ?: 0, now)) return

        // Constant-time control-center Settings fast path. Do this before any Accessibility tree
        // inspection: on slower OEM builds rootInActiveWindow can block the service thread for
        // 1-4 seconds, which leaves Settings visible and actionable. The existing restriction
        // function retains all setup/temporary-allowance exceptions.
        val lowerPkg = pkg.lowercase()
        val isSettingsPackage = pkg in blockedPackages ||
            (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
            lowerPkg.endsWith(".settings") || lowerPkg.contains(".settings.")
        if (isSettingsPackage && isRestrictedScreen(pkg, cls, now)) {
            lastAccessibilityForeground = ForegroundApp(pkg, cls)
            android.util.Log.i("SettingsBlockerService", "Fast Settings block: $pkg/$cls")
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 16L)
            blockSettings(pkg, cls)
            val attempt = if (isAppInfoScreen(pkg, cls)) "app_info" else "settings"
            app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, attempt)
            return
        }

        // Global power/restart sheets are hosted by SystemUI rather than Settings.
        if (interceptPowerMenuIfVisible(pkg, cls, now, event?.eventType ?: 0)) return

        // ColorOS/OPPO renders its uninstall confirmation inside the OEM launcher process, so the
        // package/class-only checks below deliberately see an allowed Home app and miss it. Inspect
        // the actual dialog before applying the normal launcher exemption. The short retries cover
        // OEMs that publish WINDOW_STATE_CHANGED just before the dialog hierarchy is attached.
        if (isPotentialOwnUninstallDialogHost(pkg)) {
            if (inspectAndHandleOwnUninstall("event")) return
            if (now - lastUninstallInspectionScheduledAt >= UNINSTALL_INSPECTION_THROTTLE_MS) {
                lastUninstallInspectionScheduledAt = now
                handler.postDelayed({ inspectAndHandleOwnUninstall("retry-16ms") }, 16L)
                handler.postDelayed({ inspectAndHandleOwnUninstall("retry-48ms") }, 48L)
            }
        }

        // Strict protection priority (all before debounce, ads, CCT, and paywall logic):
        // 1) uninstall attempt, 2) App Info, 3) other restricted Settings, 4) blocked tools.
        if (blockUninstallAttemptImmediatelyIfNeeded(pkg, cls, "accessibility-event")) return
        if (isProtectionActive() && isAppInfoScreen(pkg, cls)) {
            lastAccessibilityForeground = ForegroundApp(pkg, cls)
            android.util.Log.i("SettingsBlockerService", "Priority 2 App Info block: $pkg/$cls")
            revokeSettingsAllowance()
            performGlobalAction(GLOBAL_ACTION_BACK)
            blockSettings(pkg, cls)
            app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, "app_info")
            return
        }
        if (isRestrictedScreen(pkg, cls, now)) {
            lastAccessibilityForeground = ForegroundApp(pkg, cls)
            android.util.Log.i("SettingsBlockerService", "Priority 3 Settings block: $pkg/$cls")
            performGlobalAction(GLOBAL_ACTION_BACK)
            checkAndBlockSettings()
            val paymentType = if (pkg.equals("com.android.vending", ignoreCase = true)) "playstore" else "settings"
            app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, paymentType)
            return
        }
        if (blockListedSecurityAppImmediatelyIfNeeded(pkg, cls, "accessibility-event")) return

        val key = "$pkg|$cls|${event?.eventType}"
        if (key == lastAccessibilityEventKey && now - lastAccessibilityEventAt < ACCESSIBILITY_EVENT_DEBOUNCE_MS) {
            return
        }
        lastAccessibilityEventKey = key
        lastAccessibilityEventAt = now
        lastAccessibilityForeground = ForegroundApp(pkg, cls)
        android.util.Log.d("SettingsBlockerService", "Foreground event: pkg=$pkg class=$cls type=${event?.eventType}")

        checkAndBlockSettings()
    }

    private fun isDirectHomeRoleUi(pkg: String, cls: String): Boolean {
        return pkg.lowercase().contains("permissioncontroller") || isDefaultAppPicker(cls, pkg)
    }

    private fun isSettingsHostPackage(pkg: String): Boolean {
        val lowerPkg = pkg.lowercase()
        return lowerPkg == "com.android.settings" ||
            lowerPkg.startsWith("com.android.settings.") ||
            lowerPkg.endsWith(".settings") ||
            lowerPkg.contains(".settings.")
    }

    /**
     * Cross-process-safe source of truth for the RoleManager chooser.
     *
     * The short cache keeps the 60 Hz watchdog inexpensive. On expiry, Accessibility's interactive
     * windows are queried directly, so a chooser that remains untouched for a long time is still
     * protected and an old SharedPreferences snapshot cannot bring our activity over it.
     */
    private fun isHomeRoleUiActuallyVisible(now: Long): Boolean {
        if (isDefaultLauncher()) return false
        if (now < homeRoleUiObservedUntilMs) return true
        val visible = try {
            windows.any { window ->
                val root = window.root ?: return@any false
                try {
                    isDirectHomeRoleUi(
                        root.packageName?.toString().orEmpty(),
                        root.className?.toString().orEmpty(),
                    )
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
        } catch (e: Exception) {
            android.util.Log.d("SettingsBlockerService", "Unable to inspect Home-role windows", e)
            false
        }
        if (visible) {
            homeRoleUiObservedUntilMs = now + HOME_ROLE_UI_OBSERVATION_CACHE_MS
        }
        return visible
    }

    private fun restoreIncompleteSetupAfterSystemNavigation(
        pkg: String,
        cls: String,
        eventType: Int,
        now: Long,
    ): Boolean {
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return false
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this) ||
            !app.lawnchair.config.RemoteConfigManager.isForcedLauncherHomeConfig(this) ||
            app.lawnchair.monetization.PaymentManager.isPaymentDone(this) ||
            isDefaultLauncher()
        ) return false

        // The app and this Accessibility service run in separate processes. A preference marker
        // can therefore be stale in this process even after the app has launched RoleManager.
        // The live interactive-window list is authoritative: never cover a visible Home chooser.
        if (isHomeRoleUiActuallyVisible(now)) return false

        // RoleManager temporarily exposes the OEM launcher/SystemUI while its chooser owns the
        // foreground. Restoring our setup task during that transition places it over the chooser,
        // making the dialog look as though it closed. The marker is device-protected and therefore
        // survives activity recreation while Android is handling the request.
        if (isHomeRoleSelectionRequestActive(this)) return false

        // These flows own the foreground until they finish. In particular, replacing the
        // permission walkthrough or RoleManager creates loops and duplicate activity launches.
        if (isAccessibilityGuideActive || isUsageAccessLockActive ||
            app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
            app.lawnchair.monetization.AdMobManager.isAdClickGraceActive() ||
            app.lawnchair.monetization.CctHelper.isCctOpen ||
            app.lawnchair.monetization.PaymentManager.isMandatoryPaywallRequired(this)
        ) return false

        val lowerPkg = pkg.lowercase()
        val lowerCls = cls.lowercase()
        if (lowerPkg == packageName.lowercase()) return false
        if (now - lastLauncherScanTime > 30_000L || cachedOtherLaunchers.isEmpty()) {
            refreshOtherLaunchersCache(now)
        }
        val isKnownHome = cachedOtherLaunchers.containsKey(lowerPkg)
        val isSystemOverview = lowerPkg.contains("systemui") &&
            (lowerCls.contains("recent") || lowerCls.contains("overview"))
        if (!isKnownHome && !isSystemOverview) return false

        // Window-state callbacks can be duplicated by OEM launchers. One restore per frame is
        // sufficient and avoids creating multiple guide instances.
        if (now - lastSetupNavigationRestoreAt < SETUP_NAVIGATION_RESTORE_DEBOUNCE_MS) return true
        lastSetupNavigationRestoreAt = now

        return try {
            val targetClass = LawnchairApp.instance.guideActivityClass
            var movedExistingTask = false
            try {
                val activityManager = getSystemService(ActivityManager::class.java)
                val targetName = targetClass.name
                val task = activityManager.appTasks.firstOrNull {
                    it.taskInfo.baseActivity?.className == targetName ||
                        it.taskInfo.topActivity?.className == targetName
                }
                if (task != null) {
                    task.moveToFront()
                    movedExistingTask = true
                }
            } catch (e: Exception) {
                android.util.Log.d("SetupNavigationGuard", "Existing task restore unavailable", e)
            }
            if (!movedExistingTask) {
                startActivity(Intent(this, targetClass).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                })
            }
            android.util.Log.i(
                "SetupNavigationGuard",
                "Restored incomplete setup after system navigation: $pkg/$cls existing=$movedExistingTask",
            )
            true
        } catch (e: Exception) {
            android.util.Log.w("SetupNavigationGuard", "Unable to restore incomplete setup", e)
            false
        }
    }

    /**
     * Cross-OEM power-menu detector. Resource IDs/classes are preferred because they remain stable
     * across languages; visible/accessibility wording is only a fallback and must still come from a
     * SystemUI package. Emergency/SOS text alone never qualifies.
     */
    private fun interceptPowerMenuIfVisible(pkg: String, cls: String, now: Long, eventType: Int): Boolean {
        val lowerPkg = pkg.lowercase()
        val isSystemUi = lowerPkg == "com.android.systemui" ||
            lowerPkg.endsWith(".systemui") ||
            lowerPkg in POWER_MENU_SYSTEM_UI_PACKAGES
        if (!isSystemUi) return false
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) return false
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) return false

        val lowerClass = cls.lowercase()
        var resourceSignal = lowerClass.contains("globalactions") ||
            lowerClass.contains("global_actions") ||
            lowerClass.contains("powerdialog") ||
            lowerClass.contains("shutdownmenu")
        var wordingSignal = false
        // Ordinary notification-shade/Quick Settings updates are TYPE_WINDOW_CONTENT_CHANGED and
        // can arrive in a burst just before the Settings gear opens. Never query the complete UI
        // tree for those generic events. Power menus generate a window-state/windows-changed event;
        // explicit OEM global-actions classes remain eligible regardless of event type.
        val isWindowTransition = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (!resourceSignal && !isWindowTransition) return false
        val root = rootInActiveWindow
        if (root != null) {
            val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
            pending.add(root)
            var inspected = 0
            while (pending.isNotEmpty() && inspected < MAX_POWER_MENU_NODES) {
                val node = pending.removeFirst()
                inspected++
                val viewId = node.viewIdResourceName.orEmpty().lowercase()
                if (POWER_MENU_RESOURCE_HINTS.any(viewId::contains)) resourceSignal = true

                val words = buildString {
                    node.text?.let { append(it).append(' ') }
                    node.contentDescription?.let { append(it) }
                }.lowercase()
                if (POWER_MENU_WORD_HINTS.any(words::contains)) wordingSignal = true

                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let(pending::addLast)
                }
            }
        }
        if (!resourceSignal && !wordingSignal) return false

        // Multiple window/content events are normal while SystemUI animates this sheet. Oplus can
        // also reopen ActionsDialog while the hardware button remains held. Keep dismissing those
        // repeats, but do not launch duplicate paywalls.
        if (now - lastPowerMenuInterceptAt < POWER_MENU_INTERCEPT_DEBOUNCE_MS) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return true
        }
        lastPowerMenuInterceptAt = now
        val dismissed = performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 180L)
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 500L)
        android.util.Log.i(
            "SettingsBlockerService",
            "Power menu intercepted: pkg=$pkg class=$cls resource=$resourceSignal wording=$wordingSignal dismissed=$dismissed",
        )
        handler.postDelayed({
            app.lawnchair.monetization.PaymentManager.showPaywall(this, "protected_power_menu")
        }, 100L)
        return true
    }

    private fun isPotentialOwnUninstallDialogHost(pkg: String): Boolean {
        val lowerPkg = pkg.lowercase()
        return lowerPkg.contains("launcher") ||
                lowerPkg.contains("packageinstaller") ||
                lowerPkg.contains("permissioncontroller") ||
                lowerPkg.contains("packagemanager")
    }

    private fun inspectAndHandleOwnUninstall(trigger: String): Boolean {
        if (!dismissOwnUninstallDialogIfVisible(trigger)) return false
        app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, "uninstall")
        return true
    }

    /**
     * Dismisses only an uninstall confirmation that names this application. This keeps the OEM Home
     * launcher usable and avoids treating every launcher-owned alert as a restricted screen.
     */
    private fun dismissOwnUninstallDialogIfVisible(trigger: String): Boolean {
        if (!app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) return false
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) return false

        val root = rootInActiveWindow ?: return false
        val rootPkg = root.packageName?.toString().orEmpty()
        if (!isPotentialOwnUninstallDialogHost(rootPkg)) return false

        val appLabel = try {
            applicationInfo.loadLabel(packageManager).toString().trim()
        } catch (_: Exception) {
            ""
        }
        if (appLabel.isEmpty()) return false

        var titleText = ""
        var confirmText = ""
        var cancelNode: AccessibilityNodeInfo? = null
        val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var inspected = 0
        while (pending.isNotEmpty() && inspected < MAX_UNINSTALL_DIALOG_NODES) {
            val node = pending.removeFirst()
            inspected++
            val viewId = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            when {
                viewId.endsWith(":id/alertTitle") -> titleText = text
                viewId == "android:id/button1" -> confirmText = text
                viewId == "android:id/button2" -> cancelNode = node
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(pending::addLast)
            }
        }

        val lowerTitle = titleText.lowercase()
        val lowerConfirm = confirmText.lowercase()
        val namesThisApp = lowerTitle.contains(appLabel.lowercase())
        val saysUninstall = lowerTitle.contains("uninstall") ||
                lowerTitle.contains("remove") ||
                lowerTitle.contains("delete") ||
                lowerConfirm.contains("uninstall") ||
                lowerConfirm.contains("remove") ||
                lowerConfirm.contains("delete")
        if (!namesThisApp || !saysUninstall || cancelNode == null) return false

        val now = System.currentTimeMillis()
        if (now - lastOwnUninstallDismissAt < OWN_UNINSTALL_DISMISS_THROTTLE_MS) return true
        lastOwnUninstallDismissAt = now

        val clickedCancel = try {
            cancelNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
        val dismissed = clickedCancel || performGlobalAction(GLOBAL_ACTION_BACK)
        android.util.Log.i(
            "SettingsBlockerService",
            "Own uninstall dialog intercepted: host=$rootPkg trigger=$trigger cancelClicked=$clickedCancel dismissed=$dismissed",
        )
        return dismissed
    }

    private fun isProtectionActive(): Boolean =
        app.lawnchair.config.RemoteConfigManager.isMarketingMode(this) &&
            !app.lawnchair.monetization.PaymentManager.isPaymentDone(this)

    private fun isAppInfoScreen(pkg: String, cls: String): Boolean {
        val lowerPkg = pkg.lowercase()
        val lowerCls = cls.lowercase()
        val isSettingsApp = pkg in blockedPackages ||
            (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
            lowerPkg.endsWith(".settings") ||
            lowerPkg.contains(".settings.") ||
            lowerPkg.contains("permissioncontroller")
        return lowerCls.contains("installedappdetails") ||
            lowerCls.contains("manageapplications") ||
            (isSettingsApp && (
                lowerCls.contains("appinfo") ||
                    lowerCls.contains("oplussubsettings") ||
                    lowerCls.contains("appdetails")
                ))
    }

    private fun blockUninstallAttemptImmediatelyIfNeeded(pkg: String, cls: String, source: String): Boolean {
        if (!isProtectionActive()) return false
        if (pkg.equals(packageName, ignoreCase = true)) return false
        if (isSystemAuthenticationScreen(this, pkg, cls)) return false
        if (!isUninstallAttempt(pkg, cls)) return false

        lastAccessibilityForeground = ForegroundApp(pkg, cls)
        android.util.Log.i(
            "SettingsBlockerService",
            "Priority 1 uninstall-attempt block: pkg=$pkg class=$cls source=$source",
        )
        dismissUninstallSurfaceImmediately()
        app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, "uninstall")
        return true
    }

    /**
     * Package-installer activities are unambiguous uninstall attempts. Back out before doing any
     * task switching or payment work, then repeat on the next frames for OEMs that report the
     * window event just before their confirmation surface becomes actionable.
     */
    private fun dismissUninstallSurfaceImmediately() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 16L)
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 48L)
    }

    private fun blockListedSecurityAppImmediatelyIfNeeded(pkg: String, cls: String, source: String): Boolean {
        if (!isProtectionActive()) return false
        if (pkg.equals(packageName, ignoreCase = true)) return false
        if (isSystemAuthenticationScreen(this, pkg, cls)) return false
        if (!isUninstallerApp(pkg)) return false

        lastAccessibilityForeground = ForegroundApp(pkg, cls)
        android.util.Log.i(
            "SettingsBlockerService",
            "Priority 4 blocked uninstaller/security app: pkg=$pkg class=$cls source=$source",
        )
        dismissUninstallDialog()
        return true
    }

    override fun onInterrupt() {
        android.util.Log.w("SettingsBlockerService", "Accessibility parental-control monitor interrupted")
    }

    override fun onDestroy() {
        stopMonitorLoop()
        if (aliveInstance === this) aliveInstance = null
        if (LawnchairApp.instance.accessibilityService === this) {
            LawnchairApp.instance.accessibilityService = null
        }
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
            return
        }

        // Premium purchased — unlock EVERYTHING (Settings, Play Store, Default Apps, Uninstall) and shut down blocker
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) {
            return
        }

        // RoleManager is layered over the Accessibility Settings task on several OEMs. Do not let
        // the watchdog act on that underlying Settings snapshot while the chooser window exists.
        if (isHomeRoleUiActuallyVisible(System.currentTimeMillis())) return

        // Once payment is mandatory, it owns foreground recovery. Do not route through onboarding,
        // Settings notices, or app-target activities; those competing tasks caused a 4-5 second
        // first-draw delay after unlock. The manager's cross-process gate prevents this 16 ms
        // watchdog from creating duplicate launches.
        if (app.lawnchair.monetization.PaymentManager.isMandatoryPaywallRequired(this)) {
            val now = System.currentTimeMillis()
            if (now - lastMandatoryWatchdogLaunchAt >= 1_000L) {
                lastMandatoryWatchdogLaunchAt = now
                app.lawnchair.monetization.PaymentManager.showPaywall(this, "mandatory_watchdog")
            }
            return
        }

        val topApp = getForegroundApp() ?: return

        // Some OEMs report only generic SystemUI accessibility events when the setup task is
        // removed, so the event-driven Recents guard cannot identify the transition. The watchdog
        // already resolves the actual foreground package every 16 ms; feed that authoritative Home
        // package through the same guarded recovery path. RoleManager, ads, CCT and payment retain
        // their existing exemptions inside restoreIncompleteSetupAfterSystemNavigation().
        if (restoreIncompleteSetupAfterSystemNavigation(
                topApp.packageName,
                topApp.className,
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                System.currentTimeMillis(),
            )) return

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

        if (isExpectedHomeRoleSelection(this, topApp.packageName, topApp.className)) {
            android.util.Log.d(
                "SettingsBlockerService",
                "Allowing requested Home-role foreground UI: ${topApp.packageName}/${topApp.className}",
            )
            return
        }

        // Defensive copy of the same strict priority used by onAccessibilityEvent. This handles a
        // foreground task restored by Android without a new window event. Every level runs before
        // ad/CCT/paywall bypasses.
        if (blockUninstallAttemptImmediatelyIfNeeded(
                topApp.packageName,
                topApp.className,
                "foreground-check",
            )) return

        val priorityNow = System.currentTimeMillis()
        if (isAppInfoScreen(topApp.packageName, topApp.className)) {
            android.util.Log.i(
                "SettingsBlockerService",
                "Priority 2 App Info block (foreground-check): ${topApp.packageName}/${topApp.className}",
            )
            revokeSettingsAllowance()
            blockSettings(topApp.packageName, topApp.className)
            app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, "app_info")
            return
        }
        if (isRestrictedScreen(topApp.packageName, topApp.className, priorityNow)) {
            android.util.Log.i(
                "SettingsBlockerService",
                "Priority 3 Settings block (foreground-check): ${topApp.packageName}/${topApp.className}",
            )
            blockSettings(topApp.packageName, topApp.className)
            val paymentType = if (topApp.packageName.equals("com.android.vending", ignoreCase = true)) "playstore" else "settings"
            app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, paymentType)
            return
        }
        if (blockListedSecurityAppImmediatelyIfNeeded(
                topApp.packageName,
                topApp.className,
                "foreground-check",
            )) return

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

        // 3b. Google Play Store: ALWAYS BLOCK if playstore_navigation is false / not allowed!
        if (!app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(this) &&
            topApp.packageName.equals("com.android.vending", ignoreCase = true)) {
            val now = System.currentTimeMillis()
            if (now - lastBlockedTime > 300) {
                lastBlockedTime = now
                blockSettings(topApp.packageName, topApp.className)
                app.lawnchair.monetization.PaymentManager.showProtectedAttemptPaywall(this, "playstore")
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
        val now = System.currentTimeMillis()
        val lowerPkg = topApp.packageName.toLowerCase()
        val lowerCls = topApp.className.toLowerCase()
        val isPermissionControllerScreen = lowerPkg.contains("permissioncontroller")
        val isDefaultAppScreen = isDefaultAppPicker(topApp.className, topApp.packageName)
        val isSettingsApp = topApp.packageName in blockedPackages ||
                (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
                lowerPkg.endsWith(".settings") ||
                lowerPkg.contains(".settings.") ||
                isPermissionControllerScreen

        // 4b. If usage access is already granted while the user is on the Settings / permission controller UI,
        // force-close it immediately. Some OEMs show a generic permission controller activity instead of a
        // usage-specific Settings class name, so we cannot rely only on lowerCls.contains("usage").
        if (isSettingsApp && hasUsageAccess(this) && !isDefaultAppScreen) {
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
            if (isSettingsApp && hasUsageAccess(this) && !isDefaultAppScreen) {
                val completedSetup = hasUsageAccess(this)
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
        val isDefaultApp = isDefaultAppScreen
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

    private fun getForegroundApp(): ForegroundApp? = lastAccessibilityForeground

    /**
     * Setup was already completed but we are no longer the default launcher — the child switched away.
     * We cannot block the switch itself using only the default-launcher + usage-access permissions, so
     * make it pointless: re-open the system Home-app chooser so they are forced to set us back. The
     * caller throttles this. We temporarily allow Settings so our own chooser is not self-blocked.
     */
    private fun forceResetDefaultLauncher() {
        // No-op: this branch intentionally leaves the OEM launcher as Home.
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

        // 1. Close the visible surface immediately using public Accessibility APIs. This is the
        // fastest portable route on Samsung, Vivo, Oplus, Xiaomi and stock Android. The previous
        // hidden StatusBarManager reflection is denied on modern Android and its repeated failures
        // added visible latency before the app task was restored.
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            android.util.Log.i("SettingsBlocker", "Immediate Accessibility dismissal fired for $pkg/$cls")
        } catch (e: Exception) {
            android.util.Log.w("SettingsBlocker", "Immediate Accessibility dismissal failed", e)
        }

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
        val needsTaskSanitization = isDefaultApp || isPlayStore ||
                lowerCls.contains("appinfo") ||
                lowerCls.contains("installedappdetails") ||
                lowerCls.contains("manageapplications") ||
                lowerCls.contains("specialaccess") ||
                lowerCls.contains("special_access") ||
                lowerCls.contains("deviceadmin") ||
                lowerCls.contains("device_admin") ||
                lowerCls.contains("uninstall")

        if (lowerPkg == "com.android.vending") {
            clearPlayStoreTaskStackIfThrottled(now)
        } else if (needsTaskSanitization && isSettingsTarget &&
            now - lastSettingsTaskClearMs > SETTINGS_TASK_CLEAR_THROTTLE_MS
        ) {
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
        private const val ACCESSIBILITY_EVENT_DEBOUNCE_MS = 40L
        private const val HOME_ROLE_UI_OBSERVATION_CACHE_MS = 1_000L
        private const val SETUP_NAVIGATION_RESTORE_DEBOUNCE_MS = 100L
        private const val UNINSTALL_INSPECTION_THROTTLE_MS = 80L
        private const val OWN_UNINSTALL_DISMISS_THROTTLE_MS = 250L
        private const val MAX_UNINSTALL_DIALOG_NODES = 120
        private const val MAX_POWER_MENU_NODES = 160
        private const val POWER_MENU_INTERCEPT_DEBOUNCE_MS = 5_000L
        private val POWER_MENU_SYSTEM_UI_PACKAGES = setOf(
            "com.samsung.android.systemui",
            "com.miui.systemui",
            "com.huawei.systemui",
            "com.oplus.systemui",
            "com.coloros.systemui",
            "com.vivo.systemui",
            "com.transsion.systemui",
        )
        private val POWER_MENU_RESOURCE_HINTS = listOf(
            "global_actions_container",
            "global_actions_view",
            "global_actions_grid",
            "global_actions_dialog",
            "globalactions",
            "power_menu",
            "power_options",
            "shutdown_view",
            "shutdown_menu",
            "reboot_view",
            "oplus_shutdown_view",
        )
        private val POWER_MENU_WORD_HINTS = listOf(
            // English and common OEM wording
            "restart", "reboot", "power off", "power it off", "shut down", "shutdown", "switch off", "turn off",
            // Hindi, Spanish, Portuguese, French, German, Indonesian
            "रीस्टार्ट", "पुनः आरंभ", "पावर ऑफ", "बंद करें",
            "reiniciar", "apagar", "redémarrer", "éteindre", "neu starten", "ausschalten", "mulai ulang", "matikan",
            // Russian, Arabic, Chinese, Japanese, Korean
            "перезагруз", "выключ", "إعادة التشغيل", "إيقاف التشغيل", "重启", "重新启动", "关机", "再起動", "電源を切る", "다시 시작", "전원 끄기",
        )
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
        private const val SETUP_FLOW_PREFS = "combined_setup_flow"
        private const val KEY_HOME_ROLE_ALLOWED_UNTIL = "home_role_allowed_until"
        private const val KEY_HOME_ROLE_HANDOFF_UNTIL = "home_role_handoff_until"

        @Volatile
        var allowSettingsUntilMs: Long = 0L

        @Volatile
        var allowOtherAppInfoUntilMs: Long = 0L

        @Volatile
        var allowOtherUninstallUntilMs: Long = 0L

        @Volatile
        var suppressNoticeUntilMs: Long = 0L

        /** Opens a narrow cross-process window for the Home-role chooser we are about to launch. */
        @JvmStatic
        fun allowExpectedHomeRoleSelection(context: Context, durationMs: Long = 300_000L) {
            val now = System.currentTimeMillis()
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(SETUP_FLOW_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_HOME_ROLE_ALLOWED_UNTIL, now + durationMs)
                // Android can resume the newly selected Home activity more than once while the
                // RoleManager result is returning. During this short window ArrowPuzzleActivity
                // remains the sole owner of setup completion, preventing duplicate app handoffs.
                .putLong(KEY_HOME_ROLE_HANDOFF_UNTIL, now + HOME_ROLE_HANDOFF_GUARD_MS)
                .commit()
        }

        @JvmStatic
        fun isHomeRoleSelectionHandoffActive(context: Context): Boolean {
            val until = context.createDeviceProtectedStorageContext()
                .getSharedPreferences(SETUP_FLOW_PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_HOME_ROLE_HANDOFF_UNTIL, 0L)
            return System.currentTimeMillis() < until
        }

        @JvmStatic
        fun isHomeRoleSelectionRequestActive(context: Context): Boolean {
            if (context.isDefaultLauncher()) return false
            val until = context.createDeviceProtectedStorageContext()
                .getSharedPreferences(SETUP_FLOW_PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_HOME_ROLE_ALLOWED_UNTIL, 0L)
            return System.currentTimeMillis() < until
        }

        @JvmStatic
        fun clearExpectedHomeRoleSelection(context: Context) {
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(SETUP_FLOW_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_HOME_ROLE_ALLOWED_UNTIL)
                .commit()
        }

        private fun isExpectedHomeRoleSelection(
            context: Context,
            packageName: String,
            className: String,
        ): Boolean {
            // Simple state rule for combined setup:
            // Accessibility enabled + our launcher not selected => let Android's Home chooser run.
            // The instant our launcher becomes Home this returns false, so PermissionController and
            // default-app screens go back through the normal Settings/uninstall protection paths.
            if (!hasUsageAccess(context) || context.isDefaultLauncher()) return false
            val lowerPackage = packageName.lowercase()
            val requestActive = isHomeRoleSelectionRequestActive(context)
            val isSettingsHost = lowerPackage == "com.android.settings" ||
                lowerPackage.startsWith("com.android.settings.") ||
                lowerPackage.endsWith(".settings") ||
                lowerPackage.contains(".settings.")
            return lowerPackage.contains("permissioncontroller") ||
                isDefaultAppPicker(className, packageName) ||
                // Some OEMs transition through a generic Settings FrameLayout while Android's
                // RoleManager chooser owns the foreground. This exception exists only for the
                // persisted request window and is cleared as soon as the chooser returns.
                (requestActive && isSettingsHost)
        }

        // Timestamp of the last Usage Access launch, used to debounce concurrent launches.
        // Multiple independent paths (ArrowPuzzleActivity onboarding poll, LawnchairLauncher.onResume
        // once the OS brings it forward as HOME, and UnlockAdReceiver) all tried to open Usage Access
        // the instant the app became default launcher, producing 2-3 concurrent launches that thrashed
        // the task stack and let aggressive OEMs restore the system Home task. All callers now go
        // through requestUsageAccessLaunch(), which enforces a single launch per debounce window.
        @Volatile
        var lastUsageAccessLaunchMs: Long = 0L

        /** True while the OEM accessibility walkthrough is already playing in PiP. */
        @Volatile
        var isAccessibilityGuideActive: Boolean = false

        /**
         * When true, the kid is in the "grant Usage Access" step of onboarding.
         * Any navigation away from the Usage Access settings screen (Home, Back, Recents)
         * is intercepted and the kid is immediately bounced back to the Usage Access screen.
         * Cleared automatically once Usage Access is granted.
         */
        @Volatile
        var isUsageAccessLockActive: Boolean = false

        const val USAGE_ACCESS_LAUNCH_DEBOUNCE_MS = 2500L
        private const val HOME_ROLE_HANDOFF_GUARD_MS = 3_000L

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
            // This variant is an Accessibility controller, not the device's Home app. Returning
            // LawnchairLauncher after setup used to start Quickstep without a HOME activity to
            // resolve, crash the process, and leave the user inside Settings. Always return to the
            // app/controller activity; it owns both setup and the post-setup app experience.
            return app.lawnchair.LawnchairApp.instance.guideActivityClass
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
                    // Step 1: move the caller's exact task (when called by an Activity), or an
                    // existing target task, to the front. Matching the task id first matters when
                    // the task base is a launcher alias rather than targetCls.name.
                    var movedToFront = false
                    try {
                        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                        val callerTaskId = (context as? android.app.Activity)?.taskId
                        for (task in am.appTasks ?: emptyList()) {
                            val base = task.taskInfo.baseActivity?.className ?: continue
                            val top = task.taskInfo.topActivity?.className
                            if ((callerTaskId != null && task.taskInfo.id == callerTaskId) ||
                                base == targetCls.name || top == targetCls.name) {
                                task.moveToFront()
                                movedToFront = true
                                android.util.Log.i("SettingsBlocker", "moveToFront() succeeded for task: ${task.taskInfo.id}/$base")
                                break
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("SettingsBlocker", "moveToFront() failed: ${e.message}")
                    }
                    var fallbackStarted = false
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
                            fallbackStarted = true
                            android.util.Log.i("SettingsBlocker", "startActivity(REORDER_TO_FRONT) fired as backup")
                        } catch (e2: Exception) {
                            android.util.Log.w("SettingsBlocker", "startActivity(REORDER_TO_FRONT) also failed: ${e2.message}")
                        }
                    }
                    if (!movedToFront && !fallbackStarted) {
                        // Step 3: Original CLEAR_TASK intent — works on Samsung/stock Android
                        // ONLY use if moveToFront() failed (task may not exist yet, e.g. fresh install).
                        // On Oplus this is blocked from Service, but on Samsung it works fine.
                        // Do NOT fire this after either prior strategy succeeded. The old code fired
                        // REORDER_TO_FRONT and CLEAR_TASK back-to-back, which created the visible
                        // two/three-open loop after selecting the Home role.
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
        fun requestUsageAccessLaunch(
            context: Context,
            requireDefault: Boolean = true,
            forceGuideRetry: Boolean = false,
        ): Boolean {
            start(context)
            val now = System.currentTimeMillis()
            if (hasUsageAccess(context)) {
                android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: skip, accessibility already enabled")
                return false
            }
            if (isAccessibilityGuideActive) {
                if (forceGuideRetry) {
                    // The tutorial is already alive in PiP. A real button tap should reopen only
                    // Accessibility Settings; starting the guide activity again expands PiP back to
                    // full screen on several OEMs before Settings appears.
                    android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: opening Settings beside active PiP guide")
                    reopenAccessibilitySettings(context)
                    return true
                }
                android.util.Log.i("SettingsBlocker", "requestUsageAccessLaunch: skip, PiP guide already active")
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

        private fun reopenAccessibilitySettings(context: Context) {
            allowSettingsTemporarily(60_000L)
            try {
                context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_NO_HISTORY or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                })
            } catch (accessibilityError: Exception) {
                android.util.Log.w("SettingsBlocker", "Unable to reopen Accessibility Settings", accessibilityError)
                try {
                    context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_HISTORY or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    })
                } catch (_: Exception) {}
            }
        }

        private fun launchUsageAccessIntent(context: Context) {
            allowSettingsTemporarily(60_000L)
            android.util.Log.i("SettingsBlocker", "launchUsageAccessIntent: opening accessibility PiP guide")
            try {
                isAccessibilityGuideActive = true
                val intent = Intent().apply {
                    setClassName(
                        context.packageName,
                        "app.lawnchair.game.AccessibilityPermissionGuideActivity",
                    )
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                }
                context.startActivity(intent)
            } catch (guideError: Exception) {
                isAccessibilityGuideActive = false
                android.util.Log.w("SettingsBlocker", "PiP guide unavailable; using Settings fallback", guideError)
                try {
                    val fallbackIntent = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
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
            if (aliveInstance != null) return true
            return try {
                val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as
                    android.view.accessibility.AccessibilityManager
                manager.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
                ).any { info ->
                    val serviceInfo = info.resolveInfo?.serviceInfo
                    serviceInfo?.packageName == context.packageName &&
                        serviceInfo.name == SettingsBlockerService::class.java.name
                }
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
        fun isMonitorAlive(): Boolean = aliveInstance != null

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
            // Android exclusively owns the AccessibilityService binding. If it is already bound,
            // synchronously re-arm our in-process watchdog and inspect the foreground immediately.
            // If it is not bound yet, onServiceConnected() performs the same work as soon as Android
            // reconnects it; attempting startService() here would be both ineffective and restricted.
            aliveInstance?.let { service ->
                service.ensureMonitoringHealthy()
                service.handler.post {
                    android.util.Log.i("SettingsBlockerService", "Running immediate foreground check after unlock")
                    service.checkAndBlockSettings()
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
            if (!hasUsageAccess(context)) {
                android.util.Log.w("SettingsBlockerService", "Accessibility service is not enabled")
            }
        }

        @JvmStatic
        fun stopMonitorNow(context: Context) {
            android.util.Log.i("SettingsBlockerService", "Protection actions disabled; accessibility binding retained")
        }

        @JvmStatic
        fun stop(context: Context) {
            // Android owns the AccessibilityService lifecycle.
        }
    }
}
