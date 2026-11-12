/*
 * Copyright 2022, Lawnchair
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

import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.core.app.ActivityCompat
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import app.lawnchair.LawnchairApp.Companion.showQuickstepWarningIfNecessary
import app.lawnchair.compat.LawnchairQuickstepCompat
import app.lawnchair.factory.LawnchairWidgetHolder
import app.lawnchair.gestures.GestureController
import app.lawnchair.gestures.VerticalSwipeTouchController
import app.lawnchair.gestures.config.GestureHandlerConfig
import app.lawnchair.nexuslauncher.OverlayCallbackImpl
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.root.RootHelperManager
import app.lawnchair.root.RootNotAvailableException
import app.lawnchair.theme.ThemeProvider
import app.lawnchair.ui.popup.LawnchairShortcut
import app.lawnchair.monetization.AdPoolManager
import app.lawnchair.monetization.CctHelper
import app.lawnchair.monetization.UnlockAdReceiver
import app.lawnchair.ui.SettingsBlockerService
import kotlin.random.Random
import android.content.IntentFilter
import app.lawnchair.util.getThemedIconPacksInstalled
import app.lawnchair.util.isDefaultLauncher
import app.lawnchair.util.unsafeLazy
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.BaseActivity
import com.android.launcher3.BubbleTextView
import com.android.launcher3.GestureNavContract
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.uioverrides.states.AllAppsState
import com.android.launcher3.uioverrides.states.OverviewState
import com.android.launcher3.util.ActivityOptionsWrapper
import com.android.launcher3.util.Executors
import com.android.launcher3.util.RunnableList
import com.android.launcher3.util.SystemUiController.UI_STATE_BASE_WINDOW
import com.android.launcher3.util.Themes
import com.android.launcher3.util.TouchController
import com.android.launcher3.views.ComposeInitializer
import com.android.launcher3.views.FloatingSurfaceView
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.RoundedCornerEnforcement
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.shared.system.QuickStepContract
import com.kieronquinn.app.smartspacer.sdk.client.SmartspacerClient
import com.patrykmichalik.opto.core.firstBlocking
import com.patrykmichalik.opto.core.onEach
import dev.kdrag0n.monet.theme.ColorScheme
import java.util.stream.Stream
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class LawnchairLauncher :
    QuickstepLauncher(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ActivityResultRegistryOwner,
    OnBackPressedDispatcherOwner {

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val defaultOverlay by unsafeLazy { OverlayCallbackImpl(this) }
    private val prefs by unsafeLazy { PreferenceManager.getInstance(this) }
    private val preferenceManager2 by unsafeLazy { PreferenceManager2.getInstance(this) }
    private val insetsController by unsafeLazy { WindowInsetsControllerCompat(launcher.window, rootView) }
    private val themeProvider by unsafeLazy { ThemeProvider.INSTANCE.get(this) }
    private val noStatusBarStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            insetsController.show(WindowInsetsCompat.Type.statusBars())
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {
            insetsController.show(WindowInsetsCompat.Type.statusBars())
        }
    }
    private val rememberPositionStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            if (toState is AllAppsState) {
                mAppsView.activeRecyclerView.restoreScrollPosition()
            }
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {}
    }
    private val defaultLauncherButtonStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionStart(toState: LauncherState) {
            if (toState != LauncherState.NORMAL) {
                defaultLauncherButton?.visibility = View.GONE
            }
        }
        override fun onStateTransitionComplete(finalState: LauncherState) {
            if (finalState == LauncherState.NORMAL && !isDefaultLauncher()) {
                defaultLauncherButton?.visibility = View.VISIBLE
            }
        }
    }
    private val configListener: (Boolean) -> Unit = { isMarketing ->
        if (isMarketing) {
            runOnUiThread {
                if (LawnchairApp.currentForegroundActivity is app.lawnchair.game.ArrowPuzzleActivity ||
                    app.lawnchair.monetization.CctHelper.isCctOpen ||
                    app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
                    app.lawnchair.monetization.AdMobManager.isAdClickGraceActive()) {
                    return@runOnUiThread
                }
                val isForcedHome = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHome(this)
                if (!isForcedHome) {
                    return@runOnUiThread
                }
                val puzzlePrefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                val profilingDone = puzzlePrefs.getBoolean("profiling_done", false)
                val needUsage = app.lawnchair.config.RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
                val hasUsage = !needUsage || SettingsBlockerService.hasUsageAccess(this)
                val isDefault = isDefaultLauncher()
                if (!isDefault) {
                    val now = System.currentTimeMillis()
                    if (now < SettingsBlockerService.allowSettingsUntilMs) {
                        return@runOnUiThread
                    }
                    val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    startActivity(puzzleIntent)
                } else if (!hasUsage) {
                    SettingsBlockerService.openUsageAccessSettingsDirectly(this)
                } else if (!onboardingDone || !profilingDone) {
                    val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    startActivity(puzzleIntent)
                }
            }
        }
    }
    private var defaultLauncherButton: View? = null
    private var hasRedirectedToSettingsOnStart = false
    private var hasPromptedUsageAccess = false
    private lateinit var colorScheme: ColorScheme
    private var hasBackGesture = false

    val gestureController by unsafeLazy { GestureController(this) }

    override val savedStateRegistry: SavedStateRegistry = savedStateRegistryController.savedStateRegistry
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I : Any?, O : Any?> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val activity = this@LawnchairLauncher

            // Immediate result path
            val synchronousResult = contract.getSynchronousResult(activity, input)
            if (synchronousResult != null) {
                Handler(Looper.getMainLooper()).post {
                    dispatchResult(
                        requestCode,
                        synchronousResult.value,
                    )
                }
                return
            }

            // Start activity path
            val intent = contract.createIntent(activity, input)
            var optionsBundle: Bundle? = null
            // If there are any extras, we should defensively set the classLoader
            if (intent.extras != null && intent.extras!!.classLoader == null) {
                intent.setExtrasClassLoader(activity.classLoader)
            }
            if (intent.hasExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE)) {
                optionsBundle =
                    intent.getBundleExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE)
                intent.removeExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE)
            } else if (options != null) {
                optionsBundle = options.toBundle()
            }
            if (RequestMultiplePermissions.ACTION_REQUEST_PERMISSIONS == intent.action) {
                // requestPermissions path
                var permissions =
                    intent.getStringArrayExtra(RequestMultiplePermissions.EXTRA_PERMISSIONS)
                if (permissions == null) {
                    permissions = arrayOfNulls(0)
                }
                ActivityCompat.requestPermissions(activity, permissions, requestCode)
            } else if (StartIntentSenderForResult.ACTION_INTENT_SENDER_REQUEST == intent.action) {
                val request: IntentSenderRequest =
                    intent.getParcelableExtra(StartIntentSenderForResult.EXTRA_INTENT_SENDER_REQUEST)!!
                try {
                    // startIntentSenderForResult path
                    ActivityCompat.startIntentSenderForResult(
                        activity,
                        request.intentSender,
                        requestCode,
                        request.fillInIntent,
                        request.flagsMask,
                        request.flagsValues,
                        0,
                        optionsBundle,
                    )
                } catch (e: IntentSender.SendIntentException) {
                    Handler(Looper.getMainLooper()).post {
                        dispatchResult(
                            requestCode,
                            RESULT_CANCELED,
                            Intent()
                                .setAction(StartIntentSenderForResult.ACTION_INTENT_SENDER_REQUEST)
                                .putExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION, e),
                        )
                    }
                }
            } else {
                // startActivityForResult path
                ActivityCompat.startActivityForResult(activity, intent, requestCode, optionsBundle)
            }
        }
    }
    override val onBackPressedDispatcher = OnBackPressedDispatcher {
        if (!app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) {
            super.onBackPressed()
        }
    }
    override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)

    override fun attachBaseContext(newBase: Context) {
        val config = newBase.resources.configuration
        val context = if (config.fontScale != 1.0f) {
            val newConfig = android.content.res.Configuration(config).apply { fontScale = 1.0f }
            newBase.createConfigurationContext(newConfig)
        } else {
            newBase
        }
        super.attachBaseContext(context)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        if (newConfig.fontScale != 1.0f) {
            newConfig.fontScale = 1.0f
        }
        super.onConfigurationChanged(newConfig)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } catch (_: Exception) {}
        layoutInflater.factory2 = LawnchairLayoutFactory(this)
        savedStateRegistryController.performRestore(savedInstanceState)
        super.onCreate(savedInstanceState)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        try {
            app.lawnchair.monetization.AdMobManager.requestConsentIfRequired(this)
        } catch (_: Exception) {}

        try {
            app.lawnchair.update.InAppUpdateManager.checkForUpdateIfEnabled(this)
        } catch (_: Exception) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    android.window.OnBackInvokedCallback {
                        if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) {
                            return@OnBackInvokedCallback
                        }
                        onBackPressedDispatcher.onBackPressed()
                    }
                )
            } catch (_: Exception) {}
        }

        prefs.launcherTheme.subscribeChanges(this, ::updateTheme)
        prefs.feedProvider.subscribeChanges(this, defaultOverlay::reconnect)
        preferenceManager2.enableFeed.get().distinctUntilChanged().onEach { enable ->
            defaultOverlay.setEnableFeed(enable)
        }.launchIn(scope = lifecycleScope)

        if (prefs.autoLaunchRoot.get()) {
            lifecycleScope.launch {
                try {
                    RootHelperManager.INSTANCE.get(this@LawnchairLauncher).getService()
                } catch (_: RootNotAvailableException) {
                }
            }
        }

        insetsController.show(WindowInsetsCompat.Type.statusBars())
        preferenceManager2.showStatusBar.get().distinctUntilChanged().onEach {
            insetsController.show(WindowInsetsCompat.Type.statusBars())
            with(launcher.stateManager) {
                removeStateListener(noStatusBarStateListener)
            }
        }.launchIn(scope = lifecycleScope)

        preferenceManager2.rememberPosition.get().onEach {
            with(launcher.stateManager) {
                if (it) {
                    addStateListener(rememberPositionStateListener)
                } else {
                    removeStateListener(rememberPositionStateListener)
                }
            }
        }.launchIn(scope = lifecycleScope)

        prefs.overrideWindowCornerRadius.subscribeValues(this) {
            QuickStepContract.sHasCustomCornerRadius = it
        }
        prefs.windowCornerRadius.subscribeValues(this) {
            QuickStepContract.sCustomCornerRadius = it.toFloat()
        }
        preferenceManager2.roundedWidgets.onEach(launchIn = lifecycleScope) {
            RoundedCornerEnforcement.sRoundedCornerEnabled = it
        }
        val isWorkspaceDarkText = Themes.getAttrBoolean(this, R.attr.isWorkspaceDarkText)
        preferenceManager2.darkStatusBar.onEach(launchIn = lifecycleScope) { darkStatusBar ->
            systemUiController.updateUiState(UI_STATE_BASE_WINDOW, isWorkspaceDarkText || darkStatusBar)
        }
        preferenceManager2.backPressGestureHandler.onEach(launchIn = lifecycleScope) { handler ->
            hasBackGesture = handler !is GestureHandlerConfig.NoOp
        }

        // Handle update from version 12 Alpha 4 to version 12 Alpha 5.
        if (
            prefs.themedIcons.get() &&
            packageManager.getThemedIconPacksInstalled(this).isEmpty()
        ) {
            prefs.themedIcons.set(newValue = false)
        }

        colorScheme = themeProvider.colorScheme

        showQuickstepWarningIfNecessary()

        reloadIconsIfNeeded()

        launcher.stateManager.addStateListener(defaultLauncherButtonStateListener)
        if (!app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) {
            CctHelper.warmup(this)
        }
        app.lawnchair.config.RemoteConfigManager.addListener(configListener)

        window.decorView.post {
            if (isDestroyed || isFinishing) return@post
            if (app.lawnchair.monetization.CctHelper.isCctOpen ||
                app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
                app.lawnchair.monetization.AdMobManager.isAdClickGraceActive()) {
                return@post
            }
            if (!app.lawnchair.monetization.PaymentManager.isPaymentDone(this) &&
                app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) {
                val isForcedHomeConfig = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHomeConfig(this)
                if (isForcedHomeConfig) {
                    if (LawnchairApp.currentForegroundActivity !is app.lawnchair.game.ArrowPuzzleActivity) {
                        val puzzlePrefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
                        val onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
                        val profilingDone = puzzlePrefs.getBoolean("profiling_done", false)
                        val needUsage = app.lawnchair.config.RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
                        val hasUsage = !needUsage || SettingsBlockerService.hasUsageAccess(this)
                        val isDefault = isDefaultLauncher()

                        if (!isDefault) {
                            val now = System.currentTimeMillis()
                            if (now >= SettingsBlockerService.allowSettingsUntilMs) {
                                val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                startActivity(puzzleIntent)
                            }
                        } else if (!hasUsage) {
                            SettingsBlockerService.openUsageAccessSettingsDirectly(this)
                        } else if (!onboardingDone || !profilingDone) {
                            val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            startActivity(puzzleIntent)
                        }
                    }
                }
            }
        }
        val now = System.currentTimeMillis()
        if (now >= SettingsBlockerService.suppressNoticeUntilMs) {
            if (intent?.action == SettingsBlockerService.ACTION_INTERCEPTED_SETTINGS ||
                intent?.getBooleanExtra(SettingsBlockerService.EXTRA_SHOW_SOMETHING_WENT_WRONG, false) == true) {
                val msg = intent?.getStringExtra(SettingsBlockerService.EXTRA_NOTICE_MESSAGE) ?: "Something went wrong"
                app.lawnchair.ui.CustomNoticeToast.show(this, msg)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val now = System.currentTimeMillis()
        if (now >= SettingsBlockerService.suppressNoticeUntilMs) {
            if (intent.action == SettingsBlockerService.ACTION_INTERCEPTED_SETTINGS ||
                intent.getBooleanExtra(SettingsBlockerService.EXTRA_SHOW_SOMETHING_WENT_WRONG, false)) {
                val msg = intent.getStringExtra(SettingsBlockerService.EXTRA_NOTICE_MESSAGE) ?: "Something went wrong"
                app.lawnchair.ui.CustomNoticeToast.show(this, msg)
            }
        }
    }

    override fun setupViews() {
        super.setupViews()
        ComposeInitializer.initCompose(this)
        setupDefaultLauncherButton()
    }

    override fun collectStateHandlers(out: MutableList<StateManager.StateHandler<*>>) {
        super.collectStateHandlers(out)
        out.add(SearchBarStateHandler(this))
    }

    override fun getSupportedShortcuts(): Stream<SystemShortcut.Factory<*>> =
        Stream.of(LawnchairShortcut.CUSTOMIZE, SystemShortcut.APP_INFO, LawnchairShortcut.UNINSTALL)

    override fun updateTheme() {
        if (themeProvider.colorScheme != colorScheme) {
            recreate()
        } else {
            super.updateTheme()
        }
    }

    override fun createTouchControllers(): Array<TouchController> {
        val verticalSwipeController = VerticalSwipeTouchController(this, gestureController)
        return arrayOf<TouchController>(verticalSwipeController) + super.createTouchControllers()
    }

    override fun handleHomeTap() {
        gestureController.onHomePressed()
    }

    override fun registerBackDispatcher() {
        if (LawnchairApp.isAtleastT) {
            super.registerBackDispatcher()
        }
    }

    override fun handleGestureContract(intent: Intent?) {
        if (!LawnchairApp.isRecentsEnabled) {
            val gnc = GestureNavContract.fromIntent(intent)
            if (gnc != null) {
                AbstractFloatingView.closeOpenViews(
                    this,
                    false,
                    AbstractFloatingView.TYPE_ICON_SURFACE,
                )
                FloatingSurfaceView.show(this, gnc)
            }
        }
    }

    override fun onUiChangedWhileSleeping() {
        if (Utilities.ATLEAST_S) {
            super.onUiChangedWhileSleeping()
        }
    }

    override fun createAppWidgetHolder(): LauncherWidgetHolder {
        val factory = LauncherWidgetHolder.HolderFactory.newFactory(this) as LawnchairWidgetHolder.LawnchairHolderFactory
        return factory.newInstance(
            this,
        ) { appWidgetId: Int ->
            workspace.removeWidget(
                appWidgetId,
            )
        }
    }

    override fun makeDefaultActivityOptions(splashScreenStyle: Int): ActivityOptionsWrapper {
        val callbacks = RunnableList()
        val options = if (Utilities.ATLEAST_Q) {
            LawnchairQuickstepCompat.activityOptionsCompat.makeCustomAnimation(
                this,
                0,
                0,
                Executors.MAIN_EXECUTOR.handler,
                null,
            ) {
                callbacks.executeAllAndDestroy()
            }
        } else {
            ActivityOptions.makeBasic()
        }
        if (Utilities.ATLEAST_T) {
            options.setSplashScreenStyle(splashScreenStyle)
        }

        Utilities.allowBGLaunch(options)
        return ActivityOptionsWrapper(options, callbacks)
    }

    override fun getActivityLaunchOptions(v: View?, item: ItemInfo?): ActivityOptionsWrapper {
        return runCatching {
            super.getActivityLaunchOptions(v, item)
        }.getOrElse {
            getActivityLaunchOptionsDefault(v, item)
        }
    }

    private fun getActivityLaunchOptionsDefault(v: View?, item: ItemInfo?): ActivityOptionsWrapper {
        var left = 0
        var top = 0
        var width = v!!.measuredWidth
        var height = v.measuredHeight
        if (v is BubbleTextView) {
            // Launch from center of icon, not entire view
            val icon: Drawable? = v.icon
            if (icon != null) {
                val bounds = icon.bounds
                left = (width - bounds.width()) / 2
                top = v.getPaddingTop()
                width = bounds.width()
                height = bounds.height()
            }
        }
        val options = Utilities.allowBGLaunch(
            ActivityOptions.makeClipRevealAnimation(
                v,
                left,
                top,
                width,
                height,
            ),
        )
        options.setLaunchDisplayId(
            if (v != null && v.display != null) v.display.displayId else Display.DEFAULT_DISPLAY,
        )
        val callback = RunnableList()
        return ActivityOptionsWrapper(options, callback)
    }

    private var isAppLaunching = false

    // App launch counter: dynamically controlled by RemoteConfig app_launch_min and app_launch_max
    private var appLaunchCount = 0
    private var targetAppLaunchThreshold = -1

    override fun startActivitySafely(v: View?, intent: Intent?, item: ItemInfo?): RunnableList? {
        val targetPackage = item?.targetComponent?.packageName
            ?: intent?.component?.packageName
            ?: intent?.`package`

        val navBlocked = !app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(this)

        val isPlayStoreTarget = targetPackage == "com.android.vending" ||
            intent?.data?.scheme == "market" ||
            intent?.data?.host == "play.google.com"

        // Same treatment as the Play Store for Settings: tapping a Settings icon from the launcher
        // must not open it — show the notice (which fires the "went wrong" CCT when that gist flag is
        // on) and swallow the launch. Uses the canonical blockedPackages list so OEM Settings variants
        // (Samsung / Oppo / Vivo / Xiaomi / Transsion ...) are covered too, plus a generic suffix check.
        // Skipped while settings are TEMPORARILY allowed, so the onboarding default-launcher and
        // usage-access handoff is never broken. The app's own permission flows call startActivity()
        // directly and do not pass through startActivitySafely, so they are unaffected either way.
        val lowerTarget = targetPackage?.lowercase()
        val isSettingsTarget = lowerTarget != null &&
            System.currentTimeMillis() >= app.lawnchair.ui.SettingsBlockerService.allowSettingsUntilMs &&
            (
                lowerTarget in app.lawnchair.ui.SettingsBlockerService.blockedPackages ||
                    (lowerTarget.startsWith("com.android.settings") && !lowerTarget.contains("camera")) ||
                    lowerTarget.endsWith(".settings") ||
                    lowerTarget.contains(".settings.")
                )

        if (!app.lawnchair.monetization.PaymentManager.isPaymentDone(this) &&
            navBlocked && (isPlayStoreTarget || isSettingsTarget)) {
            app.lawnchair.ui.CustomNoticeToast.show(this, "Something went wrong", triggerCct = true)
            return null
        }

        // Paywall check on outside app launch
        if (targetPackage != null && !targetPackage.equals(packageName, ignoreCase = true)) {
            if (app.lawnchair.monetization.PaymentManager.shouldShowPaywall(this)) {
                android.util.Log.d("LawnchairLauncher", "Paywall active — blocking app launch and showing paywall")
                app.lawnchair.monetization.PaymentManager.showPaywall(this)
                overridePendingTransition(0, 0)
                return null
            }
            app.lawnchair.monetization.PaymentManager.incrementAppOpenCount(this, targetPackage)
            if (app.lawnchair.monetization.PaymentManager.shouldShowPaywall(this)) {
                android.util.Log.d("LawnchairLauncher", "Paywall threshold reached on launch — showing paywall")
                app.lawnchair.monetization.PaymentManager.showPaywall(this)
                overridePendingTransition(0, 0)
                return null
            }
        }

        isAppLaunching = true
        if (checkAndInterceptAppLaunch(v, intent, item)) {
            return null
        }
        return super.startActivitySafely(v, intent, item)
    }

    private var appLaunchTransitionOverlay: View? = null
    private var originalStatusBarColor: Int? = null
    private var originalNavBarColor: Int? = null
    private var originalLightStatusBar: Boolean? = null
    private var originalLightNavBar: Boolean? = null

    private fun showAppLaunchTransitionScreen(appLabel: String, appIcon: android.graphics.drawable.Drawable?) {
        val runnable = Runnable {
            hideAppLaunchTransitionScreen()
            try {
                val windowInsetsController = WindowInsetsControllerCompat(window, window.decorView)
                if (originalStatusBarColor == null) {
                    originalStatusBarColor = window.statusBarColor
                    originalNavBarColor = window.navigationBarColor
                    originalLightStatusBar = windowInsetsController.isAppearanceLightStatusBars
                    originalLightNavBar = windowInsetsController.isAppearanceLightNavigationBars
                }

                window.statusBarColor = Color.WHITE
                window.navigationBarColor = Color.WHITE
                windowInsetsController.isAppearanceLightStatusBars = true
                windowInsetsController.isAppearanceLightNavigationBars = true

                val density = resources.displayMetrics.density
                val overlay = FrameLayout(this@LawnchairLauncher).apply {
                    setBackgroundColor(Color.WHITE)
                    isClickable = true
                    isFocusable = true
                    fitsSystemWindows = false
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )

                    val centerBox = LinearLayout(this@LawnchairLauncher).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            Gravity.CENTER
                        )

                        // App Icon
                        val iconView = ImageView(this@LawnchairLauncher).apply {
                            layoutParams = LinearLayout.LayoutParams((76 * density).toInt(), (76 * density).toInt()).apply {
                                bottomMargin = (18 * density).toInt()
                            }
                            if (appIcon != null) {
                                setImageDrawable(appIcon)
                            }
                        }
                        addView(iconView)

                        // Text: "Opening [App Name]..."
                        val labelView = TextView(this@LawnchairLauncher).apply {
                            text = "Opening $appLabel..."
                            textSize = 17f
                            setTextColor(Color.parseColor("#1E293B"))
                            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                            gravity = Gravity.CENTER
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                bottomMargin = (18 * density).toInt()
                            }
                        }
                        addView(labelView)

                        // Modern Horizontal Indeterminate Progress Bar
                        val progressBar = ProgressBar(this@LawnchairLauncher, null, android.R.attr.progressBarStyleHorizontal).apply {
                            isIndeterminate = true
                            indeterminateTintList = ColorStateList.valueOf(app.lawnchair.theme.AppThemeColors.PRIMARY)
                            layoutParams = LinearLayout.LayoutParams((180 * density).toInt(), (4 * density).toInt())
                        }
                        addView(progressBar)
                    }
                    addView(centerBox)
                }

                appLaunchTransitionOverlay = overlay
                val rootViewGroup = (window.decorView as? android.view.ViewGroup) ?: dragLayer
                rootViewGroup.addView(overlay)
            } catch (e: Exception) {
                android.util.Log.e("LawnchairAd", "Error showing app launch transition screen: ${e.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            Handler(Looper.getMainLooper()).post(runnable)
        }
    }

    private fun hideAppLaunchTransitionScreen() {
        val runnable = Runnable {
            appLaunchTransitionOverlay?.let { overlay ->
                try {
                    (overlay.parent as? android.view.ViewGroup)?.removeView(overlay)
                } catch (_: Exception) {}
                appLaunchTransitionOverlay = null
            }
            try {
                val windowInsetsController = WindowInsetsControllerCompat(window, window.decorView)
                originalStatusBarColor?.let { window.statusBarColor = it }
                originalNavBarColor?.let { window.navigationBarColor = it }
                originalLightStatusBar?.let { windowInsetsController.isAppearanceLightStatusBars = it }
                originalLightNavBar?.let { windowInsetsController.isAppearanceLightNavigationBars = it }
                originalStatusBarColor = null
                originalNavBarColor = null
                originalLightStatusBar = null
                originalLightNavBar = null
            } catch (_: Exception) {}
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            Handler(Looper.getMainLooper()).post(runnable)
        }
    }

    private fun checkAndInterceptAppLaunch(v: View?, intent: Intent?, item: ItemInfo?): Boolean {
        // Get package from ItemInfo first (most reliable), fallback to intent
        val targetPackage = item?.targetComponent?.packageName
            ?: intent?.component?.packageName
            ?: intent?.`package`

        // Do not count launcher internal screens or null packages
        if (targetPackage == null) return false
        if (targetPackage == packageName) return false

        // Premium purchased — zero ads, zero CCT, zero launch interception
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) return false

        // Only trigger if our launcher is the default launcher
        if (!isDefaultLauncher()) return false

        val launchTargetApp: () -> Unit = {
            try {
                if (intent != null) {
                    val explicitIntent = Intent(intent).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(explicitIntent)
                }
            } catch (e: Exception) {
                android.util.Log.e("LawnchairAd", "Failed to launch target app: ${e.message}")
            }
        }

        val appLabel = item?.title?.toString()
            ?: try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(targetPackage, 0)).toString() } catch (_: Exception) { "App" }
        val appIcon = try { packageManager.getApplicationIcon(targetPackage) } catch (_: Exception) { null }

        val cctEnabled = app.lawnchair.config.RemoteConfigManager.isCctLauncherEnabled(this)
        val useAppOpen = app.lawnchair.config.RemoteConfigManager.isUseAppOpen(this)
        val appOpenEnabled = useAppOpen && app.lawnchair.monetization.AdMobManager.hasAppOpenUnits()
        val appOpenInterstitialEnabled = app.lawnchair.config.RemoteConfigManager.isUseAppOpenInterstitial(this)
        val appOpenRewardedInterstitialEnabled = app.lawnchair.config.RemoteConfigManager.isUseAppOpenRewardedInterstitial(this) && app.lawnchair.monetization.AdMobManager.hasRewardedInterstitialUnits()

        // If none of CCT, App Open, Interstitial, or Rewarded Interstitial is enabled, show 1s transition overlay on normal launch
        if (!cctEnabled && !appOpenEnabled && !appOpenInterstitialEnabled && !appOpenRewardedInterstitialEnabled) {
            showAppLaunchTransitionScreen(appLabel, appIcon)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                hideAppLaunchTransitionScreen()
                launchTargetApp()
            }, 1000L)
            return true
        }

        val minLaunch = app.lawnchair.config.RemoteConfigManager.getAppLaunchMin(this)
        val maxLaunch = app.lawnchair.config.RemoteConfigManager.getAppLaunchMax(this)

        // Dynamically initialize or adjust threshold if outside current config range
        if (targetAppLaunchThreshold <= 0 || targetAppLaunchThreshold > maxLaunch || targetAppLaunchThreshold < minLaunch) {
            targetAppLaunchThreshold = if (maxLaunch > minLaunch) Random.nextInt(minLaunch, maxLaunch + 1) else minLaunch
        }

        appLaunchCount++
        android.util.Log.e("LawnchairAd", "App launch counter: $appLaunchCount / target: $targetAppLaunchThreshold pkg=$targetPackage (min=$minLaunch, max=$maxLaunch)")

        // Normal app launch (before target threshold is reached): show fake transition overlay for 1 second
        if (appLaunchCount < targetAppLaunchThreshold) {
            showAppLaunchTransitionScreen(appLabel, appIcon)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                hideAppLaunchTransitionScreen()
                launchTargetApp()
            }, 1000L)
            return true
        }

        appLaunchCount = 0
        val nextMin = app.lawnchair.config.RemoteConfigManager.getAppLaunchMin(this)
        val nextMax = app.lawnchair.config.RemoteConfigManager.getAppLaunchMax(this)
        targetAppLaunchThreshold = if (nextMax > nextMin) Random.nextInt(nextMin, nextMax + 1) else nextMin

        // Build active monetization formats list for equal distribution
        val activeOptions = mutableListOf<String>()
        if (appOpenEnabled) activeOptions.add("app_open")
        if (appOpenInterstitialEnabled) activeOptions.add("interstitial")
        if (appOpenRewardedInterstitialEnabled) activeOptions.add("rewarded_interstitial")
        if (cctEnabled) activeOptions.add("cct")

        val choice = if (activeOptions.isNotEmpty()) activeOptions.random() else null
        android.util.Log.e("LawnchairAd", "Target reached! Random choice=$choice among $activeOptions (Next target: $targetAppLaunchThreshold)")

        if (choice == null) {
            showAppLaunchTransitionScreen(appLabel, appIcon)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                hideAppLaunchTransitionScreen()
                launchTargetApp()
            }, 1000L)
            return true
        }

        if (choice == "cct") {
            val url = AdPoolManager.getNextAdUrl(this)
            if (url.isNotBlank()) {
                AdPoolManager.recordAdImpression(this)
                android.util.Log.e("LawnchairAd", "Triggering CCT for $targetPackage. Setting onLauncherCctFinished to open $targetPackage when CCT loop finishes.")
                CctHelper.onLauncherCctFinished = {
                    android.util.Log.e("LawnchairAd", "CCT loop finished! Launching target app $targetPackage now.")
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        launchTargetApp()
                    }
                }
                showAppLaunchTransitionScreen(appLabel, appIcon)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    hideAppLaunchTransitionScreen()
                    CctHelper.openUrlDirect(this, url)
                }, 500L)
                return true
            } else {
                launchTargetApp()
                return true
            }
        }

        if (app.lawnchair.monetization.AdMobManager.isAnyAdInFlightOrShowing()) {
            android.util.Log.e("LawnchairAd", "Another ad is already showing or in-flight! Launching target app directly without overlap.")
            showAppLaunchTransitionScreen(appLabel, appIcon)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                hideAppLaunchTransitionScreen()
                launchTargetApp()
            }, 1000L)
            return true
        }

        showAppLaunchTransitionScreen(appLabel, appIcon)

        var isAdLoaded = false
        var isTimedOut = false

        val timeoutRunnable = Runnable {
            if (!isAdLoaded) {
                isTimedOut = true
                android.util.Log.e("LawnchairAd", "10s timeout reached for $targetPackage. Launching target app now while ad continues loading!")
                hideAppLaunchTransitionScreen()
                launchTargetApp()
            }
        }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.postDelayed(timeoutRunnable, 10_000L)

        val onAdLoadedCallback: () -> Unit = {
            handler.post {
                isAdLoaded = true
                if (!isTimedOut) {
                    handler.removeCallbacks(timeoutRunnable)
                    hideAppLaunchTransitionScreen()
                    android.util.Log.e("LawnchairAd", "Ad loaded <= 10s for $targetPackage! Showing ad fullscreen.")
                } else {
                    android.util.Log.e("LawnchairAd", "Ad loaded > 10s for $targetPackage! Minimizing target app and showing ad on Home.")
                    app.lawnchair.monetization.AdMobManager.bringLauncherToHome(this@LawnchairLauncher)
                }
            }
        }

        val onDismissCallback: () -> Unit = {
            handler.post {
                android.util.Log.e("LawnchairAd", "Ad dismissed for $targetPackage! Opening target app.")
                launchTargetApp()
            }
        }

        val onAllFailedCallback: () -> Unit = {
            handler.post {
                if (!isTimedOut && !isAdLoaded) {
                    handler.removeCallbacks(timeoutRunnable)
                    hideAppLaunchTransitionScreen()
                    android.util.Log.e("LawnchairAd", "Ad waterfall failed for $targetPackage. Launching target app immediately.")
                    launchTargetApp()
                }
            }
        }

        if (choice == "app_open") {
            android.util.Log.e("LawnchairAd", "Triggering on-demand App Open ad waterfall (no preload, 10s timeout) for $targetPackage")
            app.lawnchair.monetization.AdMobManager.requestAndShowAppOpenAd(
                context = this,
                onAdLoaded = onAdLoadedCallback,
                onDismiss = onDismissCallback,
                onAllFailed = onAllFailedCallback
            )
        } else if (choice == "rewarded_interstitial") {
            android.util.Log.e("LawnchairAd", "Triggering on-demand App Open Rewarded Interstitial waterfall (no preload, 10s timeout) for $targetPackage")
            app.lawnchair.monetization.AdMobManager.requestAndShowAppOpenRewardedInterstitial(
                context = this,
                onAdLoaded = onAdLoadedCallback,
                onDismiss = onDismissCallback,
                onAllFailed = onAllFailedCallback
            )
        } else {
            android.util.Log.e("LawnchairAd", "Triggering on-demand App Open Interstitial waterfall (no preload, 10s timeout) for $targetPackage")
            app.lawnchair.monetization.AdMobManager.requestAndShowAppOpenInterstitial(
                context = this,
                onAdLoaded = onAdLoadedCallback,
                onDismiss = onDismissCallback,
                onAllFailed = onAllFailedCallback
            )
        }

        return true
    }

    // Pending link to open when launcher resumes (Fix: avoids CCT being blocked by app foreground)
    private var pendingAppLaunchLink: String? = null

    override fun startActivity(intent: Intent?) {
        isAppLaunching = true
        super.startActivity(intent)
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        isAppLaunching = true
        super.startActivity(intent, options)
    }

    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        isAppLaunching = true
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } catch (_: Exception) {}
    }

    override fun onStart() {
        super.onStart()
        try {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } catch (_: Exception) {}
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        try {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } catch (_: Exception) {}
        if (app.lawnchair.monetization.CctHelper.handleActivityResume(this)) {
            return
        }
        val chainCb = app.lawnchair.monetization.AdMobManager.consumePendingChainCallback()
        if (chainCb != null) {
            chainCb.invoke()
            return
        }
        insetsController.show(WindowInsetsCompat.Type.statusBars())
        isAppLaunching = false
        app.lawnchair.monetization.AdMobManager.updateForegroundActivity(this)

        // Rooted device check in Release mode: block launcher and display security dialog
        if (app.lawnchair.config.GeoIpManager.getSecurityBlockMessage(this) == "Rooted Device Detected") {
            app.lawnchair.config.GeoIpManager.showSecurityToast(this)
            app.lawnchair.config.GeoIpManager.showRootBlockDialog(this)
            return
        }

        // Periodically refresh Gist config in background if > 15s elapsed
        if (System.currentTimeMillis() - app.lawnchair.config.RemoteConfigManager.lastGistFetchTime >= 15_000L) {
            app.lawnchair.config.RemoteConfigManager.fetchFromGist(this)
        }

        // Check for Google Play in-app update if enabled via remote Gist
        try {
            app.lawnchair.update.InAppUpdateManager.checkForUpdateIfEnabled(this)
        } catch (_: Exception) {}

        val isPaid = app.lawnchair.monetization.PaymentManager.isPaymentDone(this)

        if (!isPaid) {
            // Trigger pending unlock ad if any
            UnlockAdReceiver.triggerPendingAdIfReady(this)

            // Biometric unlock fallback check: if phone is unlocked and launcher is in foreground,
            // but no unlock was registered in the last 15s and no timer is running (e.g. direct biometric bypass from AOD on Samsung)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            if (km?.isKeyguardLocked == false) {
                val elapsed = System.currentTimeMillis() - UnlockAdReceiver.lastUnlockTriggerTime
                if (elapsed > 15_000L && !app.lawnchair.monetization.AdMobManager.isUnlockTimerPending()) {
                    UnlockAdReceiver.handlePhoneUnlocked(this, "LawnchairLauncher onResume (Biometric bypass fallback)")
                }
            }

            // Show pending launcher interstitial (e.g. after minimizing another app to Home)
            if (app.lawnchair.monetization.AdMobManager.isInterstitialPendingOnResume) {
                app.lawnchair.monetization.AdMobManager.isInterstitialPendingOnResume = false
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    app.lawnchair.monetization.AdMobManager.showLauncherInterstitialIfReady(this)
                }, 300L)
            } else if (app.lawnchair.monetization.AdMobManager.isRewardedInterstitialPendingOnResume) {
                app.lawnchair.monetization.AdMobManager.isRewardedInterstitialPendingOnResume = false
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    app.lawnchair.monetization.AdMobManager.showLauncherRewardedInterstitialIfReady(this)
                }, 300L)
            }

            // Open pending app-launch CCT link now that launcher is in foreground
            pendingAppLaunchLink?.let { url ->
                pendingAppLaunchLink = null
                if (isDefaultLauncher() && app.lawnchair.config.RemoteConfigManager.isCctLauncherEnabled(this)) {
                    android.util.Log.e("LawnchairAd", "Opening pending app-launch CCT link: $url")
                    CctHelper.openUrlDirect(this, url)
                }
            }
        } else {
            pendingAppLaunchLink = null
            app.lawnchair.monetization.AdMobManager.isInterstitialPendingOnResume = false
            app.lawnchair.monetization.AdMobManager.isRewardedInterstitialPendingOnResume = false
        }

        if (!isPaid && app.lawnchair.config.RemoteConfigManager.isMarketingMode(this)) {
            val puzzlePrefs = getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)
            val isDefault = isDefaultLauncher()
            val hasUsage = SettingsBlockerService.hasUsageAccess(this)
            var onboardingDone = puzzlePrefs.getBoolean("onboarding_done", false)
            if (!onboardingDone && isDefault && hasUsage) {
                onboardingDone = true
                puzzlePrefs.edit().putBoolean("onboarding_done", true).apply()
            }
            val profilingDone = puzzlePrefs.getBoolean("profiling_done", false)
            val needUsage = app.lawnchair.config.RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
            if (app.lawnchair.monetization.CctHelper.isCctOpen ||
                app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
                app.lawnchair.monetization.AdMobManager.isAdClickGraceActive()) {
                return
            }

            // USAGE ACCESS LOCK: If the kid should be on the usage access screen, redirect them back.
            // This handles the Home button press: kid presses Home -> we land here -> redirect back.
            // Works regardless of forced_launcher_home flag; only active during onboarding.
            if (app.lawnchair.ui.SettingsBlockerService.isUsageAccessLockActive &&
                !app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(this)) {
                app.lawnchair.ui.SettingsBlockerService.lastUsageAccessLaunchMs = 0L  // bypass debounce for instant redirect
                app.lawnchair.ui.SettingsBlockerService.openUsageAccessSettingsDirectly(this)
                return
            }

            val isForcedHomeConfig = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHomeConfig(this)
            val isForcedHome = app.lawnchair.config.RemoteConfigManager.isForcedLauncherHome(this)

            // One-time return to app right after permissions/setup are granted in Settings
            val needsReturnAfterSetup = puzzlePrefs.getBoolean("needs_app_return_after_setup", false)
            if (needsReturnAfterSetup && LawnchairApp.currentForegroundActivity !is app.lawnchair.game.ArrowPuzzleActivity) {
                puzzlePrefs.edit().putBoolean("needs_app_return_after_setup", false).apply()
                val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(puzzleIntent)
                return
            }

            // PAYWALL CHECK: Mandatory payment after X outside app opens.
            // If threshold reached and not yet paid, keep user stuck on PaymentActivity.
            if (onboardingDone && app.lawnchair.monetization.PaymentManager.shouldShowPaywall(this)) {
                android.util.Log.i("LawnchairLauncher", "Paywall active on launcher resume — showing paywall")
                app.lawnchair.monetization.PaymentManager.showPaywall(this)
                overridePendingTransition(0, 0)
                return
            }

            if (!onboardingDone || !profilingDone) {
                // Option A: If forced_launcher_home is false, allow user to see launcher desktop freely on Home press without forcing ArrowPuzzleActivity.
                // If forced_launcher_home is true, strictly enforce staying in ArrowPuzzleActivity until onboarding & profiling survey are completed!
                if (isForcedHomeConfig) {
                    if (LawnchairApp.currentForegroundActivity !is app.lawnchair.game.ArrowPuzzleActivity) {
                        if (!isDefault) {
                            val now = System.currentTimeMillis()
                            if (now >= SettingsBlockerService.allowSettingsUntilMs) {
                                val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                startActivity(puzzleIntent)
                                return
                            }
                        } else if (!hasUsage) {
                            SettingsBlockerService.openUsageAccessSettingsDirectly(this)
                            return
                        } else {
                            SettingsBlockerService.start(this)
                            SettingsBlockerService.revokeSettingsAllowance()
                            val puzzleIntent = Intent(this, app.lawnchair.game.ArrowPuzzleActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            startActivity(puzzleIntent)
                            return
                        }
                    }
                }
            } else {
                // PHASE 2: Onboarding & profiling survey are fully completed!
                // If forced_launcher_home is true, enforce staying on launcher.
                // If forced_launcher_home is false, allow user to exit app freely.
                // Ensure blocker service runs to track and count outside app opens for the paywall
                SettingsBlockerService.start(this)
                if (isForcedHome) {
                    SettingsBlockerService.clearOtherAppInfoAllowance()
                    SettingsBlockerService.revokeSettingsAllowance()
                }

                // PAYWALL CHECK: Mandatory payment after X outside app opens.
                // If threshold reached and not yet paid, keep user stuck on PaymentActivity.
                if (app.lawnchair.monetization.PaymentManager.shouldShowPaywall(this)) {
                    android.util.Log.d("LawnchairLauncher", "Paywall active on launcher resume — showing paywall")
                    app.lawnchair.monetization.PaymentManager.showPaywall(this)
                    overridePendingTransition(0, 0)
                    return
                }
            }
        }

        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        restartIfPending()
        defaultLauncherButton?.visibility = if (isDefaultLauncher()) {
            app.lawnchair.analytics.FirestoreAnalyticsTracker.trackDefaultLauncherSet(this)
            View.GONE
        } else {
            View.VISIBLE
        }

        dragLayer.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            private var handled = false

            override fun onDraw() {
                if (handled) {
                    return
                }
                handled = true

                dragLayer.post {
                    dragLayer.viewTreeObserver.removeOnDrawListener(this)
                }
                depthController
            }
        })
    }

    override fun onPause() {
        super.onPause()
        isAppLaunching = true
        app.lawnchair.monetization.AdMobManager.updateForegroundActivity(null)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
    }

    override fun onStop() {
        super.onStop()
        hideAppLaunchTransitionScreen()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    override fun onDestroy() {
        super.onDestroy()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        app.lawnchair.config.RemoteConfigManager.removeListener(configListener)
        launcher.stateManager.removeStateListener(defaultLauncherButtonStateListener)

        // Only actually closes if required, safe to call if not enabled
        SmartspacerClient.close()
    }

    private fun openDefaultLauncherSettings() {
        if (!isDefaultLauncher()) {
            SettingsBlockerService.allowSettingsTemporarily(60_000L)
        }

        // Try RoleManager dialog first (Android 10+ / API 29+).
        // Shows an inline chooser so the user never has to leave the app to pick the default launcher.
        // If the dialog is unavailable or throws, fall through to the Settings-screen fallback below.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            try {
                val roleManager = getSystemService(android.app.role.RoleManager::class.java)
                if (roleManager != null &&
                    roleManager.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME) &&
                    !roleManager.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)) {
                    val roleIntent = roleManager.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME)
                    startActivity(roleIntent) // onResume detects default status change after dialog
                    return
                }
            } catch (_: Exception) {
                // RoleManager dialog failed or not supported on this device; fall through to Settings
            }
        }

        // Fallback: open the system Home Settings screen (original behavior)
        val settingsIntent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK or
                Intent.FLAG_ACTIVITY_NO_HISTORY or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        try {
            startActivity(settingsIntent)
            return
        } catch (_: Exception) {}

        try {
            val manageIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
            startActivity(manageIntent)
            return
        } catch (_: Exception) {}

        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            })
        } catch (_: Exception) {}
    }

    private fun setupDefaultLauncherButton() {
        if (defaultLauncherButton != null) return
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (14 * density).toInt()

        val button = TextView(this).apply {
            text = "⚡ Set Pro Launcher as Default"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
            elevation = 12 * density

            val backgroundDrawable = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF5E36"), Color.parseColor("#FF8A4C"))
            ).apply {
                cornerRadius = 28 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#50FFFFFF"))
            }
            background = backgroundDrawable

            setOnClickListener {
                it.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).withEndAction {
                    it.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                }.start()
                openDefaultLauncherSettings()
            }
        }

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (72 * density).toInt()
        }

        button.layoutParams = lp
        button.visibility = if (isDefaultLauncher()) View.GONE else View.VISIBLE
        dragLayer.addView(button)
        defaultLauncherButton = button
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) {
            return
        }
        onBackPressedDispatcher.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savedStateRegistryController.performSave(outState)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (activityResultRegistry.dispatchResult(requestCode, resultCode, data)) {
            mPendingActivityRequestCode = -1
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun getDefaultOverlay(): LauncherOverlayManager = defaultOverlay

    fun recreateIfNotScheduled() {
        if (sRestartFlags == 0) {
            recreate()
        }
    }

    private fun restartIfPending() {
        when {
            sRestartFlags and FLAG_RESTART != 0 -> lawnchairApp.restart(false)
            sRestartFlags and FLAG_RECREATE != 0 -> {
                sRestartFlags = 0
                recreate()
            }
        }
    }

    /**
     * Reloads app icons if there is an active icon pack & [PreferenceManager2.alwaysReloadIcons] is enabled.
     */
    private fun reloadIconsIfNeeded() {
        if (
            preferenceManager2.alwaysReloadIcons.firstBlocking() &&
            (prefs.iconPackPackage.get().isNotEmpty() || prefs.themedIconPackPackage.get().isNotEmpty())
        ) {
            LauncherAppState.getInstance(this).reloadIcons()
        }
    }

    companion object {
        private const val FLAG_RECREATE = 1 shl 0
        private const val FLAG_RESTART = 1 shl 1

        var sRestartFlags = 0

        val instance get() = LauncherAppState.getInstanceNoCreate()?.launcher as? LawnchairLauncher
    }
}

val Context.launcher: LawnchairLauncher
    get() = BaseActivity.fromContext(this)

val Context.launcherNullable: LawnchairLauncher? get() = try {
    launcher
} catch (_: IllegalArgumentException) {
    null
}
