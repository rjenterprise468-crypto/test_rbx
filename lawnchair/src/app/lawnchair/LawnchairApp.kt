/*
 * Copyright 2021, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.lawnchair.backup.LawnchairBackup
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.ui.ModalBottomSheetContent
import app.lawnchair.ui.preferences.destinations.openAppInfo
import app.lawnchair.util.isDefaultLauncher
import app.lawnchair.util.restartLauncher
import app.lawnchair.util.unsafeLazy
import app.lawnchair.views.ComposeBottomSheet
import com.android.launcher3.BuildConfig
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.quickstep.RecentsActivity
import com.android.systemui.shared.system.QuickStepContract
import java.io.File

abstract class LawnchairApp : Application() {
    abstract val guideActivityClass: Class<out Activity>
    abstract val paymentActivityClass: Class<out Activity>

    private val compatible = Build.VERSION.SDK_INT in BuildConfig.QUICKSTEP_MIN_SDK..BuildConfig.QUICKSTEP_MAX_SDK
    private val isRecentsComponent: Boolean by unsafeLazy { checkRecentsComponent() }
    private val recentsEnabled: Boolean get() = compatible && isRecentsComponent
    private val isAtleastT = Utilities.ATLEAST_T
    // NOTE: LawnchairAccessibilityService was never declared in AndroidManifest.xml, so Android could
    // never bind it — it never ran and this was always null. The blocker therefore always relied on the
    // SettingsBlockerService poll (default-launcher + usage-access permissions only). The dead service
    // has been removed; this field is kept (as the base type) so existing null-safe
    // `accessibilityService?.performGlobalAction(...)` call sites keep compiling and behave exactly as
    // before (no-op). Do not reintroduce an accessibility dependency.
    internal var accessibilityService: android.accessibilityservice.AccessibilityService? = null
    @Volatile private var nonCriticalSdkInitializationScheduled = false
    private var directBootUnlockReceiver: android.content.BroadcastReceiver? = null
    val isVibrateOnIconAnimation: Boolean by unsafeLazy { getSystemUiBoolean("config_vibrateOnIconAnimation", false) }

    private class AdSafetyBridge(private val act: Activity) {
        @android.webkit.JavascriptInterface
        fun closeAd() {
            Log.e("LawnchairApp", "AdSafetyBridge: Close invoked from ad WebView — finishing AdActivity")
            act.runOnUiThread {
                if (!act.isFinishing && !act.isDestroyed) {
                    act.finish()
                }
            }
        }
    }

    override fun attachBaseContext(base: Context) {
        val config = base.resources.configuration
        val newContext = if (config.fontScale != 1.0f) {
            val newConfig = android.content.res.Configuration(config).apply { fontScale = 1.0f }
            base.createConfigurationContext(newConfig)
        } else {
            base
        }
        super.attachBaseContext(newContext)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        if (newConfig.fontScale != 1.0f) {
            newConfig.fontScale = 1.0f
        }
        super.onConfigurationChanged(newConfig)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // The :direct_boot process exists only to receive the pre-unlock boot signal and launch an
        // already-required paywall at first unlock. Keep it free of CE storage and heavy SDK work.
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) getProcessName() else ""
        // PaymentActivity shares the already-warm Accessibility process for sub-second display,
        // while Razorpay's CheckoutActivity is declared by the SDK in the normal app process.
        // Chromium requires every process to use a distinct WebView data directory. Setting the
        // suffix is metadata-only (it does not create or warm a WebView), so it preserves the fast
        // paywall path while preventing the second-process Razorpay crash.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            processName.endsWith(":direct_boot_service")
        ) {
            try {
                android.webkit.WebView.setDataDirectorySuffix("direct_boot_service")
                Log.i(TAG, "Isolated WebView directory configured for payment service process")
            } catch (e: IllegalStateException) {
                // A WebView provider was initialized unexpectedly before Application.onCreate.
                // Keep the process alive and emit a precise diagnostic instead of crashing here.
                Log.e(TAG, "WebView directory isolation was configured too late", e)
            }
        }
        val userManager = getSystemService(Context.USER_SERVICE) as? UserManager
        if (processName.endsWith(":direct_boot") || processName.endsWith(":direct_boot_service")) {
            // Some OEMs (observed on Oplus) start a direct-boot manifest receiver promptly but
            // postpone its manifest USER_UNLOCKED delivery behind a long system broadcast queue.
            // Register while this pre-warmed process is already alive so unlock is handled at the
            // front of the normal dynamic-receiver path instead.
            directBootUnlockReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    Log.i(TAG, "Direct Boot in-process unlock callback: ${intent.action}")
                    app.lawnchair.monetization.DirectBootPaymentReceiver().onReceive(context, intent)
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(directBootUnlockReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(directBootUnlockReceiver, filter)
            }
            Log.i(TAG, "Direct Boot component process ready; userUnlocked=${userManager?.isUserUnlocked}")
            return
        }
        // Backfill/mirror state for users upgrading from a build that only used credential storage.
        app.lawnchair.monetization.PaymentManager.syncDirectBootPaywallState(this)
        app.lawnchair.monetization.AdMobManager.configure(app.lawnchair.monetization.LauncherAdEnvironment)
        QuickStepContract.sRecentsDisabled = !recentsEnabled
        // Keep cold-start security work ahead of SDK initialisation. On real Oplus hardware WebView,
        // Mobile Ads and Firebase added ~17 seconds before Android could complete Accessibility
        // binding after reboot. None of them is required to block Settings/uninstall or restore a
        // mandatory paywall, so initialise them only after the service/activity launch queue settles.
        app.lawnchair.config.RemoteConfigManager.initialize(
            context = this,
            onCachedConfigReady = {
                try {
                    app.lawnchair.monetization.PaymentManager.syncAppDrawerIconVisibility(this)
                    app.lawnchair.ui.SettingsBlockerService.ensureProcessMonitor(this)
                } catch (e: Exception) {
                    Log.w(TAG, "Earliest settings monitor startup failed", e)
                }
            },
        )
        com.android.launcher3.util.Executors.MODEL_EXECUTOR.execute {
            try {
                getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
            } catch (_: Exception) {}
        }

        try {
            val unlockFilter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                app.lawnchair.monetization.UnlockAdReceiver(),
                unlockFilter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
            android.util.Log.e("UnlockAdReceiver", "Successfully registered UnlockAdReceiver on Application context with RECEIVER_EXPORTED")
        } catch (e: Exception) {
            android.util.Log.e("UnlockAdReceiver", "Error registering UnlockAdReceiver on Application context", e)
        }

        val captureActivities = mutableSetOf<Activity>()
        val captureHandler = android.os.Handler(android.os.Looper.getMainLooper())
        app.lawnchair.config.RemoteConfigManager.addListener {
            captureHandler.post {
                app.lawnchair.monetization.PaymentManager.syncAppDrawerIconVisibility(this)
                captureActivities.forEach { activity ->
                    app.lawnchair.config.RemoteConfigManager.applyScreenCapturePolicy(activity.window)
                }
            }
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private fun isAdSdkActivity(activity: Activity): Boolean {
                val className = activity.javaClass.name
                return className.contains("AdActivity") || className.contains("ads.mobile.sdk")
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                captureActivities.add(activity)
                app.lawnchair.config.RemoteConfigManager.applyScreenCapturePolicy(activity.window)

                if (isAdSdkActivity(activity)) {
                    Log.e(TAG, "AdActivity created: ${activity.javaClass.name}")
                    dumpGraphicsAndCodecLogs("AdActivityCreated")
                    setupAdActivitySafety(activity)
                }
            }

            override fun onActivityStarted(activity: Activity) {
                // A mandatory paywall must draw before Firebase, ads and WebView initialization.
                // PaymentActivity performs network/payment setup only after user interaction.
                if (!paymentActivityClass.isInstance(activity)) {
                    scheduleNonCriticalSdkInitialization()
                }
                app.lawnchair.ui.SettingsBlockerService.ensureProcessMonitor(activity)
                app.lawnchair.config.RemoteConfigManager.applyScreenCapturePolicy(activity.window)
            }
            override fun onActivityResumed(activity: Activity) {
                app.lawnchair.ui.SettingsBlockerService.ensureProcessMonitor(activity)
                app.lawnchair.config.RemoteConfigManager.applyScreenCapturePolicy(activity.window)
                currentForegroundActivity = activity
                app.lawnchair.monetization.AdMobManager.updateForegroundActivity(activity)
                app.lawnchair.monetization.AdMobManager.onActivityResumed(activity)

                if (activity !is app.lawnchair.LawnchairLauncher && !app.lawnchair.LawnchairApp.instance.guideActivityClass.isInstance(activity)) {
                    app.lawnchair.monetization.CctHelper.handleActivityResume(activity)
                }

                if (isAdSdkActivity(activity)) {
                    Log.e(TAG, "AdActivity resumed: ${activity.javaClass.name}")
                    dumpGraphicsAndCodecLogs("AdActivityResumed")
                    setupAdActivitySafety(activity)
                }
            }
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                captureActivities.remove(activity)
                if (currentForegroundActivity == activity) {
                    currentForegroundActivity = null
                    app.lawnchair.monetization.AdMobManager.updateForegroundActivity(null)
                }
            }

            /**
             * Protects the user against frozen or unclosable ads:
             * 1. Intercepts hardware Back key so ads cannot disable the Back button via AFMA
             * 2. Polyfills Object.prototype.listen to prevent Google's countdown_close JS from crashing
             * 3. Attaches a capture-phase click handler so tapping 'Close' triggers AFMA dismiss immediately
             */
            private fun setupAdActivitySafety(activity: Activity) {
                try {
                    val window = activity.window ?: return
                    val originalCallback = window.callback
                    if (originalCallback != null) {
                        window.callback = object : android.view.Window.Callback by originalCallback {
                            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                                    Log.e(TAG, "Hardware Back button blocked on AdActivity — interstitial cannot be dismissed via back")
                                    return true
                                }
                                return originalCallback.dispatchKeyEvent(event)
                            }
                        }
                    }

                    if (activity is androidx.activity.ComponentActivity) {
                        activity.onBackPressedDispatcher.addCallback(activity, object : androidx.activity.OnBackPressedCallback(true) {
                            override fun handleOnBackPressed() {
                                Log.e(TAG, "onBackPressedDispatcher blocked on AdActivity — interstitial cannot be dismissed via back")
                                // Intentionally no-op: completely blocks exit (PopScope canPop: false equivalent)
                            }
                        })
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        try {
                            activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                                android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                                android.window.OnBackInvokedCallback {
                                    Log.e(TAG, "onBackInvokedDispatcher blocked system gesture on AdActivity — interstitial cannot be bypassed")
                                    // Intentionally no-op: blocks predictive back gesture on modern Samsung / Android 14+
                                }
                            )
                        } catch (e: Exception) {
                            Log.e(TAG, "Error registering onBackInvokedDispatcher on AdActivity: ${e.message}")
                        }
                    }

                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    val delays = longArrayOf(300L, 1200L, 2500L)
                    for (delay in delays) {
                        mainHandler.postDelayed({
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                injectAdScriptFix(activity)
                            }
                        }, delay)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error setting up AdActivity safety: ${e.message}")
                }
            }

            private val configuredWebViews = java.util.WeakHashMap<android.webkit.WebView, Boolean>()

            private fun injectAdScriptFix(activity: Activity) {
                try {
                    val decorView = activity.window?.decorView as? android.view.ViewGroup ?: return
                    injectWebViewFixRecursive(activity, decorView)
                } catch (e: Exception) {
                    Log.e(TAG, "Error injecting ad script fix: ${e.message}")
                }
            }

            private fun injectWebViewFixRecursive(activity: Activity, viewGroup: android.view.ViewGroup) {
                for (i in 0 until viewGroup.childCount) {
                    val child = viewGroup.getChildAt(i)
                    // Fix SurfaceView z-ordering for video ads — ensures video surface
                    // draws above the window layer instead of behind it (black screen fix)
                    if (child is android.view.SurfaceView) {
                        try {
                            child.setZOrderOnTop(true)
                            child.setZOrderMediaOverlay(true)
                            Log.e(TAG, "Fixed SurfaceView z-ordering for ad video: ${child.javaClass.name}")
                        } catch (e: Exception) {
                            Log.e(TAG, "Error fixing SurfaceView z-order: ${e.message}")
                        }
                    }
                    if (child is android.webkit.WebView) {
                        val alreadyConfigured = configuredWebViews[child] == true
                        if (!alreadyConfigured) {
                            try {
                                child.settings.mediaPlaybackRequiresUserGesture = false
                                child.settings.domStorageEnabled = true
                                child.settings.databaseEnabled = true
                                child.addJavascriptInterface(AdSafetyBridge(activity), "LawnchairBridge")
                                configuredWebViews[child] = true
                            } catch (e: Exception) {
                                Log.e(TAG, "Error configuring ad WebView settings/bridge: ${e.message}")
                            }
                        }

                        val jsFix = """
                            (function() {
                                if (!Object.prototype.listen) {
                                    Object.defineProperty(Object.prototype, 'listen', {
                                        value: function(fn) {
                                            try {
                                                var target = this.element || this.view || this;
                                                if (target && target.addEventListener) {
                                                    target.addEventListener('click', fn);
                                                }
                                            } catch(e) {}
                                            return this;
                                        },
                                        configurable: true,
                                        writable: true
                                    });
                                }

                                if (window.__ad_safety_installed) return;
                                window.__ad_safety_installed = true;

                                document.addEventListener('click', function(e) {
                                    var el = e.target;
                                    while (el && el !== document.body) {
                                        var text = (el.innerText || el.textContent || '').trim().toLowerCase();
                                        var cls = (el.className || '').toString().toLowerCase();
                                        var elId = (el.id || '').toLowerCase();
                                        if (text === 'close' || cls.indexOf('close') !== -1 || elId.indexOf('close') !== -1) {
                                            console.log('Close button tapped — triggering dismiss');
                                            if (window.LawnchairBridge && window.LawnchairBridge.closeAd) {
                                                window.LawnchairBridge.closeAd();
                                            }
                                            if (window.AFMA_Communicator && window.AFMA_Communicator.sendMessage) {
                                                window.AFMA_Communicator.sendMessage('close');
                                            }
                                            break;
                                        }
                                        el = el.parentElement;
                                    }
                                }, true);
                            })();
                        """.trimIndent()
                        child.evaluateJavascript(jsFix, null)
                        Log.e(TAG, "Ad WebView safety fix & bridge attached successfully")
                    } else if (child is android.view.ViewGroup) {
                        injectWebViewFixRecursive(activity, child)
                    }
                }
            }

            /**
             * Dumps recent logcat messages related to MediaCodec, SurfaceView, GLES,
             * and Chromium to identify video decoding and surface compositing failures.
             */
            private fun dumpGraphicsAndCodecLogs(reason: String) {
                Thread {
                    try {
                        val process = Runtime.getRuntime().exec(
                            arrayOf("logcat", "-d", "-t", "80", "-v", "brief")
                        )
                        val reader = java.io.BufferedReader(java.io.InputStreamReader(process.inputStream))
                        val pattern = java.util.regex.Pattern.compile(
                            "(MediaCodec|SurfaceView|GLES|OpenGLRenderer|IMGSRV|chromium|cr_media|cr_Compositor|Gralloc|EGL)",
                            java.util.regex.Pattern.CASE_INSENSITIVE
                        )
                        reader.forEachLine { line ->
                            if (pattern.matcher(line).find() && (line.contains("E ") || line.contains("W ") || line.contains("F "))) {
                                Log.e("AdDiagnostics", "[$reason] $line")
                            }
                        }
                    } catch (e: Exception) {
                        Log.d("AdDiagnostics", "Error reading logcat: ${e.message}")
                    }
                }.start()
            }
        })
        if (!app.lawnchair.monetization.PaymentManager.isPaymentDone(this) &&
            app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(this)) {
            app.lawnchair.ui.SettingsBlockerService.start(this)
        }
    }

    private fun scheduleNonCriticalSdkInitialization() {
        if (nonCriticalSdkInitializationScheduled) return
        synchronized(this) {
            if (nonCriticalSdkInitializationScheduled) return
            nonCriticalSdkInitializationScheduled = true
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                com.google.firebase.FirebaseApp.initializeApp(this)
            } catch (_: Exception) {}
            app.lawnchair.analytics.FirestoreAnalyticsTracker.trackAppOpen(this)
            app.lawnchair.analytics.FirestoreAnalyticsTracker.retryPendingPaymentUpload(this)
            app.lawnchair.monetization.AdMobManager.initialize(this)
            if (BuildConfig.DEBUG) {
                try {
                    android.webkit.WebView.setWebContentsDebuggingEnabled(true)
                } catch (_: Exception) {}
            }
        }, NON_CRITICAL_SDK_START_DELAY_MS)
    }

    fun onLauncherAppStateCreated() {
        registerActivityLifecycleCallbacks(activityHandler)
    }

    fun restart(recreateLauncher: Boolean = true) {
        if (recreateLauncher) {
            activityHandler.finishAll()
        } else {
            restartLauncher(this)
        }
    }

    fun renameRestoredDb(dbName: String) {
        val restoredDbFile = getDatabasePath(LawnchairBackup.RESTORED_DB_FILE_NAME)
        if (!restoredDbFile.exists()) return
        val dbFile = getDatabasePath(dbName)
        restoredDbFile.renameTo(dbFile)
    }

    fun migrateDbName(dbName: String) {
        val dbFile = getDatabasePath(dbName)
        if (dbFile.exists()) return
        val prefs = PreferenceManager.INSTANCE.get(this)
        val dbJournalFile = getJournalFile(dbFile)
        val oldDbSlot = prefs.sp.getString("pref_currentDbSlot", "a")
        val oldDbName = if (oldDbSlot == "a") "launcher.db" else "launcher.db_b"
        val oldDbFile = getDatabasePath(oldDbName)
        val oldDbJournalFile = getJournalFile(oldDbFile)
        if (oldDbFile.exists()) {
            oldDbFile.copyTo(dbFile)
            oldDbJournalFile.copyTo(dbJournalFile)
            oldDbFile.delete()
            oldDbJournalFile.delete()
        }
    }

    fun cleanUpDatabases() {
        val idp = InvariantDeviceProfile.INSTANCE.get(this)
        val dbName = idp.dbFile
        val dbFile = getDatabasePath(dbName)
        dbFile?.parentFile?.listFiles()?.forEach { file ->
            val name = file.name
            if (name.startsWith("launcher") && !name.startsWith(dbName)) {
                file.delete()
            }
        }
    }

    private fun getJournalFile(file: File): File =
        File(file.parentFile, "${file.name}-journal")

    private fun getSystemUiBoolean(resName: String, fallback: Boolean): Boolean {
        val systemUiPackage = "com.android.systemui"
        val res = packageManager.getResourcesForApplication(systemUiPackage)

        @SuppressLint("DiscouragedApi")
        val resId = res.getIdentifier(resName, "bool", systemUiPackage)
        if (resId == 0) {
            return fallback
        }
        return res.getBoolean(resId)
    }

    private val activityHandler = object : ActivityLifecycleCallbacks {
        private val activities = HashSet<Activity>()
        private var foregroundActivity: Activity? = null

        fun finishAll() {
            HashSet(activities).forEach { it.finish() }
        }

        override fun onActivityPaused(activity: Activity) {}

        override fun onActivityResumed(activity: Activity) {
            foregroundActivity = activity
        }

        override fun onActivityStarted(activity: Activity) {}

        override fun onActivityDestroyed(activity: Activity) {
            if (activity == foregroundActivity) foregroundActivity = null
            activities.remove(activity)
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityStopped(activity: Activity) {}

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            activities.add(activity)
        }
    }

    private fun checkRecentsComponent(): Boolean {
        @SuppressLint("DiscouragedApi")
        val resId = resources.getIdentifier("config_recentsComponentName", "string", "android")
        if (resId == 0) {
            Log.d(TAG, "config_recentsComponentName not found, disabling recents")
            return false
        }

        val recentsComponent = ComponentName.unflattenFromString(resources.getString(resId))
        if (recentsComponent == null) {
            Log.d(TAG, "config_recentsComponentName is empty, disabling recents")
            return false
        }

        val isRecentsComponent = recentsComponent.packageName == packageName &&
            recentsComponent.className == RecentsActivity::class.java.name
        if (!isRecentsComponent) {
            Log.d(TAG, "config_recentsComponentName ($recentsComponent) is not Lawnchair, disabling recents")
            return false
        }

        return true
    }

    fun isAccessibilityServiceBound(): Boolean = accessibilityService != null

    fun performGlobalAction(action: Int): Boolean {
        return accessibilityService?.performGlobalAction(action) ?: run {
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .let(::startActivity)
            false
        }
    }

    companion object {
        private const val TAG = "LawnchairApp"
        private const val NON_CRITICAL_SDK_START_DELAY_MS = 2_000L

        @JvmStatic
        lateinit var instance: LawnchairApp
            private set

        @JvmStatic
        val isRecentsEnabled: Boolean get() = instance.recentsEnabled

        @JvmStatic
        val isAtleastT: Boolean get() = instance.isAtleastT

        fun Launcher.showQuickstepWarningIfNecessary() {
            val launcher = this
            if (!lawnchairApp.isRecentsComponent || isRecentsEnabled) return
            ComposeBottomSheet.show(this) {
                ModalBottomSheetContent(
                    title = { Text(text = stringResource(id = R.string.quickstep_incompatible)) },
                    text = {
                        val description = stringResource(
                            id = R.string.quickstep_incompatible_description,
                            stringResource(id = R.string.derived_app_name),
                            Build.VERSION.RELEASE,
                        )
                        Text(text = description)
                    },
                    buttons = {
                        OutlinedButton(
                            onClick = {
                                openAppInfo(launcher)
                                close(true)
                            },
                        ) {
                            Text(text = stringResource(id = R.string.app_info_drop_target_label))
                        }
                        Spacer(modifier = Modifier.requiredWidth(8.dp))
                        Button(
                            onClick = { close(true) },
                        ) {
                            Text(text = stringResource(id = android.R.string.ok))
                        }
                    },
                )
            }
        }

        @JvmStatic
        var currentForegroundActivity: Activity? = null

        fun getUriForFile(context: Context, file: File): Uri {
            return FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
        }
    }
}

val Context.lawnchairApp get() = applicationContext as LawnchairApp
