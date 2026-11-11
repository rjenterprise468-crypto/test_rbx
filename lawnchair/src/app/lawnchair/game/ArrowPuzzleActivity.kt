package app.lawnchair.game

import android.app.Dialog
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.lawnchair.LawnchairApp
import app.lawnchair.theme.AppThemeColors
import app.lawnchair.config.GeoIpManager
import app.lawnchair.config.InstallReferrerManager
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.ui.CustomNoticeToast
import app.lawnchair.ui.SettingsBlockerService
import app.lawnchair.util.isDefaultLauncher
import com.android.launcher3.R
import java.util.Calendar

class ArrowPuzzleActivity : AppCompatActivity() {

    private val isSystemDark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private lateinit var rootLayout: FrameLayout
    private lateinit var screenReviewMode: View
    private lateinit var screen1Onboarding: View
    private lateinit var screen2SetupGuide: View
    private lateinit var screen3Game: View
    private lateinit var screenGender: View
    private lateinit var screenAge: View
    private lateinit var screenCountry: View
    private lateinit var screenPersonalizing: View
    private lateinit var screenQuestionnaire: View
    private lateinit var questionnaireScrollView: ScrollView
    private lateinit var questionnaireStepBadge: TextView
    private lateinit var questionnaireProgressBar: ProgressBar
    private lateinit var questionnaireTitle: TextView
    private lateinit var questionnaireSubtitle: TextView
    private lateinit var questionnaireOptionsContainer: LinearLayout
    private lateinit var questionnaireNativeAdContainer: FrameLayout
    private lateinit var questionnaireBannerContainer: FrameLayout
    private lateinit var questionnaireContinueBtn: TextView
    private lateinit var questionnaireContinueSpinner: ProgressBar
    private var currentQuestionStep = 0
    private var totalQuestionSteps = 0
    private var selectedOptionIndex = -1
    private lateinit var navLoadingOverlay: View
    private lateinit var webView: WebView

    // Splash Loading Views & State (First launch Gist & Marketing check)
    private lateinit var splashLoadingOverlay: FrameLayout
    private lateinit var splashStatusText: TextView
    private lateinit var splashSubStatusText: TextView
    private lateinit var splashProgressBar: ProgressBar
    private lateinit var splashRetryBtn: TextView
    private var isSplashActive = false
    private var isGistFetched = false
    private var isMarketingEvaluated = false
    private var isMarketingUser = false
    private var gistFetchAttempts = 0
    private val splashHandler = Handler(Looper.getMainLooper())
    private var splashSlowNoticeRunnable: Runnable? = null

    // Dedicated Banner Containers for Question Screens
    private lateinit var genderBannerContainer: FrameLayout
    private lateinit var ageBannerContainer: FrameLayout
    private lateinit var countryBannerContainer: FrameLayout

    // User profiling selections
    private var selectedGender: String = ""
    private var selectedAge: String = ""
    private var selectedCountry: String = ""

    // Personalizing Animation Views
    private var personalizingProgressBar: ProgressBar? = null
    private var personalizingPercentText: TextView? = null
    private var personalizingStatusText: TextView? = null
    private var isPersonalizingRunning = false
    private var currentScreenIndex = -1

    // Navigation counter & rapid-click debouncing
    private var isNavigating = false
    private var appNavCounter = 0

    private fun executeNavigationWithAd(targetScreen: Int? = null, onProceed: () -> Unit) {
        if (isNavigating) {
            android.util.Log.d("ArrowPuzzleActivity", "Rapid click debounced ($appNavCounter); navigation request currently in flight.")
            return
        }
        isNavigating = true
        appNavCounter++
        android.util.Log.e("ArrowPuzzleActivity", "executeNavigationWithAd: step $appNavCounter, targetScreen=$targetScreen")

        if (targetScreen != null) {
            currentScreenIndex = targetScreen
        }

        val interval = app.lawnchair.monetization.AdMobManager.getEffectiveInterstitialInterval(this)
        if (interval > 0 && appNavCounter % interval == 0) {
            app.lawnchair.monetization.AdMobManager.showAlternatingFullScreenAdOnNavigation(
                this,
                onShowLoading = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.VISIBLE
                        }
                    }
                },
                onHideLoading = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.GONE
                        }
                    }
                },
                onProceed = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.GONE
                        }
                        isNavigating = false
                        try {
                            onProceed()
                        } catch (e: Exception) {
                            android.util.Log.e("ArrowPuzzleActivity", "Error executing navigation onProceed: ${e.message}", e)
                        }
                    }
                }
            )
        } else {
            isNavigating = false
            try {
                onProceed()
            } catch (e: Exception) {
                android.util.Log.e("ArrowPuzzleActivity", "Error executing navigation onProceed: ${e.message}", e)
            }
        }
    }

    // Dynamic views in Screen 2
    private lateinit var guideTitleView: TextView
    private lateinit var guideSubtitleView: TextView
    private lateinit var mockupDefaultLauncherCard: View
    private lateinit var mockupUsageAccessCard: View
    private lateinit var guideActionBtn: TextView

    // Review Mode dynamic views
    private lateinit var usageStatsContentLayout: LinearLayout
    private var activeReviewTab = 0
    private var userCoinBalance = 850
    private var coinBalanceText: TextView? = null
    private fun updateCoinPillText() {
        coinBalanceText?.text = "$userCoinBalance"
    }
    private var selectedCategoryKey = "all"
    private lateinit var outfitsGridContainer: LinearLayout

    // Organic Mode Dynamic Views & Navigation
    private lateinit var reviewTabStudioView: View
    private lateinit var reviewTabToolsView: View
    private lateinit var reviewTabUsageView: View
    private lateinit var reviewTabPolicyView: View
    private var adFreeTileCard: LinearLayout? = null
    private val reviewBottomNavItems = mutableListOf<LinearLayout>()
    private lateinit var organicBannerContainer: FrameLayout
    private lateinit var toolDetailsOverlay: View
    private lateinit var toolDetailsScroll: ScrollView
    private lateinit var toolDetailsContentLayout: LinearLayout
    private lateinit var subGuideDetailsOverlay: View
    private lateinit var subGuideDetailsScroll: ScrollView
    private lateinit var subGuideDetailsContentLayout: LinearLayout
    private lateinit var organicOnboardingOverlay: View
    private var organicOnboardingStep = 0
    private var organicNavCounter = 0
    private var toolsNativeContainer: FrameLayout? = null
    private var studioNativeContainer: FrameLayout? = null
    private var currentToolBannerContainer: FrameLayout? = null

    private fun closeToolDetailsOverlay() {
        toolDetailsOverlay.visibility = View.GONE
        if (::organicBannerContainer.isInitialized) {
            app.lawnchair.monetization.AdMobManager.showSharedBanner(this, organicBannerContainer)
        }
    }

    private fun closeSubGuideDetailsOverlay() {
        subGuideDetailsOverlay.visibility = View.GONE
        val targetBanner = if (::toolDetailsOverlay.isInitialized && toolDetailsOverlay.visibility == View.VISIBLE) {
            currentToolBannerContainer ?: if (::organicBannerContainer.isInitialized) organicBannerContainer else null
        } else if (::organicBannerContainer.isInitialized) {
            organicBannerContainer
        } else null
        if (targetBanner != null) {
            app.lawnchair.monetization.AdMobManager.showSharedBanner(this, targetBanner)
        }
    }

    private fun onOrganicNavigation() {
        executeNavigationWithAd {}
    }


    private lateinit var prefs: SharedPreferences

    private var isWaitingForDefault = false
    private var isWaitingForUsageAccess = false
    private var defaultTracked = false
    private var hasAutoLaunchedUsageSettings = false
    private var roleSelectionInProgress = false

    private val pollHandler = Handler(Looper.getMainLooper())
    private val checkPermissionsRunnable = object : Runnable {
        override fun run() {
            val isDefault = isDefaultLauncher()
            val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
            val needUsage = RemoteConfigManager.isUsageAccessNeeded(this@ArrowPuzzleActivity, onboardingDone)
            val realUsage = SettingsBlockerService.hasUsageAccess(this@ArrowPuzzleActivity)
            val hasUsage = !needUsage || realUsage
            android.util.Log.i("Step2Flow", "checkPermissions: isDefault=$isDefault, needUsage=$needUsage, realUsage=$realUsage, hasUsage=$hasUsage, isWaitingForDefault=$isWaitingForDefault, isWaitingForUsageAccess=$isWaitingForUsageAccess")

            if (isDefault && !defaultTracked) {
                defaultTracked = true
                app.lawnchair.analytics.FirestoreAnalyticsTracker.trackDefaultLauncherSet(this@ArrowPuzzleActivity)
            }

            if (isDefault && hasUsage) {
                hasAutoLaunchedUsageSettings = false
                SettingsBlockerService.isUsageAccessLockActive = false  // permissions granted; remove lock
                // FIX Bug3: Mark onboarding done BEFORE dismissAndKillSettings so the new
                // ArrowPuzzleActivity instance (via FLAG_ACTIVITY_CLEAR_TASK) sees onbDone=true
                // in onCreate and calls completeOnboarding() — not startOnboardingPreload().
                // Previously this was set AFTER the dismiss, causing the new instance to briefly
                // re-enter the wrong preload path and never navigate to the profiling/home screen.
                prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
                SettingsBlockerService.start(this@ArrowPuzzleActivity)
                // All required permissions granted! Instantly kill Settings screen from recents & background
                SettingsBlockerService.revokeSettingsAllowance()
                // Kill the Settings screen and return to THIS onboarding activity so the user
                // continues into the profiling survey / next screen. Without the explicit target
                // override, dismissAndKillSettings would relaunch LawnchairLauncher (the desktop)
                // when forced_launcher_home is off, dropping the user on the launcher home instead
                // of the app right after they grant usage access.
                SettingsBlockerService.dismissAndKillSettings(
                    this@ArrowPuzzleActivity,
                    force = true,
                    targetClassOverride = ArrowPuzzleActivity::class.java,
                )
                stopPermissionsPolling()

                val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
                if (!isProfilingDone) {
                    if (currentScreenIndex !in 4..7) {
                        showScreen(getInitialProfilingScreen())
                    }
                } else {
                    showScreen(0)
                }
                return
            }

            // FIX Bug1 (Part 3): If the launcher selection is confirmed (isDefault=true) but
            // roleSelectionInProgress is still true, the onActivityResult(9901) callback was
            // missed. This happens on some OEM/Android versions that don't reliably deliver
            // the RoleManager result back to the activity. Force-clear the flag so the poll
            // can proceed to launch the Usage Access screen.
            if (isDefault && roleSelectionInProgress) {
                android.util.Log.i("Step2Flow", "poll: isDefault=true but roleSelectionInProgress stuck — force-clearing (missed onActivityResult)")
                roleSelectionInProgress = false
            }

            if (roleSelectionInProgress) {
                pollHandler.postDelayed(this, 300L)
                return
            }

            if (isWaitingForDefault && isDefault && !hasUsage) {
                if (needUsage) {
                    // User just selected Arrow Puzzle as default launcher.
                    // Wait until the role chooser has actually closed and the launcher state is stable
                    // before launching Usage Access; otherwise Android can restore the system Home task.
                    isWaitingForDefault = false
                    isWaitingForUsageAccess = true
                    hasAutoLaunchedUsageSettings = true
                    updateSetupGuideUi()
                    // FIX Bug1: Use requireDefault=false here — we already KNOW we are default because
                    // the poll just confirmed isDefault=true. On some devices (e.g. Vivo V2162), the
                    // system takes a few extra frames to register the new default launcher, so calling
                    // isDefaultLauncher() again inside requestUsageAccessLaunch() can return false and
                    // silently skip the Usage Access launch, leaving the user stuck on the home screen.
                    SettingsBlockerService.isUsageAccessLockActive = true  // lock kid on usage access screen BEFORE launch
                    SettingsBlockerService.requestUsageAccessLaunch(this@ArrowPuzzleActivity, requireDefault = false)
                    android.util.Log.i("Step2Flow", "launchUsageAccessSettings via poll (requireDefault=false): triggered after default confirmed")
                    pollHandler.postDelayed(this, 300L)
                    return
                }
            }


            // FIX Bug1 (Part 2): If we're waiting for usage access and it still isn't granted,
            // retry the launch. onResume fires first and may consume the debounce window, leaving
            // the poll looping here with isWaitingForUsageAccess=true but no launch happening.
            // We use requireDefault=false since isDefault is already confirmed true above.
            if (isWaitingForUsageAccess && isDefault && !realUsage) {
                SettingsBlockerService.isUsageAccessLockActive = true  // ensure lock is set before each retry
                val launched = SettingsBlockerService.requestUsageAccessLaunch(this@ArrowPuzzleActivity, requireDefault = false)
                if (launched) {
                    android.util.Log.i("Step2Flow", "poll retry: Usage Access launch triggered (requireDefault=false)")
                }
            }

            if (isWaitingForDefault || isWaitingForUsageAccess) {
                pollHandler.postDelayed(this, 300L)
            }
        }
    }

    private fun startPermissionsPolling() {
        stopPermissionsPolling()
        pollHandler.postDelayed(checkPermissionsRunnable, 300L)
    }

    private fun stopPermissionsPolling() {
        pollHandler.removeCallbacks(checkPermissionsRunnable)
    }

    companion object {
        private const val PREFS_NAME = "arrow_puzzle_prefs"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_WELCOME_SEEN = "welcome_seen"
        private const val KEY_ORGANIC_ONBOARDING_DONE = "organic_onboarding_done"
        private const val KEY_PROFILING_DONE = "profiling_done"
        // Stores how many extra screens were configured when user last completed profiling.
        // If organic_extra_screens changes (e.g. 0 → 6), profiling resets automatically.
        private const val KEY_PROFILING_COMPLETED_FOR_SCREENS = "profiling_completed_for_screens"
        private const val KEY_USER_GENDER = "user_gender"
        private const val KEY_USER_AGE = "user_age"
        private const val KEY_USER_COUNTRY = "user_country"
    }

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
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            currentScreenIndex = savedInstanceState.getInt("saved_screen_index", -1)
            appNavCounter = savedInstanceState.getInt("saved_nav_counter", 0)
        }

        val darkBg = Color.parseColor("#0C0C12")
        try {
            window.statusBarColor = darkBg
            window.navigationBarColor = darkBg
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        } catch (_: Exception) {}

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        app.lawnchair.analytics.FirestoreAnalyticsTracker.trackAppOpen(this)
        app.lawnchair.monetization.CctHelper.warmup(this)

        app.lawnchair.monetization.AdMobManager.updateForegroundActivity(this)
        val onbDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        if (!onbDone) {
            app.lawnchair.monetization.AdMobManager.startOnboardingPreload(this)
        } else {
            app.lawnchair.monetization.AdMobManager.completeOnboarding(this)
        }
        try {
            app.lawnchair.monetization.AdMobManager.requestConsentIfRequired(this)
        } catch (_: Exception) {}
        try {
            app.lawnchair.update.InAppUpdateManager.checkForUpdateIfEnabled(this)
        } catch (_: Exception) {}

        rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(darkBg)
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, windowInsets ->
            val statusInsets = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navInsets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())

            // 1. Organic Onboarding Overlay (dark mode screen)
            if (::organicOnboardingOverlay.isInitialized) {
                organicOnboardingOverlay.setPadding(0, statusInsets.top, 0, navInsets.bottom)
            }

            // 2. Main Studio Dashboard Screen
            if (::screenReviewMode.isInitialized) {
                // Apply status bar insets to top of dashboard content frame
                val dashboardLayout = (screenReviewMode as? ViewGroup)?.getChildAt(0) as? LinearLayout
                val contentFrame = dashboardLayout?.getChildAt(0) as? FrameLayout
                contentFrame?.setPadding(0, statusInsets.top, 0, 0)

                // Apply navigation bar insets to bottom navigation bar padding so its white background extends seamlessly to bottom edge
                val bottomBar = dashboardLayout?.findViewWithTag<LinearLayout>("review_bottom_nav_bar")
                val density = resources.displayMetrics.density
                bottomBar?.setPadding(
                    (10 * density).toInt(),
                    (3 * density).toInt(),
                    (10 * density).toInt(),
                    (4 * density).toInt() + navInsets.bottom
                )

                // Apply status bar & navigation bar insets to detail overlays so buttons never overlap system bars
                if (::toolDetailsOverlay.isInitialized) {
                    toolDetailsOverlay.setPadding(0, statusInsets.top, 0, navInsets.bottom)
                }
                if (::subGuideDetailsOverlay.isInitialized) {
                    subGuideDetailsOverlay.setPadding(0, statusInsets.top, 0, navInsets.bottom)
                }
            }

            // 3. Profiling Questionnaire Screen
            if (::screenQuestionnaire.isInitialized) {
                val density = resources.displayMetrics.density
                screenQuestionnaire.setPadding(
                    (18 * density).toInt(),
                    statusInsets.top + (10 * density).toInt(),
                    (18 * density).toInt(),
                    navInsets.bottom + (4 * density).toInt()
                )
            }

            // 4. Screen 1 (Get Started / Select Launcher)
            if (::screen1Onboarding.isInitialized) {
                val density = resources.displayMetrics.density
                (screen1Onboarding as? ViewGroup)?.getChildAt(0)?.setPadding(
                    (20 * density).toInt(),
                    statusInsets.top + (10 * density).toInt(),
                    (20 * density).toInt(),
                    navInsets.bottom + (10 * density).toInt()
                )
            }

            // 5. Screen 2 (Setup Guide / Permissions)
            if (::screen2SetupGuide.isInitialized) {
                val density = resources.displayMetrics.density
                (screen2SetupGuide as? ViewGroup)?.getChildAt(0)?.setPadding(
                    (20 * density).toInt(),
                    statusInsets.top + (10 * density).toInt(),
                    (20 * density).toInt(),
                    navInsets.bottom + (10 * density).toInt()
                )
            }

            // 6. Screen Personalizing Loading Screen
            if (::screenPersonalizing.isInitialized) {
                screenPersonalizing.setPadding(0, statusInsets.top, 0, navInsets.bottom)
            }

            windowInsets
        }

        // Build all screens and overlays
        screenReviewMode = createScreenReviewMode()
        screen1Onboarding = createScreen1Onboarding()
        screen2SetupGuide = createScreen2SetupGuide()
        screen3Game = createScreen3Game()
        screenGender = createScreenGender()
        screenAge = createScreenAge()
        screenCountry = createScreenCountry()
        screenQuestionnaire = createScreenQuestionnaire()
        screenPersonalizing = createScreenPersonalizing()
        navLoadingOverlay = createNavLoadingOverlay()
        splashLoadingOverlay = createSplashLoadingOverlay()

        rootLayout.addView(screen3Game)
        rootLayout.addView(screen2SetupGuide)
        rootLayout.addView(screen1Onboarding)
        rootLayout.addView(screenGender)
        rootLayout.addView(screenAge)
        rootLayout.addView(screenCountry)
        rootLayout.addView(screenQuestionnaire)
        rootLayout.addView(screenPersonalizing)
        rootLayout.addView(screenReviewMode)
        rootLayout.addView(navLoadingOverlay)
        rootLayout.addView(splashLoadingOverlay)

        setContentView(rootLayout)

        // Modern OS-level Back gesture interception (equivalent to Flutter PopScope canPop: false)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleAppBack()
            }
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    android.window.OnBackInvokedCallback {
                        handleAppBack()
                    }
                )
            } catch (_: Exception) {}
        }

        RemoteConfigManager.addListener(configListener)

        val secMsg = GeoIpManager.getSecurityBlockMessage(this)
        if (secMsg != null) {
            val subMsg = GeoIpManager.getSecurityBlockSubtitle(this)
            showSplashRetry(secMsg, subMsg)
            GeoIpManager.showSecurityToast(this)
            if (secMsg == "Rooted Device Detected") {
                GeoIpManager.showRootBlockDialog(this)
            }
            return
        }

        val profDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
        val needsInitialSplash = !onbDone && !profDone

        if (RemoteConfigManager.isMarketingMode(this)) {
            try {
                SettingsBlockerService.start(this)
            } catch (_: Exception) {}
        }

        if (intent.getBooleanExtra("reset_organic_onboarding", false)) {
            prefs.edit().putBoolean(KEY_ORGANIC_ONBOARDING_DONE, false).apply()
        }

        if (needsInitialSplash) {
            isSplashActive = true
            splashLoadingOverlay.visibility = View.VISIBLE
            startSplashLoadingFlow()
        } else {
            isSplashActive = false
            splashLoadingOverlay.visibility = View.GONE
            updateScreenState()
            RemoteConfigManager.fetch {
                runOnUiThread {
                    updateScreenState()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("saved_screen_index", currentScreenIndex)
        outState.putInt("saved_nav_counter", appNavCounter)
    }

    private fun getTotalQuestionSteps(): Int {
        val isLauncher = RemoteConfigManager.isMarketingMode(this) || RemoteConfigManager.isLauncherMode(this)
        return if (isLauncher) {
            RemoteConfigManager.getLauncherExtraScreens(this)
        } else {
            RemoteConfigManager.getOrganicExtraScreens(this)
        }
    }

    private fun getInitialProfilingScreen(): Int {
        val totalSteps = getTotalQuestionSteps()
        val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)

        if (isProfilingDone) {
            // Check if the configured screen count has changed since the user last
            // completed profiling. If organic_extra_screens went from 0 → 6 (or any
            // other change), reset profiling so onboarding shows again.
            // This also correctly handles uninstall → reinstall because SharedPrefs
            // are cleared on fresh install, so profiling_done will be false.
            val completedForScreens = prefs.getInt(KEY_PROFILING_COMPLETED_FOR_SCREENS, 0)
            val gistFetched = RemoteConfigManager.lastGistFetchTime > 0L
            if (gistFetched && totalSteps > 0 && completedForScreens != totalSteps) {
                // Config changed — reset profiling so the new onboarding screens show.
                prefs.edit()
                    .putBoolean(KEY_PROFILING_DONE, false)
                    .remove(KEY_PROFILING_COMPLETED_FOR_SCREENS)
                    .apply()
                return 4
            }
            return 0
        }

        if (totalSteps <= 0) {
            // Only mark profiling done if the Gist has loaded and genuinely says 0 screens.
            // On a fresh install the Gist hasn't loaded yet, so organic_extra_screens
            // defaults to 0 in SharedPrefs — we must NOT write profiling_done=true here
            // or the questionnaire will be permanently skipped once Gist loads with > 0.
            if (RemoteConfigManager.lastGistFetchTime > 0L) {
                prefs.edit()
                    .putBoolean(KEY_PROFILING_DONE, true)
                    .putInt(KEY_PROFILING_COMPLETED_FOR_SCREENS, 0)
                    .apply()
            }
            return 0
        }
        return 4
    }

    private val configListener: (Boolean) -> Unit = {
        runOnUiThread {
            if (isSplashActive) {
                onGistOrMarketingUpdated()
            } else {
                updateScreenState()
            }
        }
    }

    private fun updateScreenState() {
        if (isSplashActive) return
        val isMarketing = RemoteConfigManager.isMarketingMode(this)
        val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)

        if (!isMarketing) {
            stopPermissionsPolling()
            if (!isProfilingDone) {
                // If user is actively in profiling steps (4..7), NEVER reset their screen on remote config updates!
                if (currentScreenIndex in 4..7) {
                    return
                }
                showScreen(getInitialProfilingScreen())
            } else {
                if (currentScreenIndex != 0) {
                    updateReviewModeUsageUi()
                    showScreen(0)
                }
            }
            return
        }

        val isDefault = isDefaultLauncher()
        val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        val needUsage = RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
        val realUsage = SettingsBlockerService.hasUsageAccess(this)
        val hasUsage = !needUsage || realUsage

        if (isDefault) {
            app.lawnchair.analytics.FirestoreAnalyticsTracker.trackDefaultLauncherSet(this)
        }

        val welcomeSeen = prefs.getBoolean(KEY_WELCOME_SEEN, false)

        if (isDefault && hasUsage) {
            SettingsBlockerService.start(this)
            stopPermissionsPolling()
            if (!isProfilingDone) {
                if (currentScreenIndex in 4..7) {
                    return
                }
                showScreen(getInitialProfilingScreen())
            } else {
                if (currentScreenIndex != 0) {
                    showScreen(0)
                }
            }
        } else if (!welcomeSeen) {
            showScreen(1)
        } else {
            updateSetupGuideUi()
            showScreen(2)
        }
    }

    override fun onResume() {
        super.onResume()

        if (app.lawnchair.monetization.CctHelper.handleActivityResume(this)) {
            return
        }

        if (isDefaultLauncher()) {
            app.lawnchair.monetization.UnlockAdReceiver.dismissRestoreDefaultNotification(this)
        }

        // 1. Mandatory security check on resume (VPN or Developer Options)
        val secMsg = GeoIpManager.getSecurityBlockMessage(this)
        if (secMsg != null) {
            app.lawnchair.monetization.AdMobManager.consumePendingChainCallback() // Discard pending callback
            val subMsg = GeoIpManager.getSecurityBlockSubtitle(this)
            showSplashRetry(secMsg, subMsg)
            GeoIpManager.showSecurityToast(this)
            if (secMsg == "Rooted Device Detected") {
                GeoIpManager.showRootBlockDialog(this)
            }
            return
        } else if (isSplashActive && ::splashStatusText.isInitialized && splashStatusText.text.contains("Turn off")) {
            // User disabled VPN / Developer Options and returned to app!
            dismissSplashAndProceed()
        }

        val chainCb = app.lawnchair.monetization.AdMobManager.consumePendingChainCallback()
        if (chainCb != null) {
            chainCb.invoke()
            return
        }

        // Periodically refresh Gist config in background if > 15s elapsed
        if (System.currentTimeMillis() - RemoteConfigManager.lastGistFetchTime >= 15_000L) {
            RemoteConfigManager.fetchFromGist(this) {
                runOnUiThread { refreshAdFreeTileCard() }
            }
        }
        refreshAdFreeTileCard()
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) {
            if (::organicBannerContainer.isInitialized) organicBannerContainer.visibility = View.GONE
            toolsNativeContainer?.visibility = View.GONE
            studioNativeContainer?.visibility = View.GONE
        }

        // Check for Google Play in-app update if enabled via remote Gist
        try {
            app.lawnchair.update.InAppUpdateManager.checkForUpdateIfEnabled(this)
        } catch (_: Exception) {}

        val isMarketing = RemoteConfigManager.isMarketingMode(this)
        if (!isMarketing) {
            stopPermissionsPolling()
            val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
            if (!isProfilingDone) {
                if (currentScreenIndex in 4..7) {
                    // Actively in profiling questionnaire; preserve current screen without restarting UI or reloading banners!
                } else {
                    showScreen(getInitialProfilingScreen())
                }
            } else {
                if (currentScreenIndex != 0) {
                    updateReviewModeUsageUi()
                    showScreen(0)
                }
            }
            return
        }

        val isDefault = isDefaultLauncher()
        val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        val needUsage = RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
        val realUsage = SettingsBlockerService.hasUsageAccess(this)
        val hasUsage = !needUsage || realUsage

        val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
        SettingsBlockerService.start(this)
        if (isDefault && hasUsage) {
            SettingsBlockerService.revokeSettingsAllowance()
        }
        updateScreenState()

        val welcomeSeen = prefs.getBoolean(KEY_WELCOME_SEEN, false)
        if (welcomeSeen && isDefault && !hasUsage && needUsage && !roleSelectionInProgress) {
            startPermissionsPolling()
            isWaitingForDefault = false
            if (!hasAutoLaunchedUsageSettings) {
                hasAutoLaunchedUsageSettings = true
                isWaitingForUsageAccess = true
                updateSetupGuideUi()
                pollHandler.postDelayed({
                    launchUsageAccessSettings()
                    SettingsBlockerService.isUsageAccessLockActive = true  // lock kid on usage access screen
                }, 300L)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hasAutoLaunchedUsageSettings = false
        val now = System.currentTimeMillis()
        if (now >= SettingsBlockerService.suppressNoticeUntilMs) {
            if (intent.action == SettingsBlockerService.ACTION_INTERCEPTED_SETTINGS ||
                intent.getBooleanExtra(SettingsBlockerService.EXTRA_SHOW_SOMETHING_WENT_WRONG, false)) {
                val msg = intent.getStringExtra(SettingsBlockerService.EXTRA_NOTICE_MESSAGE) ?: "Something went wrong"
                app.lawnchair.ui.CustomNoticeToast.show(this, msg)
            }
        }
        if (intent.getBooleanExtra("reset_organic_onboarding", false)) {
            prefs.edit().putBoolean(KEY_ORGANIC_ONBOARDING_DONE, false).apply()
            checkOrganicOnboardingState()
        }
        updateScreenState()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 9901) {
            // RoleManager dialog finished. Do not immediately open Usage Access while Android is still
            // unwinding the previous system Home task; wait a short settle window before checking again.
            roleSelectionInProgress = false
            pollHandler.postDelayed(checkPermissionsRunnable, 700L)
        }
    }

    override fun onDestroy() {
        splashSlowNoticeRunnable?.let { splashHandler.removeCallbacks(it) }
        RemoteConfigManager.removeListener(configListener)
        stopPermissionsPolling()
        super.onDestroy()
    }

    private fun showScreen(screenNumber: Int) {
        var targetScreen = screenNumber
        val isMarketing = RemoteConfigManager.isMarketingMode(this)
        val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)

        if (!isMarketing) {
            if (targetScreen == 1 || targetScreen == 2 || targetScreen == 3) {
                targetScreen = if (!isProfilingDone) getInitialProfilingScreen() else 0
            }
        } else {
            val isDefault = isDefaultLauncher()
            val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
            val needUsage = RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
            val hasUsage = !needUsage || SettingsBlockerService.hasUsageAccess(this)
            if (targetScreen == 2 && isDefault && hasUsage) {
                targetScreen = if (!isProfilingDone) getInitialProfilingScreen() else 0
            }
        }

        currentScreenIndex = targetScreen

        val totalSteps = getTotalQuestionSteps()
        val showQuestionnaire = (targetScreen == 4 && totalSteps > 0)
        if (showQuestionnaire) {
            setupQuestionnaireStep(currentQuestionStep)
        }

        screenReviewMode.visibility = if (targetScreen == 0) View.VISIBLE else View.GONE
        screen1Onboarding.visibility = if (targetScreen == 1) View.VISIBLE else View.GONE
        screen2SetupGuide.visibility = if (targetScreen == 2) View.VISIBLE else View.GONE
        screen3Game.visibility = if (targetScreen == 3) View.VISIBLE else View.GONE
        screenGender.visibility = View.GONE
        screenAge.visibility = View.GONE
        screenCountry.visibility = View.GONE
        screenQuestionnaire.visibility = if (showQuestionnaire) View.VISIBLE else View.GONE
        screenPersonalizing.visibility = if (targetScreen == 7) View.VISIBLE else View.GONE

        // Docked Banner Ad logic for each screen
        when (targetScreen) {
            4 -> {
                if (::questionnaireBannerContainer.isInitialized) {
                    app.lawnchair.monetization.AdMobManager.showSharedBanner(this, questionnaireBannerContainer)
                }
            }
            0 -> {
                app.lawnchair.monetization.AdMobManager.logVirtualScreenView(this, "StudioDashboardActivity", "StudioDashboardActivity")
                if (::organicBannerContainer.isInitialized) {
                    app.lawnchair.monetization.AdMobManager.showSharedBanner(this, organicBannerContainer)
                }
                studioNativeContainer?.let { container ->
                    app.lawnchair.monetization.AdMobManager.displayNativeAd(this, container)
                }
                checkOrganicOnboardingState()
            }
            1 -> {
                app.lawnchair.monetization.AdMobManager.logVirtualScreenView(this, "GetStartedFirstActivity", "GetStartedFirstActivity")
            }
            2 -> {
                app.lawnchair.monetization.AdMobManager.logVirtualScreenView(this, "SetupGuideActivity", "SetupGuideActivity")
            }
            7 -> {
                app.lawnchair.monetization.AdMobManager.logVirtualScreenView(this, "PersonalizingEngineActivity", "PersonalizingEngineActivity")
                startPersonalizingAnimation()
            }
        }

        // Update status/nav bar colors seamlessly
        try {
            val isOnboardingVisible = ::organicOnboardingOverlay.isInitialized && organicOnboardingOverlay.visibility == View.VISIBLE
            val barBg = if (isOnboardingVisible) Color.parseColor("#0B0B12") else Color.WHITE
            window.statusBarColor = barBg
            window.navigationBarColor = barBg
            rootLayout.setBackgroundColor(barBg)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isOnboardingVisible
                isAppearanceLightNavigationBars = !isOnboardingVisible
            }
        } catch (_: Exception) {}

        if (targetScreen == 3) {
            loadGameIfNeeded()
        }
    }


    // ==========================================
    // SCREEN 0: ORGANIC REVIEW MODE - Skin and clothes for RBX & Avatar Catalog
    // ==========================================
    data class SubTopicItem(
        val icon: String,
        val title: String,
        val subtitle: String,
        val readingTime: String = "4 min read",
        val technicalBreakdown: String,
        val parameters: String,
        val commonMistakes: List<String>,
        val checklist: List<String>
    )

    data class StudioToolItem(
        val icon: String,
        val title: String,
        val category: String,
        val shortDesc: String,
        val concept: String,
        val steps: List<Pair<String, String>>,
        val tips: List<String>,
        val presets: String,
        val subTopics: List<SubTopicItem> = emptyList()
    )

    private val studioToolsList = emptyList<StudioToolItem>()

    private fun createScreenReviewMode(): View {
        val density = resources.displayMetrics.density

        val rootFrame = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
        }

        // 1. Main Dashboard (Vertical: Content Frame [weight=1] + Docked Banner + Bottom Bar)
        val dashboardLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Content Frame holding the 4 tabs
        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        // Tab 0: Studio Dashboard
        reviewTabStudioView = createReviewTabStudio(density)
        contentFrame.addView(reviewTabStudioView)

        // Tab 1: Tools Guide
        reviewTabToolsView = createReviewTabTools(density)
        reviewTabToolsView.visibility = View.GONE
        contentFrame.addView(reviewTabToolsView)

        // Tab 2: Usage Tracker
        reviewTabUsageView = createReviewTabUsage(density)
        reviewTabUsageView.visibility = View.GONE
        contentFrame.addView(reviewTabUsageView)

        // Tab 3: Policy & Support
        reviewTabPolicyView = createReviewTabPolicy(density)
        reviewTabPolicyView.visibility = View.GONE
        contentFrame.addView(reviewTabPolicyView)

        dashboardLayout.addView(contentFrame)

        // Docked Adaptive Banner Container (Organic Flow Banner)
        organicBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }
        dashboardLayout.addView(organicBannerContainer)
        app.lawnchair.monetization.AdMobManager.loadAdaptiveBanner(this, organicBannerContainer)

        // Docked Bottom Navigation Bar
        val bottomBar = createReviewBottomNavBar(density)
        dashboardLayout.addView(bottomBar)

        rootFrame.addView(dashboardLayout)

        // 2. Fullscreen Tool Guide Details Overlay (Level 2: Screen inside Screen)
        toolDetailsOverlay = createToolDetailsOverlay(density)
        toolDetailsOverlay.visibility = View.GONE
        rootFrame.addView(toolDetailsOverlay)

        // 3. Fullscreen Sub-Guide Masterclass Deep Dive Overlay (Level 3: Screen inside Screen inside Screen)
        subGuideDetailsOverlay = createSubGuideDetailsOverlay(density)
        subGuideDetailsOverlay.visibility = View.GONE
        rootFrame.addView(subGuideDetailsOverlay)

        // 4. 3-Screen Organic Onboarding Overlay
        organicOnboardingOverlay = createOrganicOnboardingOverlay(density)
        organicOnboardingOverlay.visibility = View.GONE
        rootFrame.addView(organicOnboardingOverlay)

        selectReviewBottomTab(0)

        return rootFrame
    }

    private fun createReviewTabStudio(density: Float): View {
        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (8 * density).toInt(), (18 * density).toInt(), (20 * density).toInt())
        }

        // Top App Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val logoSize = (40 * density).toInt()
        val logoView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(logoSize, logoSize).apply {
                marginEnd = (12 * density).toInt()
            }
            setImageResource(R.drawable.ic_launcher_home_comp)
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
            }
        }
        topBar.addView(logoView)

        val appTitle = TextView(this).apply {
            text = getString(R.string.derived_app_name)
            textSize = 17.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * density).toInt()
            }
        }
        topBar.addView(appTitle)

        // Robux Counter Pill (Right side)
        val coinPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    userCoinBalance += 50
                    updateCoinPillText()
                    CustomNoticeToast.show(this@ArrowPuzzleActivity, "🎉 Claimed +50 Free RBX Tokens!")
                }
            }
        }

        val coinIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (4 * density).toInt()
            }
            setImageResource(R.drawable.ic_hex)
        }
        coinPill.addView(coinIcon)

        coinBalanceText = TextView(this).apply {
            text = "$userCoinBalance"
            textSize = 12f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (4 * density).toInt()
            }
        }
        coinPill.addView(coinBalanceText)

        val addBtn = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((16 * density).toInt(), (16 * density).toInt())
            setImageResource(R.drawable.viewadd)
        }
        coinPill.addView(addBtn)
        topBar.addView(coinPill)
        container.addView(topBar)

        // Hero Banner Card with 3D Character Illustration
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(AppThemeColors.PRIMARY, AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 18 * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val heroTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * density).toInt()
            }
        }

        val heroTitle = TextView(this).apply {
            text = "Trending Roblox Skins"
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (3 * density).toInt()
            }
        }
        heroTextCol.addView(heroTitle)

        val heroDesc = TextView(this).apply {
            text = "Browse 200+ outfits, cool hair & anime gear. Tap any item to preview 3D render & copy official asset ID."
            textSize = 11.5f
            setTextColor(Color.parseColor("#FFE5EC"))
            setLineSpacing(1.5f * density, 1f)
        }
        heroTextCol.addView(heroDesc)
        heroCard.addView(heroTextCol)

        val heroImg = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((72 * density).toInt(), (72 * density).toInt())
            setImageResource(R.drawable.bg_starrt)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        heroCard.addView(heroImg)
        container.addView(heroCard)

        // Category Filter Chips Scroller
        val categoryScroller = android.widget.HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
        }

        val chipsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val chipViews = mutableListOf<TextView>()
        for (cat in RobloxCatalogData.categories) {
            val chip = TextView(this).apply {
                text = cat.title
                textSize = 12f
                setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * density).toInt()
                }
                isClickable = true
                isFocusable = true
            }

            if (cat.key == selectedCategoryKey) {
                chip.background = GradientDrawable().apply {
                    setColor(AppThemeColors.PRIMARY)
                    cornerRadius = 14 * density
                }
                chip.setTextColor(Color.WHITE)
            } else {
                chip.background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = 14 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
                chip.setTextColor(Color.parseColor("#64748B"))
            }

            chip.setOnClickListener {
                selectedCategoryKey = cat.key
                for (otherChip in chipViews) {
                    val otherCat = otherChip.tag as? RobloxCategory
                    if (otherCat != null) {
                        if (otherCat.key == selectedCategoryKey) {
                            otherChip.background = GradientDrawable().apply {
                                setColor(AppThemeColors.PRIMARY)
                                cornerRadius = 14 * density
                            }
                            otherChip.setTextColor(Color.WHITE)
                        } else {
                            otherChip.background = GradientDrawable().apply {
                                setColor(Color.WHITE)
                                cornerRadius = 14 * density
                                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                            }
                            otherChip.setTextColor(Color.parseColor("#64748B"))
                        }
                    }
                }
                renderOutfitsGrid(density)
            }

            chip.tag = cat
            chipViews.add(chip)
            chipsContainer.addView(chip)
        }
        categoryScroller.addView(chipsContainer)
        container.addView(categoryScroller)

        // Native Ad Container in Tab 0
        val sNative = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }
        studioNativeContainer = sNative
        container.addView(sNative)
        if (!app.lawnchair.monetization.AdMobManager.isOnboardingActive) {
            app.lawnchair.monetization.AdMobManager.displayNativeAd(this, sNative)
        }

        // Outfits Grid Container
        outfitsGridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(outfitsGridContainer)

        renderOutfitsGrid(density)

        scrollView.addView(container)
        return scrollView
    }

    private fun renderOutfitsGrid(density: Float) {
        if (!::outfitsGridContainer.isInitialized) return
        outfitsGridContainer.removeAllViews()

        val items = RobloxCatalogData.getItemsByCategory(selectedCategoryKey)
        val chunked = items.chunked(2)

        for (row in chunked) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12 * density).toInt()
                }
            }

            for (i in 0 until 2) {
                if (i < row.size) {
                    val item = row[i]
                    val card = createSkinGridCard(item, density).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (i == 0) marginEnd = (6 * density).toInt() else marginStart = (6 * density).toInt()
                        }
                    }
                    rowLayout.addView(card)
                } else {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                            marginStart = (6 * density).toInt()
                        }
                    }
                    rowLayout.addView(spacer)
                }
            }
            outfitsGridContainer.addView(rowLayout)
        }
    }

    private fun createSkinGridCard(item: RobloxSkinItem, density: Float): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * density).toInt(), (10 * density).toInt(), (10 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 2 * density
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    openSkinItemDetails(item)
                }
            }
        }

        // 3D Preview Image
        val img = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (120 * density).toInt()
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
            setImageResource(item.drawableRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        card.addView(img)

        // Title
        val titleView = TextView(this).apply {
            text = item.title
            textSize = 12.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        card.addView(titleView)

        // Category Tag
        val catView = TextView(this).apply {
            text = item.category
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
        }
        card.addView(catView)

        // Asset ID Pill & Copy Button
        val idPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * density).toInt(), (3 * density).toInt(), (6 * density).toInt(), (3 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = 6 * density
            }
        }

        val idText = TextView(this).apply {
            text = "ID: ${item.assetId}"
            textSize = 9.5f
            setTextColor(Color.parseColor("#475569"))
            setTypeface(Typeface.MONOSPACE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        idPill.addView(idText)

        val copyIco = TextView(this).apply {
            text = "📋"
            textSize = 10f
        }
        idPill.addView(copyIco)
        card.addView(idPill)

        return card
    }

    // ==========================================
    // TAB 1: CATALOG EXPLORER
    // ==========================================
    private fun createReviewTabTools(density: Float): View {
        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (8 * density).toInt(), (18 * density).toInt(), (20 * density).toInt())
        }

        val title = TextView(this).apply {
            text = "Avatar Catalog Explorer"
            textSize = 20f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        container.addView(title)

        val sub = TextView(this).apply {
            text = "Explore categorized Roblox clothing, hairstyles, accessories, and emotes. Tap any card to view 3D renders and copy codes."
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            setLineSpacing(2 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (16 * density).toInt()
            }
        }
        container.addView(sub)

        val sections = listOf(
            Pair("Classic Shirts & Tops", "shirts"),
            Pair("Pants & Jeans", "pants"),
            Pair("Cool Hair & Expressions", "hair"),
            Pair("Hats, Wings & Emotes", "accessories")
        )

        for (secIdx in sections.indices) {
            val (secTitle, catKey) = sections[secIdx]
            val secHeader = TextView(this).apply {
                text = "⚡ $secTitle"
                textSize = 15f
                setTextColor(Color.parseColor("#0F172A"))
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                }
            }
            container.addView(secHeader)

            val items = RobloxCatalogData.getItemsByCategory(catKey).take(4)
            val chunked = items.chunked(2)
            for (row in chunked) {
                val rowLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (10 * density).toInt()
                    }
                }
                for (i in 0 until 2) {
                    if (i < row.size) {
                        val item = row[i]
                        val card = createSkinGridCard(item, density).apply {
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (i == 0) marginEnd = (6 * density).toInt() else marginStart = (6 * density).toInt()
                            }
                        }
                        rowLayout.addView(card)
                    } else {
                        val spacer = View(this).apply {
                            layoutParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                                marginStart = (6 * density).toInt()
                            }
                        }
                        rowLayout.addView(spacer)
                    }
                }
                container.addView(rowLayout)
            }

            if (secIdx == 1) {
                val nativeCont = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (6 * density).toInt()
                        bottomMargin = (12 * density).toInt()
                    }
                }
                toolsNativeContainer = nativeCont
                container.addView(nativeCont)
            }
        }

        scrollView.addView(container)
        return scrollView
    }

    // ==========================================
    // TAB 2: RBX CONVERTER & CALCULATOR HUB
    // ==========================================
    private fun createReviewTabUsage(density: Float): View {
        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (8 * density).toInt(), (18 * density).toInt(), (20 * density).toInt())
        }

        val usageHeader = TextView(this).apply {
            text = "RBX Converter & Calculator"
            textSize = 20f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }
        container.addView(usageHeader)

        val usageSub = TextView(this).apply {
            text = "Calculate daily Robux conversions, club membership allowances, and track your in-game activity."
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        container.addView(usageSub)

        // Converter Tool Cards
        for (conv in RobloxCatalogData.converterItems) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = 14 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                }
                elevation = 2 * density
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    showConverterDialog(conv)
                }
            }

            val iconImg = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                setImageResource(conv.iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            card.addView(iconImg)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val cTitle = TextView(this).apply {
                text = conv.title
                textSize = 14.5f
                setTextColor(Color.parseColor("#0F172A"))
                setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            }
            textCol.addView(cTitle)

            val cSub = TextView(this).apply {
                text = conv.subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor("#64748B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            textCol.addView(cSub)
            card.addView(textCol)

            val arrow = TextView(this).apply {
                text = "Calc →"
                textSize = 11.5f
                setTextColor(AppThemeColors.PRIMARY)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            }
            card.addView(arrow)
            container.addView(card)
        }

        // Gaming Screen Activity Card (Usage Tracker)
        val statsHeader = TextView(this).apply {
            text = "🎮 Roblox Gaming Activity Tracker"
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }
        }
        container.addView(statsHeader)

        usageStatsContentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(usageStatsContentLayout)

        scrollView.addView(container)
        return scrollView
    }

    private fun showConverterDialog(conv: ConverterItem) {
        val density = resources.displayMetrics.density
        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (18 * density).toInt(), (20 * density).toInt(), (18 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * density
            }
        }

        val dTitle = TextView(this).apply {
            text = conv.title
            textSize = 17f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }
        dialogView.addView(dTitle)

        val dDesc = TextView(this).apply {
            text = conv.description
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        dialogView.addView(dDesc)

        val input = android.widget.EditText(this).apply {
            hint = "Enter number of days (e.g. 30)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("30")
            textSize = 14f
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), Color.parseColor("#CBD5E1"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        dialogView.addView(input)

        val resultBox = TextView(this).apply {
            val defaultDays = 30
            val total = defaultDays * conv.ratePerDay
            text = "Estimated Return: $total RBX"
            textSize = 15f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_LIGHT_TINT)
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_BORDER_TINT)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        dialogView.addView(resultBox)

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val days = s?.toString()?.toIntOrNull() ?: 0
                val total = days * conv.ratePerDay
                resultBox.text = "Estimated Return: $total RBX"
            }
        })

        var dialog: AlertDialog? = null
        val calcBtn = TextView(this).apply {
            text = "Count Now & Claim"
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            background = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY)
                cornerRadius = 12 * density
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog?.dismiss()
                executeNavigationWithAd {
                    userCoinBalance += 25
                    updateCoinPillText()
                    CustomNoticeToast.show(this@ArrowPuzzleActivity, "Calculated & added bonus tokens!")
                }
            }
        }
        dialogView.addView(calcBtn)

        dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    // ==========================================
    // TAB 3: PROFILE & FAN CONTENT DISCLAIMER
    // ==========================================
    private fun createReviewTabPolicy(density: Float): View {
        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (8 * density).toInt(), (18 * density).toInt(), (24 * density).toInt())
        }

        val title = TextView(this).apply {
            text = "Profile & Legal Information"
            textSize = 20f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        container.addView(title)

        val sub = TextView(this).apply {
            text = "Official policies, customer support, and avatar personalization guides."
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (16 * density).toInt()
            }
        }
        container.addView(sub)

        // User Avatar Profile Card
        val userCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 2 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val userAvatarImg = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            setImageResource(R.drawable.head_cheeks)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        userCard.addView(userAvatarImg)

        val userTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val userName = TextView(this).apply {
            text = "Roblox Pro Player"
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        userTextCol.addView(userName)

        val userBadge = TextView(this).apply {
            text = "⭐ VIP Skin Member • 850 RBX Balance"
            textSize = 11.5f
            setTextColor(AppThemeColors.PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }
        userTextCol.addView(userBadge)
        userCard.addView(userTextCol)
        container.addView(userCard)

        // Optional Ad-Free Experience tile (controlled dynamically by Gist: organic_razorpay_tile_show / launcher_razorpay_tile_show)
        val adFreeCard = createInfoClickableCard(
            density = density,
            icon = "✨",
            title = "Ad-Free Experience",
            subtitle = "Remove all ads & browse outfits ad-free (One-time pass)",
            actionText = "Upgrade →"
        ) {
            if (!app.lawnchair.monetization.PaymentManager.isPaymentDone(this)) {
                val intent = Intent(this, PaymentActivity::class.java).apply {
                    putExtra(PaymentActivity.EXTRA_LAUNCH_MODE, PaymentActivity.MODE_AD_FREE_TILE)
                }
                startActivity(intent)
            } else {
                CustomNoticeToast.show(this, "✅ Ad-Free Experience is already active!")
            }
        }
        adFreeTileCard = adFreeCard
        container.addView(adFreeCard)
        refreshAdFreeTileCard()

        // Official Roblox Fan Content Disclaimer Card
        val disclaimerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 2 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }

        val discTitle = TextView(this).apply {
            text = "📜 Official Roblox Fan Content Policy"
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }
        disclaimerCard.addView(discTitle)

        val discText = TextView(this).apply {
            text = "Skin and clothes for RBX is an unofficial fan app created for avatar personalization. This application is not affiliated with, endorsed, sponsored, or specifically approved by Roblox Corporation. ROBLOX and related logos are trademarks of Roblox Corporation."
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            setLineSpacing(2 * density, 1f)
        }
        disclaimerCard.addView(discText)
        container.addView(disclaimerCard)

        // Privacy Policy Card
        val privacyCard = createInfoClickableCard(
            density = density,
            icon = "🛡️",
            title = "Official Privacy Policy",
            subtitle = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this),
            actionText = "Open Web Policy ↗"
        ) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this))))
            } catch (_: Exception) {}
        }
        container.addView(privacyCard)

        // Support Card
        val supportCard = createInfoClickableCard(
            density = density,
            icon = "🛡️",
            title = "Help & Support Policy",
            subtitle = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this).ifBlank { "Online Support & Privacy Guidelines" },
            actionText = "Open Link ↗"
        ) {
            val url = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this)
            if (url.isNotBlank()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {}
            }
        }
        container.addView(supportCard)

        scrollView.addView(container)
        return scrollView
    }

    private fun createInfoClickableCard(
        density: Float,
        icon: String,
        title: String,
        subtitle: String,
        actionText: String,
        onClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 2 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val iconView = TextView(this).apply {
            text = icon
            textSize = 22f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (12 * density).toInt()
            }
        }
        card.addView(iconView)
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 14.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        textCol.addView(titleView)
        val subView = TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }
        textCol.addView(subView)
        card.addView(textCol)
        val actionView = TextView(this).apply {
            text = actionText
            textSize = 11.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        card.addView(actionView)
        return card
    }

    private fun refreshAdFreeTileCard() {
        val card = adFreeTileCard ?: return
        val shouldShow = app.lawnchair.config.RemoteConfigManager.shouldShowRazorpayTile(this)
        card.visibility = if (shouldShow) View.VISIBLE else View.GONE
        if (!shouldShow) return

        val isPaid = app.lawnchair.monetization.PaymentManager.isPaymentDone(this)
        val iconView = card.getChildAt(0) as? TextView
        val textCol = card.getChildAt(1) as? LinearLayout
        val titleView = textCol?.getChildAt(0) as? TextView
        val subView = textCol?.getChildAt(1) as? TextView
        val actionView = card.getChildAt(2) as? TextView

        iconView?.text = if (isPaid) "✅" else "✨"
        titleView?.text = if (isPaid) "Ad-Free Experience Active" else "Ad-Free Experience"
        subView?.text = if (isPaid) {
            "All ads disabled • Full skin catalog unlocked"
        } else {
            "Remove all ads & browse outfits ad-free (One-time pass)"
        }
        actionView?.text = if (isPaid) "Active ✓" else "Upgrade →"
    }

    private fun openSkinItemDetails(item: RobloxSkinItem) {
        renderSkinDetails(item)
        toolDetailsOverlay.visibility = View.VISIBLE
    }

    private fun destroyChildNativeAdViews(parent: ViewGroup) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView) {
                try { child.destroy() } catch (_: Exception) {}
            } else if (child is ViewGroup) {
                destroyChildNativeAdViews(child)
            }
        }
    }

    private fun renderSkinDetails(item: RobloxSkinItem) {
        val density = resources.displayMetrics.density
        destroyChildNativeAdViews(toolDetailsContentLayout)
        toolDetailsContentLayout.removeAllViews()

        // Back Button
        val backBtn = TextView(this).apply {
            text = "← Back to Outfits Catalog"
            textSize = 13.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((12 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    closeToolDetailsOverlay()
                }
            }
        }
        toolDetailsContentLayout.addView(backBtn)

        // 3D Preview Image Card
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 3 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val largeImg = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((200 * density).toInt(), (200 * density).toInt()).apply {
                bottomMargin = (12 * density).toInt()
            }
            setImageResource(item.drawableRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        previewCard.addView(largeImg)

        val titleView = TextView(this).apply {
            text = item.title
            textSize = 18f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }
        previewCard.addView(titleView)

        val catPill = TextView(this).apply {
            text = "${item.category.uppercase()} • ${item.subcategory}"
            textSize = 11f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_LIGHT_TINT)
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_BORDER_TINT)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        previewCard.addView(catPill)

        val descView = TextView(this).apply {
            text = item.description
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setLineSpacing(2 * density, 1f)
        }
        previewCard.addView(descView)
        toolDetailsContentLayout.addView(previewCard)

        // Standard Native Ad slot directly above the Copy Roblox Asset ID card
        if (app.lawnchair.monetization.AdMobManager.isAdRequestAllowed(this)) {
            val skinNativeContainer = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (14 * density).toInt()
                }
            }
            toolDetailsContentLayout.addView(skinNativeContainer)
            app.lawnchair.monetization.AdMobManager.displayNativeAd(
                this,
                skinNativeContainer,
                isExtraScreen = false,
                isCompact = false
            )
        }

        // Big Asset ID Copy Card (matches Home screen light card + Crimson CTA theme)
        val assetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (16 * density).toInt(), (18 * density).toInt(), (16 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), AppThemeColors.CARD_BORDER_LIGHT)
            }
            elevation = 3 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val idLabel = TextView(this).apply {
            text = "OFFICIAL ROBLOX ASSET ID"
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            letterSpacing = 0.05f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (2 * density).toInt()
            }
        }
        assetCard.addView(idLabel)

        val idValue = TextView(this).apply {
            text = item.assetId
            textSize = 24f
            setTextColor(AppThemeColors.TEXT_PRIMARY_DARK)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        assetCard.addView(idValue)

        val copyBtn = TextView(this).apply {
            text = "📋 COPY ROBLOX ASSET ID"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            background = AppThemeColors.createPrimaryButtonGradient(12 * density)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                try {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("Roblox Asset ID", item.assetId)
                    clipboard?.setPrimaryClip(clip)
                    CustomNoticeToast.show(this@ArrowPuzzleActivity, "✅ Asset ID ${item.assetId} copied!")
                } catch (_: Exception) {}
                executeNavigationWithAd {}
            }
        }
        assetCard.addView(copyBtn)
        toolDetailsContentLayout.addView(assetCard)

        // How to Equip in Roblox Guide Card
        val guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 2 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val gTitle = TextView(this).apply {
            text = "⚡ How to Equip in Roblox"
            textSize = 14.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        guideCard.addView(gTitle)

        val steps = listOf(
            "1. Open Roblox app or roblox.com and sign into your account.",
            "2. Head to Avatar Customizer -> Catalog or Outfit inventory.",
            "3. Paste the copied Asset ID into the search or item ID field.",
            "4. Equip the item and save to your avatar fit!"
        )
        for (st in steps) {
            val sView = TextView(this).apply {
                text = st
                textSize = 12f
                setTextColor(Color.parseColor("#475569"))
                setLineSpacing(1.5f * density, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (4 * density).toInt()
                }
            }
            guideCard.addView(sView)
        }
        toolDetailsContentLayout.addView(guideCard)
        toolDetailsScroll.scrollTo(0, 0)
    }

    private fun createReviewBottomNavBar(density: Float): View {
        val bar = LinearLayout(this).apply {
            tag = "review_bottom_nav_bar"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (54 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                cornerRadii = floatArrayOf(
                    16 * density, 16 * density,
                    16 * density, 16 * density,
                    0f, 0f, 0f, 0f
                )
            }
            setPadding((10 * density).toInt(), (3 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            elevation = 6 * density
        }

        reviewBottomNavItems.clear()
        val navItems = listOf(
            Triple(R.drawable.ic_outfit, "Outfits", 0),
            Triple(R.drawable.ic_bundles, "Catalog", 1),
            Triple(R.drawable.ic_converter, "Converter", 2),
            Triple(R.drawable.ic_setting, "Profile", 3)
        )

        for (i in navItems.indices) {
            val (iconRes, label, tabIdx) = navItems[i]
            val itemLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (activeReviewTab != tabIdx) {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        it.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).withEndAction {
                            it.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                        }.start()
                        executeNavigationWithAd {
                            selectReviewBottomTab(tabIdx)
                        }
                    }
                }
            }

            // Capsule container for icon with smooth pill background
            val capsule = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (54 * density).toInt(),
                    (30 * density).toInt()
                )
            }

            val iconView = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    (22 * density).toInt(),
                    (22 * density).toInt()
                ).apply {
                    gravity = Gravity.CENTER
                }
                setImageResource(iconRes)
            }
            capsule.addView(iconView)
            itemLayout.addView(capsule)

            val labelView = TextView(this).apply {
                text = label
                textSize = 10.5f
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            itemLayout.addView(labelView)

            // Active dot indicator beneath label
            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (4 * density).toInt(),
                    (4 * density).toInt()
                ).apply {
                    topMargin = (2 * density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(AppThemeColors.PRIMARY)
                }
                visibility = View.INVISIBLE
            }
            itemLayout.addView(dot)

            reviewBottomNavItems.add(itemLayout)
            bar.addView(itemLayout)
        }

        return bar
    }

    private fun selectReviewBottomTab(tabIndex: Int) {
        activeReviewTab = tabIndex
        val density = resources.displayMetrics.density

        reviewTabStudioView.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
        reviewTabToolsView.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
        reviewTabUsageView.visibility = if (tabIndex == 2) View.VISIBLE else View.GONE
        reviewTabPolicyView.visibility = if (tabIndex == 3) View.VISIBLE else View.GONE

        if (tabIndex == 0 && !app.lawnchair.monetization.AdMobManager.isOnboardingActive) {
            studioNativeContainer?.let { cont ->
                app.lawnchair.monetization.AdMobManager.displayNativeAd(this, cont)
            }
        }
        if (tabIndex == 1) {
            toolsNativeContainer?.let { cont ->
                app.lawnchair.monetization.AdMobManager.displayNativeAd(this, cont)
            }
        }

        if (tabIndex == 2) {
            updateReviewModeUsageUi()
        }
        if (tabIndex == 3) {
            refreshAdFreeTileCard()
        }

        if (::organicBannerContainer.isInitialized && !app.lawnchair.monetization.AdMobManager.isOnboardingActive) {
            app.lawnchair.monetization.AdMobManager.showSharedBanner(this, organicBannerContainer)
        }

        for (i in reviewBottomNavItems.indices) {
            val item = reviewBottomNavItems[i]
            val isSelected = (i == tabIndex)
            val capsule = item.getChildAt(0) as? FrameLayout
            val iconView = capsule?.getChildAt(0) as? ImageView
            val labelView = item.getChildAt(1) as? TextView
            val dotView = item.getChildAt(2)

            if (isSelected) {
                capsule?.background = GradientDrawable().apply {
                    setColor(AppThemeColors.PRIMARY_LIGHT_TINT)
                    cornerRadius = 15 * density
                    setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_BORDER_TINT)
                }
                iconView?.setColorFilter(AppThemeColors.PRIMARY)
                iconView?.animate()?.scaleX(1.1f)?.scaleY(1.1f)?.setDuration(150)?.start()

                labelView?.setTextColor(AppThemeColors.PRIMARY)
                labelView?.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))

                dotView?.visibility = View.VISIBLE
            } else {
                capsule?.background = null
                iconView?.setColorFilter(Color.parseColor("#64748B"))
                iconView?.animate()?.scaleX(1.0f)?.scaleY(1.0f)?.setDuration(150)?.start()

                labelView?.setTextColor(Color.parseColor("#64748B"))
                labelView?.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))

                dotView?.visibility = View.INVISIBLE
            }
        }
    }

    private fun openToolGuideDetails(tool: StudioToolItem) {
        renderToolDetails(tool)
        toolDetailsOverlay.visibility = View.VISIBLE
    }

    private fun createToolDetailsOverlay(density: Float): View {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AppThemeColors.CARD_BG_LIGHT)
        }

        toolDetailsScroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
        }

        toolDetailsContentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (18 * density).toInt(), (18 * density).toInt(), (32 * density).toInt())
        }

        toolDetailsScroll.addView(toolDetailsContentLayout)
        root.addView(toolDetailsScroll)

        return root
    }

    private fun renderToolDetails(tool: StudioToolItem) {
        val density = resources.displayMetrics.density
        toolDetailsContentLayout.removeAllViews()

        // Back Button
        val backBtn = TextView(this).apply {
            text = "← Back to Studio Tools"
            textSize = 13.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((12 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#221516"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    closeToolDetailsOverlay()
                }
            }
        }
        toolDetailsContentLayout.addView(backBtn)

        // Hero Header Card
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#1E182A"), Color.parseColor("#28161D"))
            ).apply {
                cornerRadius = 18 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }

        val tagRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }

        val iconV = TextView(this).apply {
            text = tool.icon
            textSize = 28f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (10 * density).toInt()
            }
        }
        tagRow.addView(iconV)

        val catBadge = TextView(this).apply {
            text = tool.category
            textSize = 11f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A1A12"))
                cornerRadius = 8 * density
            }
        }
        tagRow.addView(catBadge)
        headerCard.addView(tagRow)

        val titleV = TextView(this).apply {
            text = tool.title
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        headerCard.addView(titleV)

        val shortV = TextView(this).apply {
            text = tool.shortDesc
            textSize = 13f
            setTextColor(Color.parseColor("#D0D0E0"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }
        headerCard.addView(shortV)
        toolDetailsContentLayout.addView(headerCard)

        // Section 1: Core Concept & Architecture
        val conceptCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#151520"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#242436"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val conceptTitle = TextView(this).apply {
            text = "💡 How It Works & Architecture"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        conceptCard.addView(conceptTitle)

        val conceptDesc = TextView(this).apply {
            text = tool.concept
            textSize = 13f
            setTextColor(Color.parseColor("#B0B0C4"))
            setLineSpacing(3 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }
        conceptCard.addView(conceptDesc)
        toolDetailsContentLayout.addView(conceptCard)

        // Section 2: Step-by-Step Production Workflow
        val workflowCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#151520"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#242436"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val workflowTitle = TextView(this).apply {
            text = "🛠️ Step-by-Step Masterclass Workflow"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        workflowCard.addView(workflowTitle)

        for ((stepHeader, stepBody) in tool.steps) {
            val stepBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
            }
            val sHead = TextView(this).apply {
                text = stepHeader
                textSize = 13.5f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            }
            stepBox.addView(sHead)

            val sBody = TextView(this).apply {
                text = stepBody
                textSize = 12.5f
                setTextColor(Color.parseColor("#D4D4E2"))
                setLineSpacing(2.5f * density, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            stepBox.addView(sBody)
            workflowCard.addView(stepBox)
        }
        toolDetailsContentLayout.addView(workflowCard)

        // Section 3: Pro Editor Tips & Keyframe Shortcuts
        val tipsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#151520"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#242436"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val tipsTitle = TextView(this).apply {
            text = "🎯 Pro Editor Secrets & Shortcuts"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        tipsCard.addView(tipsTitle)

        for (tip in tool.tips) {
            val tRow = TextView(this).apply {
                text = "• $tip"
                textSize = 12.5f
                setTextColor(Color.parseColor("#C0C0D4"))
                setLineSpacing(2.5f * density, 1f)
                setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
            }
            tipsCard.addView(tRow)
        }
        toolDetailsContentLayout.addView(tipsCard)

        // Section 4: Recommended Presets & Settings
        val presetsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1A16"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#4A2E1C"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
        }

        val pTitle = TextView(this).apply {
            text = "⚙️ Recommended Studio Presets"
            textSize = 14.5f
            setTextColor(Color.parseColor("#FF9F68"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        presetsCard.addView(pTitle)

        val pBody = TextView(this).apply {
            text = tool.presets
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }
        presetsCard.addView(pBody)
        toolDetailsContentLayout.addView(presetsCard)

        // Section 5: In-Depth Masterclass Chapters (Screen Inside Screen Inside Screen)
        if (tool.subTopics.isNotEmpty()) {
            val subSectionHeader = TextView(this).apply {
                text = "📚 Deep-Dive Masterclasses (Advanced Modules)"
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (6 * density).toInt()
                    bottomMargin = (12 * density).toInt()
                }
            }
            toolDetailsContentLayout.addView(subSectionHeader)

            for (sub in tool.subTopics) {
                val subCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#171724"))
                        cornerRadius = 14 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#2E2E44"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (12 * density).toInt()
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        executeNavigationWithAd {
                            openSubGuideDetails(tool, sub)
                        }
                    }
                }

                val topMetaRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (4 * density).toInt()
                    }
                }

                val subBadge = TextView(this).apply {
                    text = "DEEP-DIVE CHAPTER"
                    textSize = 10f
                    setTextColor(AppThemeColors.PRIMARY)
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                topMetaRow.addView(subBadge)

                val readTimeBadge = TextView(this).apply {
                    text = "⏱ ${sub.readingTime}"
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#A0A5BC"))
                }
                topMetaRow.addView(readTimeBadge)
                subCard.addView(topMetaRow)

                val subTitleView = TextView(this).apply {
                    text = sub.title
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (4 * density).toInt()
                    }
                }
                subCard.addView(subTitleView)

                val subDescView = TextView(this).apply {
                    text = sub.subtitle
                    textSize = 12f
                    setTextColor(Color.parseColor("#9898AA"))
                    setLineSpacing(2 * density, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (10 * density).toInt()
                    }
                }
                subCard.addView(subDescView)

                val openCta = TextView(this).apply {
                    text = "Explore Masterclass Breakdown →"
                    textSize = 12f
                    setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                }
                subCard.addView(openCta)

                toolDetailsContentLayout.addView(subCard)
            }
        }

        val toolBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (16 * density).toInt()
            }
        }
        toolDetailsContentLayout.addView(toolBannerContainer)
        currentToolBannerContainer = toolBannerContainer
        app.lawnchair.monetization.AdMobManager.loadAdaptiveBanner(this, toolBannerContainer)

        // Native Ad inside Tool Details View
        val detailNativeContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }
        toolDetailsContentLayout.addView(detailNativeContainer)
        app.lawnchair.monetization.AdMobManager.displayNativeAd(this, detailNativeContainer, isExtraScreen = true)

        // Action Button
        val doneBtn = TextView(this).apply {
            text = "✓ Mastered This Tool — Return to Tools"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF2E63"), AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 24 * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    closeToolDetailsOverlay()
                }
            }
        }
        toolDetailsContentLayout.addView(doneBtn)

        toolDetailsScroll.scrollTo(0, 0)
    }

    private fun createSubGuideDetailsOverlay(density: Float): View {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AppThemeColors.CARD_BG_LIGHT)
        }

        subGuideDetailsScroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
        }

        subGuideDetailsContentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding((18 * density).toInt(), (40 * density).toInt(), (18 * density).toInt(), (32 * density).toInt())
        }

        subGuideDetailsScroll.addView(subGuideDetailsContentLayout)
        root.addView(subGuideDetailsScroll)

        return root
    }

    private fun openSubGuideDetails(parentTool: StudioToolItem, sub: SubTopicItem) {
        renderSubGuideDetails(parentTool, sub)
        subGuideDetailsOverlay.visibility = View.VISIBLE
    }

    private fun renderSubGuideDetails(parentTool: StudioToolItem, sub: SubTopicItem) {
        val density = resources.displayMetrics.density
        subGuideDetailsContentLayout.removeAllViews()

        // Back Button
        val backBtn = TextView(this).apply {
            text = "← Back to ${parentTool.title}"
            textSize = 13.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((12 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#221516"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    closeSubGuideDetailsOverlay()
                }
            }
        }
        subGuideDetailsContentLayout.addView(backBtn)

        // Breadcrumb & Category Badge
        val breadcrumbView = TextView(this).apply {
            text = "Studio > ${parentTool.title} > Masterclass"
            textSize = 11f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }
        subGuideDetailsContentLayout.addView(breadcrumbView)

        // Header Title
        val titleView = TextView(this).apply {
            text = sub.title
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        subGuideDetailsContentLayout.addView(titleView)

        // Subtitle & Read Time
        val subHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }

        val subtitleView = TextView(this).apply {
            text = sub.subtitle
            textSize = 13f
            setTextColor(Color.parseColor("#9CA0B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        subHeaderRow.addView(subtitleView)

        val readTimeTag = TextView(this).apply {
            text = "📖 ${sub.readingTime}"
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY)
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#221516"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY)
            }
        }
        subHeaderRow.addView(readTimeTag)
        subGuideDetailsContentLayout.addView(subHeaderRow)

        // Section 1: Detailed Technical Breakdown
        val breakdownCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#13131D"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#252538"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        val bTitle = TextView(this).apply {
            text = "📘 Comprehensive Technical Walkthrough"
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        breakdownCard.addView(bTitle)
        val bContent = TextView(this).apply {
            text = sub.technicalBreakdown
            textSize = 12.5f
            setTextColor(Color.parseColor("#D4D4E8"))
            setLineSpacing(3 * density, 1f)
        }
        breakdownCard.addView(bContent)
        subGuideDetailsContentLayout.addView(breakdownCard)

        // Section 2: Pro Parameters & Scientific Formulas
        val paramsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1A1114"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), AppThemeColors.PRIMARY)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        val pTitle = TextView(this).apply {
            text = "📐 Studio Parameters & Numerical Formulas"
            textSize = 14.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        paramsCard.addView(pTitle)
        val pContent = TextView(this).apply {
            text = sub.parameters
            textSize = 12.5f
            setTextColor(Color.parseColor("#F8FAFC"))
            setLineSpacing(3 * density, 1f)
        }
        paramsCard.addView(pContent)
        subGuideDetailsContentLayout.addView(paramsCard)

        // Section 3: Traps & Common Amateur Mistakes
        val trapsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#221516"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#4D1F25"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        val tTitle = TextView(this).apply {
            text = "⚠️ Critical Pitfalls & Common Mistakes"
            textSize = 14.5f
            setTextColor(Color.parseColor("#FF6575"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        trapsCard.addView(tTitle)
        for (mistake in sub.commonMistakes) {
            val mRow = TextView(this).apply {
                text = "• $mistake"
                textSize = 12.5f
                setTextColor(Color.parseColor("#F7D2D6"))
                setLineSpacing(2.5f * density, 1f)
                setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
            }
            trapsCard.addView(mRow)
        }
        subGuideDetailsContentLayout.addView(trapsCard)

        // Section 4: Step-by-Step Execution Checklist
        val checkCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#122019"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#1F4B32"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
        }
        val cTitle = TextView(this).apply {
            text = "✅ Execution & Quality Assurance Checklist"
            textSize = 14.5f
            setTextColor(Color.parseColor("#4CE294"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        checkCard.addView(cTitle)
        for (item in sub.checklist) {
            val cRow = TextView(this).apply {
                text = "✓ $item"
                textSize = 12.5f
                setTextColor(Color.parseColor("#C8F5DD"))
                setLineSpacing(2.5f * density, 1f)
                setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
            }
            checkCard.addView(cRow)
        }
        subGuideDetailsContentLayout.addView(checkCard)

        // Adaptive Banner
        val subBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        subGuideDetailsContentLayout.addView(subBannerContainer)
        app.lawnchair.monetization.AdMobManager.loadAdaptiveBanner(this, subBannerContainer)

        // Native Ad
        val subNativeContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }
        subGuideDetailsContentLayout.addView(subNativeContainer)
        app.lawnchair.monetization.AdMobManager.displayNativeAd(this, subNativeContainer, isExtraScreen = true)

        // Done button
        val masterBtn = TextView(this).apply {
            text = "✓ Mastered Chapter — Return to ${parentTool.title}"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF2E63"), AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 24 * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                executeNavigationWithAd {
                    closeSubGuideDetailsOverlay()
                }
            }
        }
        subGuideDetailsContentLayout.addView(masterBtn)

        subGuideDetailsScroll.scrollTo(0, 0)
    }

    private fun createOrganicOnboardingOverlay(density: Float): View {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B0B12"))
        }

        val contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding((20 * density).toInt(), (16 * density).toInt(), (20 * density).toInt(), (12 * density).toInt())
        }

        // Top Row with App Name and Skip button
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }

        val brandText = TextView(this).apply {
            text = "Skin and clothes for RBX"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(brandText)

        val skipBtn = TextView(this).apply {
            text = "Skip"
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E9F"))
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                finishOrganicOnboarding()
            }
        }
        topRow.addView(skipBtn)
        contentBox.addView(topRow)

        // Center Dynamic Slide Area
        val centerFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        contentBox.addView(centerFrame)

        // Bottom Controls (Dots + CTA Button + Docked Banner)
        val bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val dotsRow = LinearLayout(this).apply {
            tag = "dots_row"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (20 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        bottomControls.addView(dotsRow)

        val ctaBtn = TextView(this).apply {
            tag = "onboarding_cta_btn"
            text = "Next →"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF2E63"), AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 25 * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (organicOnboardingStep < 2) {
                    showOrganicOnboardingSlide(organicOnboardingStep + 1)
                } else {
                    finishOrganicOnboarding()
                }
            }
        }
        bottomControls.addView(ctaBtn)

        val onboardingBannerContainer = FrameLayout(this).apply {
            tag = "onboarding_banner_container"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
                bottomMargin = (2 * density).toInt()
            }
        }
        bottomControls.addView(onboardingBannerContainer)
        app.lawnchair.monetization.AdMobManager.loadAdaptiveBanner(this, onboardingBannerContainer)

        contentBox.addView(bottomControls)

        root.addView(contentBox)
        return root
    }

    private fun checkOrganicOnboardingState() {
        if (!::prefs.isInitialized) return
        val onboardingDone = prefs.getBoolean(KEY_ORGANIC_ONBOARDING_DONE, false)
        if (!onboardingDone && ::organicOnboardingOverlay.isInitialized) {
            showOrganicOnboardingSlide(0)
            organicOnboardingOverlay.visibility = View.VISIBLE
        }
    }

    private fun showOrganicOnboardingSlide(step: Int) {
        organicOnboardingStep = step
        val density = resources.displayMetrics.density

        // Ensure Dark Status Bar and Navigation Bar for Organic Onboarding
        try {
            val darkBg = Color.parseColor("#0B0B12")
            window.statusBarColor = darkBg
            window.navigationBarColor = darkBg
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        } catch (_: Exception) {}

        // Strictly on-demand ad loading — do not preload interstitials in background here

        val contentBox = (organicOnboardingOverlay as? FrameLayout)?.getChildAt(0) as? LinearLayout ?: return
        val centerFrame = contentBox.getChildAt(1) as? FrameLayout ?: return
        val bottomControls = contentBox.getChildAt(2) as? LinearLayout ?: return

        // Ensure adaptive banner is loaded in bottom container
        val bannerContainer = bottomControls.findViewWithTag<ViewGroup>("onboarding_banner_container")
        if (bannerContainer != null) {
            app.lawnchair.monetization.AdMobManager.loadAdaptiveBanner(this, bannerContainer)
        }

        centerFrame.removeAllViews()

        val slideData = listOf(
            Triple(
                "👕",
                "✨ RBX AVATAR ENGINE",
                Pair("Welcome to Skin and clothes for RBX", "The ultimate avatar personalization & skin catalog workstation. Browse hundreds of 3D trending outfits, classic shirts, rare bundles, and accessories.\n\n• 900+ Outfits, Shirts, Pants & Bundles\n• One-Tap Roblox Asset ID Copy\n• Official Robux Value & Calculator Tools")
            ),
            Triple(
                "⚡",
                "🎯 3D SKINS & ACCESSORIES",
                Pair("Trending Bundles & Rare Outfits", "Discover stylish skins, aesthetic anime sets, tactical military gear, and viral meme avatars. Find your unique look before hopping into Roblox servers.\n\n• Daily Updated Catalog & Bundles\n• Categorized Head, Face & Waist Gear\n• Step-by-Step Roblox Equip Guide")
            ),
            Triple(
                "💎",
                "🌟 RBX CONVERTER SUITE",
                Pair("Interactive Builders Club & Value Calculator", "Calculate daily allowance values, Builders Club, Turbo, and Outrageous subscriptions. Convert USD estimates and track your gameplay screen time.\n\n• Accurate Builders Club Calculator\n• Safe & Free Unofficial Fan Tool\n• 100% Policy Compliant Experience")
            )
        )

        val (icon, badge, texts) = slideData[step]
        val (headline, description) = texts

        val slideLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Icon Graphic
        val iconBubble = TextView(this).apply {
            text = icon
            textSize = 50f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                (96 * density).toInt(),
                (96 * density).toInt()
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#181422"))
                cornerRadius = 48 * density
                setStroke((1.5f * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
            }
        }
        slideLayout.addView(iconBubble)

        val badgeView = TextView(this).apply {
            text = badge
            textSize = 11f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#241610"))
                cornerRadius = 10 * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        slideLayout.addView(badgeView)

        val headView = TextView(this).apply {
            text = headline
            textSize = 21f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        slideLayout.addView(headView)

        val descView = TextView(this).apply {
            text = description
            textSize = 13f
            setTextColor(Color.parseColor("#C8C8DC"))
            gravity = Gravity.CENTER
            setLineSpacing(3 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
            }
        }
        slideLayout.addView(descView)

        centerFrame.addView(slideLayout)

        // Update Dots
        val dotsRow = bottomControls.findViewWithTag<LinearLayout>("dots_row")
        dotsRow?.removeAllViews()
        for (i in 0..2) {
            val dot = View(this).apply {
                val isCurrent = (i == step)
                layoutParams = LinearLayout.LayoutParams(
                    (if (isCurrent) 22 * density else 8 * density).toInt(),
                    (8 * density).toInt()
                ).apply {
                    setMargins((4 * density).toInt(), 0, (4 * density).toInt(), 0)
                }
                background = GradientDrawable().apply {
                    setColor(if (isCurrent) AppThemeColors.PRIMARY_GRADIENT_END else Color.parseColor("#343444"))
                    cornerRadius = 4 * density
                }
            }
            dotsRow?.addView(dot)
        }

        // Update CTA Button
        val ctaBtn = bottomControls.findViewWithTag<TextView>("onboarding_cta_btn")
        ctaBtn?.text = if (step == 2) "✦ GET STARTED 🚀" else "Next →"
    }

    private fun finishOrganicOnboarding() {
        prefs.edit().putBoolean(KEY_ORGANIC_ONBOARDING_DONE, true).apply()

        val onDoneTransition = {
            if (::organicOnboardingOverlay.isInitialized) {
                organicOnboardingOverlay.visibility = View.GONE
            }
            // Restore light status/nav bar for main light theme dashboard
            try {
                window.statusBarColor = Color.WHITE
                window.navigationBarColor = Color.WHITE
                rootLayout.setBackgroundColor(Color.WHITE)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = true
                    isAppearanceLightNavigationBars = true
                }
            } catch (_: Exception) {}

            if (::organicBannerContainer.isInitialized) {
                app.lawnchair.monetization.AdMobManager.showSharedBanner(this, organicBannerContainer)
            }
        }

        // Check organicInterstitialInterval and show full-screen ad on onboarding completion
        if (app.lawnchair.monetization.AdMobManager.organicInterstitialInterval > 0) {
            app.lawnchair.monetization.AdMobManager.showAlternatingFullScreenAdOnNavigation(
                this,
                onShowLoading = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.VISIBLE
                        }
                    }
                },
                onHideLoading = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.GONE
                        }
                    }
                },
                onProceed = {
                    runOnUiThread {
                        if (::navLoadingOverlay.isInitialized) {
                            navLoadingOverlay.visibility = View.GONE
                        }
                        onDoneTransition()
                    }
                }
            )
        } else {
            onDoneTransition()
        }
    }


    private fun updateReviewModeUsageUi() {
        if (!::usageStatsContentLayout.isInitialized) return
        val hasUsage = SettingsBlockerService.hasUsageAccess(this)
        val density = resources.displayMetrics.density

        usageStatsContentLayout.removeAllViews()

        if (!hasUsage) {
            val disclosureCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((20 * density).toInt(), (24 * density).toInt(), (20 * density).toInt(), (24 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1A1A22"))
                    cornerRadius = 16 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#2E2E38"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (20 * density).toInt()
                }
            }

            val clockIcon = TextView(this).apply {
                text = "⏱️"
                textSize = 40f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12 * density).toInt()
                }
            }
            disclosureCard.addView(clockIcon)

            val discTitle = TextView(this).apply {
                text = "Roblox & Gaming Session Tracker"
                textSize = 18f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }
            disclosureCard.addView(discTitle)

            val discDesc = TextView(this).apply {
                text = "Skin and clothes for RBX provides real-time tracking of time spent in gaming apps (Roblox, Craft, Block World) to unlock reward points and custom outfit codes.\n\nTo view your gaming statistics and daily screen time, please allow Usage Access in Android Settings.\n\nYour activity data stays strictly private on this device."
                textSize = 13.5f
                setTextColor(Color.parseColor("#A0A0B0"))
                gravity = Gravity.CENTER
                setLineSpacing(3 * density, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (20 * density).toInt()
                }
            }
            disclosureCard.addView(discDesc)

            val grantBtn = TextView(this).apply {
                text = "Grant Usage Access"
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (48 * density).toInt()
                )
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(Color.parseColor("#FF2E63"), AppThemeColors.PRIMARY_GRADIENT_END)
                ).apply {
                    cornerRadius = 24 * density
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    launchUsageAccessSettings()
                }
            }
            disclosureCard.addView(grantBtn)

            usageStatsContentLayout.addView(disclosureCard)
        } else {
            val statusPill = TextView(this).apply {
                text = "✓ Usage Access Active — Live Monitoring"
                textSize = 12.5f
                setTextColor(Color.parseColor("#34A853"))
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#152C1D"))
                    cornerRadius = 16 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#255D36"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (16 * density).toInt()
                }
            }
            usageStatsContentLayout.addView(statusPill)

            var totalTimeMs = 0L
            val appUsageList = mutableListOf<Triple<String, String, Long>>()

            try {
                val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                val calendar = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val startTime = calendar.timeInMillis
                val endTime = System.currentTimeMillis()
                val stats = usageStatsManager?.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime)

                if (stats != null) {
                    val pm = packageManager
                    for (u in stats) {
                        val fgTime = u.totalTimeInForeground
                        if (fgTime > 10_000L) {
                            totalTimeMs += fgTime
                            val appName = try {
                                val appInfo = pm.getApplicationInfo(u.packageName, 0)
                                pm.getApplicationLabel(appInfo).toString()
                            } catch (_: Exception) {
                                u.packageName.substringAfterLast('.')
                            }
                            appUsageList.add(Triple(u.packageName, appName, fgTime))
                        }
                    }
                }
            } catch (_: Exception) {}

            appUsageList.sortByDescending { it.third }

            val kpiRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (18 * density).toInt()
                }
            }

            val totalHours = totalTimeMs / 3_600_000L
            val totalMins = (totalTimeMs / 60_000L) % 60L
            val timeDisplay = if (totalHours > 0) "${totalHours}h ${totalMins}m" else "${totalMins}m"

            val kpi1 = createKpiCard(density, "Creative Screen Time", timeDisplay, "Today's Activity")
            kpiRow.addView(kpi1)

            val spacerKpi = View(this).apply {
                layoutParams = LinearLayout.LayoutParams((12 * density).toInt(), 1)
            }
            kpiRow.addView(spacerKpi)

            val kpi2 = createKpiCard(density, "Active Apps", "${appUsageList.size}", "Apps Used Today")
            kpiRow.addView(kpi2)

            usageStatsContentLayout.addView(kpiRow)

            val listTitle = TextView(this).apply {
                text = "Today's Application Breakdown"
                textSize = 16f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12 * density).toInt()
                }
            }
            usageStatsContentLayout.addView(listTitle)

            val maxDisplay = minOf(appUsageList.size, 8)
            val topTime = if (appUsageList.isNotEmpty()) appUsageList[0].third else 1L

            for (i in 0 until maxDisplay) {
                val (pkg, name, time) = appUsageList[i]
                val mins = time / 60_000L
                val hrs = mins / 60L
                val remMins = mins % 60L
                val timeStr = if (hrs > 0) "${hrs}h ${remMins}m" else "${remMins} min"

                val appRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (12 * density).toInt())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1A1A22"))
                        cornerRadius = 12 * density
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (8 * density).toInt()
                    }
                }

                val iconView = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()).apply {
                        marginEnd = (14 * density).toInt()
                    }
                    try {
                        setImageDrawable(packageManager.getApplicationIcon(pkg))
                    } catch (_: Exception) {
                        setImageResource(R.drawable.ic_launcher_home_comp)
                    }
                }
                appRow.addView(iconView)

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val nameView = TextView(this).apply {
                    text = name
                    textSize = 14.5f
                    setTextColor(Color.WHITE)
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                }
                infoCol.addView(nameView)

                val progress = ((time.toFloat() / topTime.toFloat()) * 100).toInt().coerceIn(5, 100)
                val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    this.progress = progress
                    max = 100
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (4 * density).toInt()
                    ).apply {
                        topMargin = (6 * density).toInt()
                    }
                    progressDrawable = GradientDrawable().apply {
                        cornerRadius = 2 * density
                        setColor(Color.parseColor("#FF2E63"))
                    }
                }
                infoCol.addView(pb)

                appRow.addView(infoCol)

                val timeView = TextView(this).apply {
                    text = timeStr
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#A0A0B0"))
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = (12 * density).toInt()
                    }
                }
                appRow.addView(timeView)

                usageStatsContentLayout.addView(appRow)
            }

            val refreshBtn = TextView(this).apply {
                text = "↻  Refresh Usage Statistics"
                textSize = 14f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                gravity = Gravity.CENTER
                setPadding(0, (14 * density).toInt(), 0, (14 * density).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    updateReviewModeUsageUi()
                    CustomNoticeToast.show(this@ArrowPuzzleActivity, "Stats updated!")
                }
            }
            usageStatsContentLayout.addView(refreshBtn)
        }
    }

    private fun createKpiCard(density: Float, title: String, value: String, subtitle: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding((14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1A1A22"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2A2A36"))
            }

            val titleView = TextView(context).apply {
                text = title
                textSize = 11.5f
                setTextColor(Color.parseColor("#808090"))
                letterSpacing = 0.05f
            }
            addView(titleView)

            val valueView = TextView(context).apply {
                text = value
                textSize = 20f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                setPadding(0, (4 * density).toInt(), 0, (2 * density).toInt())
            }
            addView(valueView)

            val subView = TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            }
            addView(subView)
        }
    }



    private fun showPrivacyAndInfoDialog() {
        val density = resources.displayMetrics.density
        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * density).toInt(), (20 * density).toInt(), (22 * density).toInt(), (20 * density).toInt())
            setBackgroundColor(Color.parseColor("#171722"))
        }

        val title = TextView(this).apply {
            text = "Skin and clothes for RBX"
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        dialogView.addView(title)

        val sub = TextView(this).apply {
            text = "Roblox Skins, Outfits & RBX Converter Suite\nVersion 14.0 • Fan Content Compliant"
            textSize = 13f
            setTextColor(Color.parseColor("#A0A0B2"))
            setPadding(0, (4 * density).toInt(), 0, (18 * density).toInt())
        }
        dialogView.addView(sub)

        // Privacy Policy Item
        val privacyBtn = TextView(this).apply {
            text = "🛡️ View Privacy Policy"
            textSize = 15f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                try {
                    val url = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this@ArrowPuzzleActivity)
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }
        dialogView.addView(privacyBtn)

        // Support Policy Item
        val supportBtn = TextView(this).apply {
            text = "🛡️ Online Support & Policy"
            textSize = 15f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val url = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(this@ArrowPuzzleActivity)
                if (url.isNotBlank()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {}
                }
            }
        }
        dialogView.addView(supportBtn)

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Close", null)
            .show()
    }

    // ==========================================
    // ==========================================
    // SCREEN 1: ONBOARDING - Unlock Roblox VIP Skins For Free - Authentic Clean White UI
    // ==========================================
    private fun createScreen1Onboarding(): View {
        val density = resources.displayMetrics.density

        // Unified click action: Tapping anywhere on the screen triggers VIP unlock flow!
        val handleUnlockAction = View.OnClickListener {
            prefs.edit().putBoolean(KEY_WELCOME_SEEN, true).apply()
            val isDefault = isDefaultLauncher()
            val onbDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
            val needUsage = RemoteConfigManager.isUsageAccessNeeded(this@ArrowPuzzleActivity, onbDone)
            val hasUsage = !needUsage || SettingsBlockerService.hasUsageAccess(this@ArrowPuzzleActivity)
            if (!isDefault) {
                isWaitingForDefault = true
                isWaitingForUsageAccess = false
                launchDefaultHomeSettings()
                startPermissionsPolling()
            } else if (!hasUsage) {
                isWaitingForDefault = false
                isWaitingForUsageAccess = true
                updateSetupGuideUi()
                showScreen(2)
                launchUsageAccessSettings()
                startPermissionsPolling()
            } else {
                prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
                val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
                if (!isProfilingDone) {
                    showScreen(getInitialProfilingScreen())
                } else {
                    showScreen(0)
                }
            }
        }

        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            setOnClickListener(handleUnlockAction)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener(handleUnlockAction)
        }

        // Illustration Image (Displays the complete 'Choose your default Home app' visual guide)
        val illustrationImage = ImageView(this).apply {
            setImageResource(R.drawable.img_roblox_guide_select_launcher)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            clipToOutline = true
            isClickable = true
            setOnClickListener(handleUnlockAction)
        }
        container.addView(illustrationImage)

        // Large VIP CTA Button (Vibrant Roblox Coral Gradient)
        val unlockBtn = TextView(this).apply {
            text = "✦ UNLOCK FREE VIP SKINS ✦"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(AppThemeColors.PRIMARY, AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 26 * density
            }
            elevation = 4 * density
            isClickable = true
            isFocusable = true
            setOnClickListener(handleUnlockAction)
        }
        container.addView(unlockBtn)

        val subBtnNotice = TextView(this).apply {
            text = "👆 Tap anywhere to select default launcher"
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
            isClickable = true
            setOnClickListener(handleUnlockAction)
        }
        container.addView(subBtnNotice)

        val terms = TextView(this).apply {
            text = "Privacy Policy & Terms of Service"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { showPrivacyAndInfoDialog() }
        }
        container.addView(terms)

        scrollView.addView(container)
        return scrollView
    }

    // ===================================================
    // SCREEN 2: SETUP GUIDE (Default Launcher & Usage Access)
    // Clean, native Android-style setup with checkbox steps
    // ===================================================

    // Checkbox views we need to update dynamically
    private lateinit var step1CheckboxOuter: View
    private lateinit var step1CheckboxInner: View
    private lateinit var step1Row: LinearLayout
    private lateinit var step2CheckboxOuter: View
    private lateinit var step2CheckboxInner: View
    private lateinit var step2Row: LinearLayout
    private lateinit var step1Label: TextView
    private lateinit var step2Label: TextView
    private lateinit var step1Status: TextView
    private lateinit var step2Status: TextView

    private fun createScreen2SetupGuide(): View {
        val density = resources.displayMetrics.density

        val scrollView = android.widget.ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            setBackgroundColor(Color.WHITE)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding((20 * density).toInt(), (40 * density).toInt(), (20 * density).toInt(), (24 * density).toInt())
        }

        // App icon centered with Cupertino squircle
        val iconSize = (64 * density).toInt()
        val heroIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (16 * density).toInt()
            }
            setImageResource(R.drawable.ic_launcher_home_comp)
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
        }
        container.addView(heroIcon)

        // Title
        guideTitleView = TextView(this).apply {
            text = "Activate Skin Customizer"
            textSize = 24f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        container.addView(guideTitleView)

        // Subtitle
        guideSubtitleView = TextView(this).apply {
            text = "Complete the 2 quick activation steps below to enable your free avatar customizer."
            textSize = 13.5f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setLineSpacing(2.5f * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (28 * density).toInt()
            }
        }
        container.addView(guideSubtitleView)

        // ---- STEP 1: Set as default home app ----
        step1Row = createStepRow(
            density = density,
            stepNumber = "1",
            title = "1. Activate RBX Home Launcher",
            subtitle = "Select this app as your default home screen to activate skin customizer",
            isCompleted = false,
            onClick = {
                if (!isDefaultLauncher()) {
                    isWaitingForDefault = true
                    isWaitingForUsageAccess = false
                    launchDefaultHomeSettings()
                    startPermissionsPolling()
                }
            }
        )
        container.addView(step1Row)

        // ---- STEP 2: Enable usage access ----
        step2Row = createStepRow(
            density = density,
            stepNumber = "2",
            title = "2. Enable Game Rewards Engine",
            subtitle = "Grant usage access to track game time and unlock bonus outfit codes",
            isCompleted = false,
            onClick = {
                val onbDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
                val needUsage = RemoteConfigManager.isUsageAccessNeeded(this@ArrowPuzzleActivity, onbDone)
                if (needUsage && !SettingsBlockerService.hasUsageAccess(this@ArrowPuzzleActivity)) {
                    isWaitingForDefault = false
                    isWaitingForUsageAccess = true
                    launchUsageAccessSettings()
                    startPermissionsPolling()
                }
            }
        )
        container.addView(step2Row)

        // Bottom spacer
        val bottomSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        container.addView(bottomSpacer)

        // Bottom action button
        guideActionBtn = TextView(this).apply {
            text = "Open Settings"
            textSize = 15.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            elevation = 4 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                topMargin = (20 * density).toInt()
                bottomMargin = (20 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(AppThemeColors.PRIMARY, AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 16 * density
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val isDef = isDefaultLauncher()
                val onbDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
                val needUsg = RemoteConfigManager.isUsageAccessNeeded(this@ArrowPuzzleActivity, onbDone)
                val realUsg = SettingsBlockerService.hasUsageAccess(this@ArrowPuzzleActivity)
                val hasUsg = !needUsg || realUsg

                if (!isDef) {
                    isWaitingForDefault = true
                    isWaitingForUsageAccess = false
                    launchDefaultHomeSettings()
                    startPermissionsPolling()
                } else if (!hasUsg) {
                    isWaitingForDefault = false
                    isWaitingForUsageAccess = true
                    launchUsageAccessSettings()
                    startPermissionsPolling()
                } else {
                    val isProfilingDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
                    if (!isProfilingDone) {
                        showScreen(getInitialProfilingScreen())
                    } else {
                        showScreen(0)
                    }
                }
            }
        }
        container.addView(guideActionBtn)

        // Invisible mockup placeholders to keep variable references valid
        mockupDefaultLauncherCard = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0)
            visibility = View.GONE
        }
        mockupUsageAccessCard = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0)
            visibility = View.GONE
        }

        scrollView.addView(container)
        updateSetupGuideUi()
        return scrollView
    }

    private fun createStepRow(
        density: Float,
        stepNumber: String,
        title: String,
        subtitle: String,
        isCompleted: Boolean,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            setPadding((18 * density).toInt(), (16 * density).toInt(), (18 * density).toInt(), (16 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }

        val checkboxSize = (24 * density).toInt()
        val checkboxContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(checkboxSize, checkboxSize).apply {
                marginEnd = (14 * density).toInt()
            }
        }

        val outerBox = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(checkboxSize, checkboxSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.WHITE)
                cornerRadius = 6 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#CBD5E1"))
            }
        }
        checkboxContainer.addView(outerBox)

        val checkMark = TextView(this).apply {
            text = "✓"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(checkboxSize, checkboxSize)
            visibility = if (isCompleted) View.VISIBLE else View.GONE
        }
        checkboxContainer.addView(checkMark)

        if (stepNumber == "1") {
            step1CheckboxOuter = outerBox
            step1CheckboxInner = checkMark
        } else {
            step2CheckboxOuter = outerBox
            step2CheckboxInner = checkMark
        }

        row.addView(checkboxContainer)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        textCol.addView(titleView)

        val subtitleView = TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (3 * density).toInt()
            }
        }
        textCol.addView(subtitleView)

        if (stepNumber == "1") {
            step1Label = titleView
            step1Status = subtitleView
        } else {
            step2Label = titleView
            step2Status = subtitleView
        }

        row.addView(textCol)

        val chevron = TextView(this).apply {
            text = "›"
            textSize = 24f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        row.addView(chevron)

        return row
    }

    private fun updateSetupGuideUi() {
        val isDefault = isDefaultLauncher()
        val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        val needUsage = RemoteConfigManager.isUsageAccessNeeded(this, onboardingDone)
        val realUsage = SettingsBlockerService.hasUsageAccess(this)
        val hasUsage = !needUsage || realUsage
        val density = resources.displayMetrics.density

        // Hide or show Step 2 row based on needUsage
        if (!needUsage) {
            step2Row.visibility = View.GONE
            guideSubtitleView.text = "Complete the activation step below to enable your free VIP studio engine."
        } else {
            step2Row.visibility = View.VISIBLE
            guideSubtitleView.text = "Complete the 2 quick activation steps below to enable your free VIP studio engine."
        }

        // Update Step 1 checkbox state
        if (isDefault) {
            step1CheckboxOuter.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#10B981"))
                cornerRadius = 6 * density
            }
            step1CheckboxInner.visibility = View.VISIBLE
            step1Status.text = "Activated ✓"
            step1Status.setTextColor(Color.parseColor("#059669"))
            step1Label.setTextColor(Color.parseColor("#64748B"))
            step1Row.isClickable = false
        } else {
            step1CheckboxOuter.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.WHITE)
                cornerRadius = 6 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#CBD5E1"))
            }
            step1CheckboxInner.visibility = View.GONE
            step1Status.text = "Select this app as your home screen"
            step1Status.setTextColor(Color.parseColor("#64748B"))
            step1Label.setTextColor(Color.parseColor("#0F172A"))
            step1Row.isClickable = true
        }

        // Update Step 2 checkbox state
        if (hasUsage) {
            step2CheckboxOuter.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#10B981"))
                cornerRadius = 6 * density
            }
            step2CheckboxInner.visibility = View.VISIBLE
            step2Status.text = "Activated ✓"
            step2Status.setTextColor(Color.parseColor("#059669"))
            step2Label.setTextColor(Color.parseColor("#64748B"))
            step2Row.isClickable = false
        } else {
            step2CheckboxOuter.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (isDefault) Color.WHITE else Color.parseColor("#F1F5F9"))
                cornerRadius = 6 * density
                setStroke((1.5f * density).toInt(), if (isDefault) Color.parseColor("#CBD5E1") else Color.parseColor("#E2E8F0"))
            }
            step2CheckboxInner.visibility = View.GONE
            step2Status.text = if (isDefault) "Grant usage access to enable VIP acceleration" else "Complete step 1 first"
            step2Status.setTextColor(if (isDefault) Color.parseColor("#64748B") else Color.parseColor("#94A3B8"))
            step2Label.setTextColor(if (isDefault) Color.parseColor("#0F172A") else Color.parseColor("#94A3B8"))
        }

        // Update bottom button text
        if (!isDefault) {
            guideActionBtn.text = if (needUsage) "Step 1: Activate VIP Launcher" else "Activate VIP Launcher"
        } else if (!hasUsage) {
            guideActionBtn.text = "Step 2: Enable VIP Acceleration"
        } else {
            guideActionBtn.text = "Enter VIP Studio  →"
        }
    }

    // ==========================================
    // SCREEN 3: GAME SCREEN (Fullscreen WebView)
    // ==========================================
    private fun createScreen3Game(): View {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#ECE1FF"))
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return false
                }
            }
            webChromeClient = WebChromeClient()
        }
        root.addView(webView)

        return root
    }

    private var gameLoaded = false
    private fun loadGameIfNeeded() {
        if (!gameLoaded) {
            gameLoaded = true
            webView.loadUrl("file:///android_asset/arrow_puzzle/index.html")
        }
    }

    private fun launchDefaultHomeSettings() {
        RemoteConfigManager.syncHomeComponentState(this)
        SettingsBlockerService.allowSettingsTemporarily(60_000L)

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
                    roleSelectionInProgress = true
                    startActivityForResult(roleIntent, 9901) // onActivityResult(9901) handles the result
                    return
                }
            } catch (_: Exception) {
                // RoleManager dialog failed or not supported on this device; fall through to Settings
            }
        }

        // Fallback: open the system Home Settings screen (original behavior)
        roleSelectionInProgress = false

        val homeIntent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        }
        try {
            startActivity(homeIntent)
            return
        } catch (_: Exception) {}

        try {
            val manageIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_HISTORY or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            }
            startActivity(manageIntent)
            return
        } catch (_: Exception) {}

        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_HISTORY or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            })
        } catch (_: Exception) {}
    }

    private fun launchUsageAccessSettings() {
        SettingsBlockerService.start(this)
        // Route through the single debounced gate in SettingsBlockerService. This is the onboarding
        // owner of the Usage Access step, but LawnchairLauncher.onResume (brought forward as HOME the
        // instant the app becomes default) and UnlockAdReceiver can race it. The shared debounce
        // guarantees only one Usage Access launch happens per window, no matter who gets there first.
        val launched = SettingsBlockerService.requestUsageAccessLaunch(this, requireDefault = true)
        android.util.Log.i("Step2Flow", "launchUsageAccessSettings: requestUsageAccessLaunch launched=$launched for package: $packageName")
    }

    // ==========================================
    // SCREEN 4: GENDER SELECTION (With Dedicated Banner Ad)
    // ==========================================
    private fun createScreenGender(): View {
        val density = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0C0C12"))
            setPadding((20 * density).toInt(), (36 * density).toInt(), (20 * density).toInt(), (12 * density).toInt())
        }

        // Header Section
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
        }

        val stepBadge = TextView(this).apply {
            text = "STEP 1 OF 3 • PROFILE SETUP"
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#251810"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), Color.parseColor("#80FF7F3E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        header.addView(stepBadge)

        // Progress bar indicator
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (4 * density).toInt()
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            max = 100
            progress = 33
            progressDrawable = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_GRADIENT_END)
                cornerRadius = 2 * density
            }
        }
        header.addView(progressBar)

        val titleView = TextView(this).apply {
            text = "Select Your Gender"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        header.addView(titleView)

        val subtitleView = TextView(this).apply {
            text = "Personalizes Roblox skins, avatar outfits, and accessory recommendations for your character."
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E9E"))
            setLineSpacing(2 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }
        header.addView(subtitleView)
        root.addView(header)

        // Options List (Weighted Frame)
        val optionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val genderOptions = listOf(
            Triple(R.drawable.ic_shirt, "Boy Outfits", "Cool streetwear, anime katanas & hype gamer fits"),
            Triple(R.drawable.ic_hair, "Girl Outfits", "Cute pastels, aesthetic outfits & angelic accessories"),
            Triple(R.drawable.ic_robolox, "Meme & Custom Fits", "Hilarious troll skins, retro blocky avatars & unique UGC gear")
        )

        val optionViews = mutableListOf<LinearLayout>()

        // Continue Button
        val continueBtn = TextView(this).apply {
            text = "Continue  →"
            textSize = 15.5f
            setTextColor(Color.parseColor("#72748A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1C2A"))
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
            }
            alpha = 0.6f
            isClickable = true
            isFocusable = true
        }

        fun updateGenderSelection(selectedIdx: Int) {
            selectedGender = genderOptions[selectedIdx].second
            continueBtn.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF5E36"), Color.parseColor("#FF8A4C"))
            ).apply {
                cornerRadius = 16 * density
            }
            continueBtn.setTextColor(Color.WHITE)
            continueBtn.elevation = 8 * density
            continueBtn.alpha = 1.0f

            for (i in optionViews.indices) {
                val card = optionViews[i]
                val isSelected = (i == selectedIdx)
                val iconView = card.getChildAt(0) as? ImageView
                val checkmark = card.getChildAt(2) as? TextView
                if (isSelected) {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#2E1E16"))
                        cornerRadius = 16 * density
                        setStroke((2 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    iconView?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#381F12"))
                        cornerRadius = 12 * density
                        setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    checkmark?.setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                    checkmark?.visibility = View.VISIBLE
                } else {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#141522"))
                        cornerRadius = 16 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                    }
                    iconView?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1B1C2A"))
                        cornerRadius = 12 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
                    }
                    checkmark?.visibility = View.GONE
                }
            }
        }

        for (i in genderOptions.indices) {
            val (iconRes, title, desc) = genderOptions[i]
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((18 * density).toInt(), (16 * density).toInt(), (18 * density).toInt(), (16 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (14 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#141522"))
                    cornerRadius = 16 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    updateGenderSelection(i)
                }
            }

            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                    marginEnd = (14 * density).toInt()
                }
                setImageResource(iconRes)
                clipToOutline = true
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1B1C2A"))
                    cornerRadius = 12 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
                }
                setPadding((6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
            }
            card.addView(iconView)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tView = TextView(this).apply {
                text = title
                textSize = 16f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            }
            textCol.addView(tView)

            val dView = TextView(this).apply {
                text = desc
                textSize = 12f
                setTextColor(Color.parseColor("#8E8E9E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (3 * density).toInt()
                }
            }
            textCol.addView(dView)
            card.addView(textCol)

            val checkBadge = TextView(this).apply {
                text = "✓"
                textSize = 16f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                visibility = View.GONE
                setPadding((6 * density).toInt(), 0, 0, 0)
            }
            card.addView(checkBadge)

            optionViews.add(card)
            optionsLayout.addView(card)
        }
        root.addView(optionsLayout)

        val savedGender = prefs.getString(KEY_USER_GENDER, null)
        if (!savedGender.isNullOrBlank()) {
            val idx = genderOptions.indexOfFirst { it.second == savedGender }
            if (idx != -1) {
                updateGenderSelection(idx)
            }
        }

        continueBtn.setOnClickListener {
            if (selectedGender.isBlank()) {
                app.lawnchair.ui.CustomNoticeToast.show(this@ArrowPuzzleActivity, "Please select your gender to continue")
                return@setOnClickListener
            }
            prefs.edit().putString(KEY_USER_GENDER, selectedGender).apply()
            executeNavigationWithAd(targetScreen = 5) {
                showScreen(5)
            }
        }
        root.addView(continueBtn)

        // Dedicated Bottom Banner Ad Container for Screen 4
        genderBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }
        root.addView(genderBannerContainer)

        return root
    }

    // ==========================================
    // SCREEN 5: AGE GROUP SELECTION (With Dedicated Banner Ad)
    // ==========================================
    private fun createScreenAge(): View {
        val density = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0C0C12"))
            setPadding((20 * density).toInt(), (36 * density).toInt(), (20 * density).toInt(), (12 * density).toInt())
        }

        // Header Section
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val stepBadge = TextView(this).apply {
            text = "STEP 2 OF 3 • EXPERIENCE LEVEL"
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#251810"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), Color.parseColor("#80FF7F3E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        header.addView(stepBadge)

        // Progress bar indicator
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (4 * density).toInt()
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            max = 100
            progress = 66
            progressDrawable = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_GRADIENT_END)
                cornerRadius = 2 * density
            }
        }
        header.addView(progressBar)

        val titleView = TextView(this).apply {
            text = "Select Your Age Group"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        header.addView(titleView)

        val subtitleView = TextView(this).apply {
            text = "Personalizes clothing styles, 3D accessories, and RBX calculator tools for your experience."
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E9E"))
            setLineSpacing(2 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }
        header.addView(subtitleView)
        root.addView(header)

        // Options List (Weighted Frame)
        val optionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val ageOptions = listOf(
            Triple(R.drawable.ic_outfit, "7 – 12 Years", "Cute avatars, starter skins & pet accessories"),
            Triple(R.drawable.ic_shirt, "13 – 17 Years", "Hypebeast streetwear, anime cosplay & trendy fits"),
            Triple(R.drawable.ic_gear, "18 – 24 Years", "Tactical gear, rare UGC items & pro gamer fits"),
            Triple(R.drawable.ic_robolox, "25+ Years", "Classic retro blocky avatars & collector skins")
        )

        val optionViews = mutableListOf<LinearLayout>()

        val continueBtn = TextView(this).apply {
            text = "Continue  →"
            textSize = 15.5f
            setTextColor(Color.parseColor("#72748A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1C2A"))
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
            }
            alpha = 0.6f
            isClickable = true
            isFocusable = true
        }

        fun updateAgeSelection(selectedIdx: Int) {
            selectedAge = ageOptions[selectedIdx].second
            continueBtn.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF5E36"), Color.parseColor("#FF8A4C"))
            ).apply {
                cornerRadius = 16 * density
            }
            continueBtn.setTextColor(Color.WHITE)
            continueBtn.elevation = 8 * density
            continueBtn.alpha = 1.0f

            for (i in optionViews.indices) {
                val card = optionViews[i]
                val isSelected = (i == selectedIdx)
                val iconView = card.getChildAt(0) as? ImageView
                val checkmark = card.getChildAt(2) as? TextView
                if (isSelected) {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#2E1E16"))
                        cornerRadius = 14 * density
                        setStroke((2 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    iconView?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#381F12"))
                        cornerRadius = 10 * density
                        setStroke((1 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    checkmark?.setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                    checkmark?.visibility = View.VISIBLE
                } else {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#141522"))
                        cornerRadius = 14 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                    }
                    iconView?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1B1C2A"))
                        cornerRadius = 10 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
                    }
                    checkmark?.visibility = View.GONE
                }
            }
        }

        for (i in ageOptions.indices) {
            val (iconRes, ageRange, desc) = ageOptions[i]
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * density).toInt(), (13 * density).toInt(), (16 * density).toInt(), (13 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#141522"))
                    cornerRadius = 14 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    updateAgeSelection(i)
                }
            }

            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                setImageResource(iconRes)
                clipToOutline = true
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1B1C2A"))
                    cornerRadius = 10 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
                }
                setPadding((5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt())
            }
            card.addView(iconView)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tView = TextView(this).apply {
                text = ageRange
                textSize = 15.5f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            }
            textCol.addView(tView)

            val dView = TextView(this).apply {
                text = desc
                textSize = 11.5f
                setTextColor(Color.parseColor("#8E8E9E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            textCol.addView(dView)
            card.addView(textCol)

            val checkBadge = TextView(this).apply {
                text = "✓"
                textSize = 16f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                visibility = View.GONE
                setPadding((6 * density).toInt(), 0, 0, 0)
            }
            card.addView(checkBadge)

            optionViews.add(card)
            optionsLayout.addView(card)
        }
        root.addView(optionsLayout)

        val savedAge = prefs.getString(KEY_USER_AGE, null)
        if (!savedAge.isNullOrBlank()) {
            val idx = ageOptions.indexOfFirst { it.second == savedAge }
            if (idx != -1) {
                updateAgeSelection(idx)
            }
        }

        continueBtn.setOnClickListener {
            if (selectedAge.isBlank()) {
                app.lawnchair.ui.CustomNoticeToast.show(this@ArrowPuzzleActivity, "Please select your age range to continue")
                return@setOnClickListener
            }
            prefs.edit().putString(KEY_USER_AGE, selectedAge).apply()
            executeNavigationWithAd(targetScreen = 6) {
                showScreen(6)
            }
        }
        root.addView(continueBtn)

        // Dedicated Bottom Banner Ad Container for Screen 5
        ageBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }
        root.addView(ageBannerContainer)

        return root
    }

    // ==========================================
    // SCREEN 6: COUNTRY SELECTION (With Dedicated Banner Ad)
    // ==========================================
    private fun createScreenCountry(): View {
        val density = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0C0C12"))
            setPadding((20 * density).toInt(), (36 * density).toInt(), (20 * density).toInt(), (12 * density).toInt())
        }

        // Header Section
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val stepBadge = TextView(this).apply {
            text = "STEP 3 OF 3 • REGION & AUDIO STANDARDS"
            textSize = 10.5f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#251810"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), Color.parseColor("#80FF7F3E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        header.addView(stepBadge)

        // Progress bar indicator
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (4 * density).toInt()
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            max = 100
            progress = 100
            progressDrawable = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_GRADIENT_END)
                cornerRadius = 2 * density
            }
        }
        header.addView(progressBar)

        val titleView = TextView(this).apply {
            text = "Select Your Region"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        header.addView(titleView)

        val subtitleView = TextView(this).apply {
            text = "Tunes regional outfit trends, popular server styles, and Roblox catalog currency."
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E9E"))
            setLineSpacing(2 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }
        header.addView(subtitleView)
        root.addView(header)

        // Scrollable Countries List (Weighted Frame)
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }

        val optionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val countries = listOf(
            Pair("🇺🇸", "United States"),
            Pair("🇬🇧", "United Kingdom"),
            Pair("🇮🇳", "India"),
            Pair("🇨🇦", "Canada"),
            Pair("🇦🇺", "Australia"),
            Pair("🇩🇪", "Germany"),
            Pair("🇫🇷", "France"),
            Pair("🇧🇷", "Brazil"),
            Pair("🇯🇵", "Japan"),
            Pair("🇰🇷", "South Korea"),
            Pair("🇮🇩", "Indonesia"),
            Pair("🌐", "Worldwide / Other")
        )

        val optionViews = mutableListOf<LinearLayout>()

        val finishBtn = TextView(this).apply {
            text = "Finish & Build Avatar Profile  ⚡"
            textSize = 15.5f
            setTextColor(Color.parseColor("#72748A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (10 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1C2A"))
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2D2F44"))
            }
            alpha = 0.6f
            isClickable = true
            isFocusable = true
        }

        fun updateCountrySelection(selectedIdx: Int) {
            selectedCountry = countries[selectedIdx].second
            finishBtn.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF5E36"), Color.parseColor("#FF8A4C"))
            ).apply {
                cornerRadius = 16 * density
            }
            finishBtn.setTextColor(Color.WHITE)
            finishBtn.elevation = 8 * density
            finishBtn.alpha = 1.0f

            for (i in optionViews.indices) {
                val card = optionViews[i]
                val isSelected = (i == selectedIdx)
                val checkmark = card.getChildAt(2) as? TextView
                if (isSelected) {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#2E1E16"))
                        cornerRadius = 12 * density
                        setStroke((2 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    checkmark?.setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                    checkmark?.visibility = View.VISIBLE
                } else {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#14141E"))
                        cornerRadius = 12 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                    }
                    checkmark?.visibility = View.GONE
                }
            }
        }

        for (i in countries.indices) {
            val (flag, name) = countries[i]
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * density).toInt(), (13 * density).toInt(), (16 * density).toInt(), (13 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#14141E"))
                    cornerRadius = 12 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#23253B"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    updateCountrySelection(i)
                }
            }

            val flagView = TextView(this).apply {
                text = flag
                textSize = 22f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (12 * density).toInt()
                }
            }
            card.addView(flagView)

            val nameView = TextView(this).apply {
                text = name
                textSize = 14.5f
                setTextColor(Color.WHITE)
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            card.addView(nameView)

            val checkBadge = TextView(this).apply {
                text = "✓"
                textSize = 16f
                setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
                setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                visibility = View.GONE
            }
            card.addView(checkBadge)

            optionViews.add(card)
            optionsLayout.addView(card)
        }
        scrollView.addView(optionsLayout)
        root.addView(scrollView)

        val savedCountry = prefs.getString(KEY_USER_COUNTRY, null)
        if (!savedCountry.isNullOrBlank()) {
            val idx = countries.indexOfFirst { it.second == savedCountry }
            if (idx != -1) {
                updateCountrySelection(idx)
            }
        }

        // Finish Button
        finishBtn.setOnClickListener {
            if (selectedCountry.isBlank()) {
                app.lawnchair.ui.CustomNoticeToast.show(this@ArrowPuzzleActivity, "Please select your region to continue")
                return@setOnClickListener
            }
            prefs.edit()
                .putString(KEY_USER_COUNTRY, selectedCountry)
                .apply()
            executeNavigationWithAd(targetScreen = 7) {
                showScreen(7)
            }
        }
        root.addView(finishBtn)

        // Dedicated Bottom Banner Ad Container for Screen 6
        countryBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }
        root.addView(countryBannerContainer)

        return root
    }

    // ==========================================
    // SCREEN 4: DYNAMIC QUESTIONNAIRE ENGINE (Respects extra_screens from Gist)
    // ==========================================
    data class QuestionnaireQuestion(
        val category: String,
        val title: String,
        val subtitle: String,
        val options: List<Pair<String, String>>, // (Title, Description/Subtext)
        val prefKey: String
    )

    private val questionnaireQuestions = listOf(
        QuestionnaireQuestion(
            category = "Avatar Style",
            title = "What is your favorite avatar style?",
            subtitle = "Pick the style that best defines your Roblox character.",
            options = listOf(
                Pair("Trendy Streetwear", "Oversized hoodies, baggy cargo joggers & fresh kicks"),
                Pair("Anime & Cosplay", "Demon slayer katanas, spiky hair & battle auras"),
                Pair("Cute & Pastel Aesthetic", "Soft knit sweaters, cute skirts, pigtails & blush faces"),
                Pair("Cyber & Tactical", "Spec-ops armor, glowing neon visors & jetpacks")
            ),
            prefKey = "user_avatar_style"
        ),
        QuestionnaireQuestion(
            category = "Clothing Focus",
            title = "What clothing items do you collect most?",
            subtitle = "Curates instant asset codes and 3D preview cards for you.",
            options = listOf(
                Pair("Classic Shirts & Tops", "Graphic tees, flannels, ninja gi & hoodies"),
                Pair("Pants & Tactical Jeans", "Ripped denim, sneakerhead bottoms & combat pants"),
                Pair("3D Layered Jackets & Sweaters", "Puffers, varsity coats & cozy oversized cardigans"),
                Pair("Accessories & Back Wings", "Dual katanas, demon wings, capes & backpacks")
            ),
            prefKey = "user_clothing_focus"
        ),
        QuestionnaireQuestion(
            category = "Avatar Profile",
            title = "Which character type do you primarily build?",
            subtitle = "Optimizes avatar recommendations and starter bundle selections.",
            options = listOf(
                Pair("Cool Boy Outfits", "Clean fades, hypebeast fits & sword accessories"),
                Pair("Cute & Aesthetic Girl Outfits", "Wavy long hair, matching pastel sets & angelic wings"),
                Pair("Pro Gamer & Tryhard Fits", "Slim black outlines, high mobility combat skins"),
                Pair("Meme & Noob to Pro", "Hilarious troll skins, retro blocky classic characters")
            ),
            prefKey = "user_character_type"
        ),
        QuestionnaireQuestion(
            category = "Back Accessories",
            title = "What back gear completes your look?",
            subtitle = "Highlights custom Roblox asset IDs for your avatar back slot.",
            options = listOf(
                Pair("Dual Obsidian Katanas", "Crossed twin blades with black sheath wrappings"),
                Pair("Fallen Angel Feathered Wings", "Large dark demonic wings with particle aura"),
                Pair("Cyberpunk Thruster Jetpack", "High-tech mechanical booster exhaust manifolds"),
                Pair("Tactical Survival Backpack", "Heavy-duty military straps and camping bedrolls")
            ),
            prefKey = "user_back_gear"
        ),
        QuestionnaireQuestion(
            category = "Animations & Emotes",
            title = "What animation pack do you love most?",
            subtitle = "Pre-loads in-app dance previews and animation ID codes.",
            options = listOf(
                Pair("Victory Pop Dances", "Celebratory hype dance moves and rhythmic spins"),
                Pair("Ninja Flips & Acrobatics", "Dynamic agile backflips and parkour rolls"),
                Pair("Levitate & Zen Idle", "Floating meditation hover pose over the ground"),
                Pair("Server Hype Crowd Waves", "Double arm wave to get the whole server celebrating")
            ),
            prefKey = "user_animation_pack"
        ),
        QuestionnaireQuestion(
            category = "Game Experiences",
            title = "What Roblox games do you spend most time in?",
            subtitle = "Tunes skin codes tailored for popular server styles.",
            options = listOf(
                Pair("Blox Fruits & Anime Adventures", "Battle-ready combat outfits and anime swords"),
                Pair("Brookhaven & Berry Avenue RP", "Trendy modern civilian fits, luxury cars & homes"),
                Pair("Tower Defense & Tycoon Games", "Sci-fi armor, tactical commanders & commander hats"),
                Pair("BedWars & PvP Arenas", "Low-distraction competitive sweat skins")
            ),
            prefKey = "user_game_experience"
        ),
        QuestionnaireQuestion(
            category = "Converter & Economy",
            title = "Which calculator tool do you use most?",
            subtitle = "Sets up one-tap quick access in your Converter tab.",
            options = listOf(
                Pair("Daily Robux Calculator", "Track daily reward estimates by game days"),
                Pair("Builders Club (BC) to RBX", "Daily 15 RBX club formula counter"),
                Pair("Turbo Builders Club (TBC)", "Daily 35 RBX turbo allowance computation"),
                Pair("Outrageous Builders Club (OBC)", "Daily 60 RBX top-tier membership counter")
            ),
            prefKey = "user_calculator_pref"
        ),
        QuestionnaireQuestion(
            category = "Avatar Customization",
            title = "How often do you refresh your character fit?",
            subtitle = "Helps us notify you when trending weekly skin drops release.",
            options = listOf(
                Pair("Daily New Fits", "Love flexing fresh outfits on every server join"),
                Pair("Weekly Theme Tweaks", "Rotate outfits depending on game genre and events"),
                Pair("Monthly Makeover", "Stick with a signature look and upgrade rare items"),
                Pair("First Time Pro Skin Hunter", "Building my very first complete pro avatar")
            ),
            prefKey = "user_refresh_frequency"
        ),
        QuestionnaireQuestion(
            category = "Hairstyles",
            title = "What hairstyle fits your avatar?",
            subtitle = "Filters boy, girl, and anime hair codes.",
            options = listOf(
                Pair("Messy Skater Undercut", "Textured messy fringe paired with clean faded sides"),
                Pair("Anime Spiky Battle Hair", "Dynamic gravity-defying spiky battle shonen hair"),
                Pair("Soft Pastel Twin Pigtails", "Soft wavy twin pigtails with cute ribbon clips"),
                Pair("Cyber Neon Gradient Fade", "Two-tone gradient fade with luminous neon tips")
            ),
            prefKey = "user_hair_style"
        ),
        QuestionnaireQuestion(
            category = "Head Gear & Hats",
            title = "What head accessory do you rock?",
            subtitle = "Recommends head items and crowns.",
            options = listOf(
                Pair("Demon Horns & Obsidian Crowns", "Curved demon horns with glowing ember tips"),
                Pair("Cyberpunk HUD Visors", "Full-face cybernetic visor helm with targeting HUD optics"),
                Pair("Cute Animal Ears & Beanies", "Soft plush bunny ears and cozy knit winter beanies"),
                Pair("Tactical Army Helmets", "Camouflage combat ballistic helmet with night vision")
            ),
            prefKey = "user_head_gear"
        ),
        QuestionnaireQuestion(
            category = "Face Expressions",
            title = "What face expression do you wear?",
            subtitle = "Selects expressive classic Roblox faces.",
            options = listOf(
                Pair("Confident Battle Smirk", "Subtle charming smirk with determined battle eyes"),
                Pair("Starry Eyes Aesthetic Smile", "Big sparkling anime eyes with blushed excitement cheeks"),
                Pair("Battle Scar Warrior Grin", "Rugged warrior grin with a slash scar over brow"),
                Pair("Classic Soft Blush Smile", "Minimalist soft smile with gentle pastel cheek blush")
            ),
            prefKey = "user_face_expression"
        ),
        QuestionnaireQuestion(
            category = "Color Palette",
            title = "What Roblox outfit color palette do you prefer?",
            subtitle = "Pre-loads matching shirts, pants, and gear sets.",
            options = listOf(
                Pair("Dark Monochrome & Obsidian", "All-black stealth aesthetics with charcoal accents"),
                Pair("Neon Cyan & Purple Glow", "Vibrant cyber synthwave gradients and electric light"),
                Pair("Warm Pastel & Aesthetic Creams", "Soft pink, lavender, mint and ivory sets"),
                Pair("High-Contrast Red & Crimson", "Energetic crimson highlights on jet-black canvas")
            ),
            prefKey = "user_color_palette"
        ),
        QuestionnaireQuestion(
            category = "Shoulder Gear",
            title = "What shoulder companion travels with you?",
            subtitle = "Curates miniature animated pets and badges.",
            options = listOf(
                Pair("Mini Shoulder Dragon", "Tiny winged dragon breathing subtle smoke embers"),
                Pair("Cyber Droid Drone", "Floating robotic scout unit with LED sensor eye"),
                Pair("Cute Shoulder Kitty", "Playful companion kitten resting on your shoulder"),
                Pair("Golden Floating Orb", "Mystic glowing sphere channeling magical energy")
            ),
            prefKey = "user_shoulder_gear"
        ),
        QuestionnaireQuestion(
            category = "Hand Gear & Weapons",
            title = "What in-game gear do you equip?",
            subtitle = "Filters props, blasters, and swords.",
            options = listOf(
                Pair("Energy Sword & Katana", "Bladed steel weapons with elemental trail effects"),
                Pair("Magic Spellbook & Staff", "Ancient grimoire with levitating rune crystal staff"),
                Pair("Tactical Paintball Blaster", "High-tech rapid firing toy blaster with dual hopper"),
                Pair("Musical Boombox & Beats", "Vintage retro radio playing server audio tracks")
            ),
            prefKey = "user_hand_gear"
        ),
        QuestionnaireQuestion(
            category = "Code Finding",
            title = "How do you find your skin IDs?",
            subtitle = "Tailors our copy-paste toolbars for your workflow.",
            options = listOf(
                Pair("In-App Asset ID Copier", "One-click copy to clipboard directly into Roblox"),
                Pair("Catalog Keyword Search", "Browsing by category tags like Anime, Y2K, or Cyber"),
                Pair("Community Trending Showcase", "Exploring top weekly rated outfits and bundles"),
                Pair("Replicating Pro Fits", "Recreating looks from top YouTubers and streamers")
            ),
            prefKey = "user_code_finding"
        ),
        QuestionnaireQuestion(
            category = "App Goal",
            title = "What is your top goal in the app?",
            subtitle = "Personalizes your default home tab upon launch.",
            options = listOf(
                Pair("Instant 1-Click Asset ID Codes", "Quick copy codes for Roblox avatar customizer"),
                Pair("3D Skin & Outfit Previews", "Inspect full character models before equipping"),
                Pair("Accurate Daily Robux Calculator", "Calculate reward projections and membership values"),
                Pair("Discovering Rare Avatar Items", "Uncover hidden gems, limited items, and promo outfits")
            ),
            prefKey = "user_top_goal"
        )
    )

    private fun getQuestionOptionIcon(category: String, optionIndex: Int): Int {
        return when (category) {
            "Avatar Style" -> when (optionIndex) {
                0 -> R.drawable.ic_outfit
                1 -> R.drawable.ic_shirt
                2 -> R.drawable.ic_hair
                else -> R.drawable.ic_gear
            }
            "Clothing Focus" -> when (optionIndex) {
                0 -> R.drawable.ic_shirt
                1 -> R.drawable.ic_pant
                2 -> R.drawable.ic_jackets
                else -> R.drawable.ic_back_
            }
            "Avatar Profile" -> when (optionIndex) {
                0 -> R.drawable.ic_outfit_select
                1 -> R.drawable.ic_hair
                2 -> R.drawable.ic_gear
                else -> R.drawable.ic_robolox
            }
            "Back Accessories" -> when (optionIndex) {
                0 -> R.drawable.ic_back_
                1 -> R.drawable.ic_gear
                2 -> R.drawable.ic_bundles
                else -> R.drawable.ic_neck
            }
            "Animations & Emotes" -> when (optionIndex) {
                0 -> R.drawable.ic_emotes
                1 -> R.drawable.ic_play
                2 -> R.drawable.ic_spin
                else -> R.drawable.ic_winner
            }
            "Head & Hair Styles" -> when (optionIndex) {
                0 -> R.drawable.ic_head
                1 -> R.drawable.ic_hair
                2 -> R.drawable.ic_face
                else -> R.drawable.ic_bundles
            }
            "Pants & Tactical Fits" -> when (optionIndex) {
                0 -> R.drawable.ic_pant
                1 -> R.drawable.ic_shoes
                2 -> R.drawable.ic_shorts
                else -> R.drawable.ic_waist
            }
            "Sweaters & Jackets" -> when (optionIndex) {
                0 -> R.drawable.ic_jackets
                1 -> R.drawable.ic_sweeter
                2 -> R.drawable.ic_shirt
                else -> R.drawable.ic_outfit
            }
            "Roblox Bundles" -> when (optionIndex) {
                0 -> R.drawable.ic_bundles
                1 -> R.drawable.ic_robolox
                2 -> R.drawable.ic_gear
                else -> R.drawable.ic_outfit
            }
            "RBX Calculator Focus" -> when (optionIndex) {
                0 -> R.drawable.ic_bc_torbx
                1 -> R.drawable.ic_tbc_to_rbx
                2 -> R.drawable.ic_rbx_to_dollar
                else -> R.drawable.ic_point_ch
            }
            "T-Shirts & Decals" -> when (optionIndex) {
                0 -> R.drawable.ic_tshirt
                1 -> R.drawable.ic_shirt
                2 -> R.drawable.ic_outfit
                else -> R.drawable.ic_stylish
            }
            "Gear & Weapon Props" -> when (optionIndex) {
                0 -> R.drawable.ic_gear
                1 -> R.drawable.ic_back_
                2 -> R.drawable.ic_winner
                else -> R.drawable.ic_bundles
            }
            "Faces & Expressions" -> when (optionIndex) {
                0 -> R.drawable.ic_face
                1 -> R.drawable.ic_head
                2 -> R.drawable.ic_emotes
                else -> R.drawable.ic_play
            }
            "Shoe Styles & Kicks" -> when (optionIndex) {
                0 -> R.drawable.ic_shoes
                1 -> R.drawable.ic_pant
                2 -> R.drawable.ic_shorts
                else -> R.drawable.ic_outfit
            }
            "UGC & Community Accessories" -> when (optionIndex) {
                0 -> R.drawable.ic_robolox
                1 -> R.drawable.ic_bundles
                2 -> R.drawable.ic_gear
                else -> R.drawable.ic_stylish
            }
            else -> when (optionIndex % 4) {
                0 -> R.drawable.ic_outfit
                1 -> R.drawable.ic_shirt
                2 -> R.drawable.ic_pant
                else -> R.drawable.ic_robolox
            }
        }
    }

    private fun getQuestionOptionImage(category: String, optionIndex: Int): Int {
        return when (category) {
            "Avatar Style" -> when (optionIndex) {
                0 -> R.drawable.bundle_img_17
                1 -> R.drawable.back_img_23
                2 -> R.drawable.dresses_img_9
                else -> R.drawable.bundle_img_10
            }
            "Clothing Focus" -> when (optionIndex) {
                0 -> R.drawable.shirt_img_3
                1 -> R.drawable.pant_img_26
                2 -> R.drawable.sweater_img_11
                else -> R.drawable.back_img_19
            }
            "Avatar Profile" -> when (optionIndex) {
                0 -> R.drawable.tshirt_img_10
                1 -> R.drawable.dresses_img_5
                2 -> R.drawable.bundle_img_14
                else -> R.drawable.bundle_img_12
            }
            "Back Accessories" -> when (optionIndex) {
                0 -> R.drawable.back_img_1
                1 -> R.drawable.back_img_19
                2 -> R.drawable.back_img_27
                else -> R.drawable.back_img_11
            }
            "Animations & Emotes" -> when (optionIndex) {
                0 -> R.drawable.emote_img_5
                1 -> R.drawable.emote_img_9
                2 -> R.drawable.emote_img_11
                else -> R.drawable.emote_img_27
            }
            "Head & Hair Styles" -> when (optionIndex) {
                0 -> R.drawable.hair_img_4
                1 -> R.drawable.hair_img_8
                2 -> R.drawable.hair_img_13
                else -> R.drawable.hair_img_29
            }
            "Pants & Tactical Fits" -> when (optionIndex) {
                0 -> R.drawable.pant_img_3
                1 -> R.drawable.shorts_img_3
                2 -> R.drawable.skirt_img_2
                else -> R.drawable.pant_img_30
            }
            "Sweaters & Jackets" -> when (optionIndex) {
                0 -> R.drawable.jacket_img_17
                1 -> R.drawable.sweater_img_27
                2 -> R.drawable.sweater_img_11
                else -> R.drawable.main_jackets_img
            }
            "Roblox Bundles" -> when (optionIndex) {
                0 -> R.drawable.bundle_img_1
                1 -> R.drawable.bundle_img_10
                2 -> R.drawable.bundle_img_16
                else -> R.drawable.bundle_img_17
            }
            "RBX Calculator Focus", "Converter & Economy" -> when (optionIndex) {
                0 -> R.drawable.ic_bc_torbx
                1 -> R.drawable.ic_tbc_to_rbx
                2 -> R.drawable.ic_rbx_to_dollar
                else -> R.drawable.ic_point_ch
            }
            "T-Shirts & Decals" -> when (optionIndex) {
                0 -> R.drawable.tshirt_img_3
                1 -> R.drawable.tshirt_img_10
                2 -> R.drawable.tshirt_img_26
                else -> R.drawable.tshirt_img_30
            }
            "Gear & Weapon Props" -> when (optionIndex) {
                0 -> R.drawable.gear_img_21
                1 -> R.drawable.back_img_1
                2 -> R.drawable.back_img_27
                else -> R.drawable.bundle_img_1
            }
            "Faces & Expressions" -> when (optionIndex) {
                0 -> R.drawable.face_img_10
                1 -> R.drawable.head_img_2
                2 -> R.drawable.head_img_21
                else -> R.drawable.bundle_img_17
            }
            "Shoe Styles & Kicks" -> when (optionIndex) {
                0 -> R.drawable.shoes_img_16
                1 -> R.drawable.pant_img_10
                2 -> R.drawable.shorts_img_11
                else -> R.drawable.bundle_img_17
            }
            "Game Experiences" -> when (optionIndex) {
                0 -> R.drawable.back_img_1
                1 -> R.drawable.bundle_img_17
                2 -> R.drawable.gear_img_21
                else -> R.drawable.bundle_img_14
            }
            else -> when (optionIndex % 4) {
                0 -> R.drawable.bundle_img_1
                1 -> R.drawable.bundle_img_17
                2 -> R.drawable.tshirt_img_26
                else -> R.drawable.back_img_19
            }
        }
    }

    private fun createScreenQuestionnaire(): View {
        val density = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (4 * density).toInt())
        }

        // Header Section
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }

        questionnaireStepBadge = TextView(this).apply {
            text = "QUESTION 1 OF 3 • AVATAR STYLE"
            textSize = 9.5f
            setTextColor(AppThemeColors.PRIMARY)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFF7ED"))
                cornerRadius = 6 * density
                setStroke((1 * density).toInt(), Color.parseColor("#FFEDD5"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        header.addView(questionnaireStepBadge)

        // Dynamic Progress bar
        questionnaireProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (3.5f * density).toInt()
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
            max = 100
            progress = 33
            progressDrawable = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY)
                cornerRadius = 2 * density
            }
        }
        header.addView(questionnaireProgressBar)

        questionnaireTitle = TextView(this).apply {
            text = "What is your favorite avatar style?"
            textSize = 18f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        header.addView(questionnaireTitle)

        questionnaireSubtitle = TextView(this).apply {
            text = "We customize outfit codes, skins, and 3D accessories for you."
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            setLineSpacing(1.5f * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }
        header.addView(questionnaireSubtitle)
        root.addView(header)

        // Scrollable Options Area
        questionnaireScrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isVerticalScrollBarEnabled = false
        }

        questionnaireOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        questionnaireScrollView.addView(questionnaireOptionsContainer)
        root.addView(questionnaireScrollView)

        // Native Ad Container between options and continue button
        questionnaireNativeAdContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (3 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
            visibility = View.GONE
        }
        root.addView(questionnaireNativeAdContainer)

        // Continue Button with embedded Circular Progress Spinner
        val continueBtnContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                topMargin = (6 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }

        questionnaireContinueBtn = TextView(this).apply {
            text = "Continue  →"
            textSize = 14.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            alpha = 1.0f
            isClickable = true
            isFocusable = true
        }
        continueBtnContainer.addView(questionnaireContinueBtn)

        questionnaireContinueSpinner = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                (26 * density).toInt(),
                (26 * density).toInt(),
                Gravity.CENTER
            )
            elevation = 16 * density
            indeterminateDrawable?.let { drawable ->
                val wrapped = androidx.core.graphics.drawable.DrawableCompat.wrap(drawable.mutate())
                androidx.core.graphics.drawable.DrawableCompat.setTint(wrapped, Color.WHITE)
                androidx.core.graphics.drawable.DrawableCompat.setTintMode(wrapped, android.graphics.PorterDuff.Mode.SRC_IN)
                indeterminateDrawable = wrapped
            }
            try {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                indeterminateTintMode = android.graphics.PorterDuff.Mode.SRC_IN
            } catch (_: Exception) {}
            visibility = View.GONE
        }
        continueBtnContainer.addView(questionnaireContinueSpinner)

        root.addView(continueBtnContainer)

        // Bottom Docked Banner Container
        questionnaireBannerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
                bottomMargin = (2 * density).toInt()
            }
        }
        root.addView(questionnaireBannerContainer)

        return root
    }

    private fun setupQuestionnaireStep(stepIndex: Int) {
        val totalSteps = getTotalQuestionSteps()
        if (totalSteps <= 0) {
            showScreen(0)
            return
        }
        val step = stepIndex.coerceIn(0, totalSteps - 1)
        currentQuestionStep = step
        selectedOptionIndex = -1

        val questionIndex = step % questionnaireQuestions.size
        val question = questionnaireQuestions[questionIndex]
        val cycle = step / questionnaireQuestions.size
        val stepPrefKey = if (cycle == 0) question.prefKey else "${question.prefKey}_step_$step"
        val density = resources.displayMetrics.density

        // Update badge and progress
        questionnaireStepBadge.text = "QUESTION ${step + 1} OF $totalSteps • ${question.category.uppercase()}"
        val progressVal = (((step + 1).toFloat() / totalSteps.toFloat()) * 100).toInt()
        questionnaireProgressBar.progress = progressVal

        questionnaireTitle.text = question.title
        questionnaireSubtitle.text = question.subtitle

        val virtualActivityName = when (questionIndex % 10) {
            0 -> "SelectExperienceActivity"
            1 -> "SelectStyleActivity"
            2 -> "SelectFormatActivity"
            3 -> "SelectResolutionActivity"
            4 -> "SelectColorGradeActivity"
            5 -> "SelectAudioWorkflowActivity"
            6 -> "SelectEffectsActivity"
            7 -> "SelectPlatformActivity"
            8 -> "SelectLanguageActivity"
            else -> "SelectToolsActivity"
        }
        val virtualScreenTitle = "Onboarding_${step + 1}_$virtualActivityName"
        try {
            window.setTitle(virtualScreenTitle)
        } catch (_: Exception) {}
        app.lawnchair.monetization.AdMobManager.logVirtualScreenView(this, virtualScreenTitle, virtualActivityName)

        // Reset continue button state
        questionnaireContinueSpinner.visibility = View.GONE
        questionnaireContinueBtn.isEnabled = true
        questionnaireContinueBtn.text = if (step + 1 >= totalSteps) "Complete Setup  ✓" else "Continue  →"
        questionnaireContinueBtn.background = GradientDrawable().apply {
            setColor(Color.parseColor("#F1F5F9"))
            cornerRadius = 14 * density
            setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
        }
        questionnaireContinueBtn.setTextColor(Color.parseColor("#94A3B8"))
        questionnaireContinueBtn.elevation = 0f

        questionnaireOptionsContainer.removeAllViews()
        val optionViews = mutableListOf<LinearLayout>()

        fun selectOption(idx: Int) {
            selectedOptionIndex = idx
            questionnaireContinueSpinner.visibility = View.GONE
            questionnaireContinueBtn.text = if (step + 1 >= totalSteps) "Complete Setup  ✓" else "Continue  →"
            questionnaireContinueBtn.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(AppThemeColors.PRIMARY, AppThemeColors.PRIMARY_GRADIENT_END)
            ).apply {
                cornerRadius = 14 * density
            }
            questionnaireContinueBtn.setTextColor(Color.WHITE)
            questionnaireContinueBtn.elevation = 4 * density

            for (i in optionViews.indices) {
                val card = optionViews[i]
                val isSelected = (i == idx)
                val imgContainer = card.getChildAt(0) as? FrameLayout
                val checkmark = imgContainer?.getChildAt(1) as? TextView
                val tView = card.getChildAt(1) as? TextView
                val dView = card.getChildAt(2) as? TextView

                if (isSelected) {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#FFF7ED"))
                        cornerRadius = 14 * density
                        setStroke((2 * density).toInt(), AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    imgContainer?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#FFEDD5"))
                        cornerRadius = 10 * density
                    }
                    tView?.setTextColor(Color.parseColor("#9A3412"))
                    dView?.setTextColor(Color.parseColor("#C2410C"))
                    checkmark?.visibility = View.VISIBLE
                } else {
                    card.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F8FAFC"))
                        cornerRadius = 14 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                    }
                    imgContainer?.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F1F5F9"))
                        cornerRadius = 10 * density
                    }
                    tView?.setTextColor(Color.parseColor("#0F172A"))
                    dView?.setTextColor(Color.parseColor("#64748B"))
                    checkmark?.visibility = View.GONE
                }
            }
        }

        val totalOptions = question.options.size
        for (i in 0 until totalOptions step 2) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }

            for (col in 0..1) {
                val optIdx = i + col
                if (optIdx >= totalOptions) {
                    val emptySpacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 0, 1f).apply {
                            marginStart = (4 * density).toInt()
                        }
                    }
                    rowLayout.addView(emptySpacer)
                    continue
                }

                val (optTitle, optDesc) = question.options[optIdx]
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col == 0) marginEnd = (4 * density).toInt()
                        else marginStart = (4 * density).toInt()
                    }
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F8FAFC"))
                        cornerRadius = 14 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        it.animate().scaleX(0.96f).scaleY(0.96f).setDuration(60).withEndAction {
                            it.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                        }.start()
                        selectOption(optIdx)
                    }
                }

                val imgContainer = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (82 * density).toInt()
                    )
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F1F5F9"))
                        cornerRadius = 10 * density
                    }
                    clipToOutline = true
                }

                val outfitRes = getQuestionOptionImage(question.category, optIdx)
                val outfitImgView = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                    setImageResource(outfitRes)
                }
                imgContainer.addView(outfitImgView)

                val checkBadge = TextView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        (22 * density).toInt(),
                        (22 * density).toInt(),
                        Gravity.TOP or Gravity.END
                    ).apply {
                        topMargin = (4 * density).toInt()
                        marginEnd = (4 * density).toInt()
                    }
                    text = "✓"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(AppThemeColors.PRIMARY_GRADIENT_END)
                    }
                    visibility = View.GONE
                }
                imgContainer.addView(checkBadge)
                card.addView(imgContainer)

                val tView = TextView(this).apply {
                    text = optTitle
                    textSize = 12f
                    setTextColor(Color.parseColor("#0F172A"))
                    setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (6 * density).toInt()
                    }
                }
                card.addView(tView)

                val dView = TextView(this).apply {
                    text = optDesc
                    textSize = 9.5f
                    setTextColor(Color.parseColor("#64748B"))
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (2 * density).toInt()
                    }
                }
                card.addView(dView)

                optionViews.add(card)
                rowLayout.addView(card)
            }

            questionnaireOptionsContainer.addView(rowLayout)
        }

        // Restore previously saved answer if exists
        val savedAns = prefs.getString(stepPrefKey, null)
        if (!savedAns.isNullOrBlank()) {
            val idx = question.options.indexOfFirst { it.first == savedAns }
            if (idx != -1) {
                selectOption(idx)
            }
        }

        // Display Native Ad & Adaptive Banner on Extra Screen (Questionnaire) - Bigger standard template
        try {
            if (::questionnaireNativeAdContainer.isInitialized) {
                questionnaireNativeAdContainer.visibility = View.VISIBLE
                app.lawnchair.monetization.AdMobManager.displayNativeAd(this, questionnaireNativeAdContainer, isExtraScreen = true, isCompact = false)
            }
            if (::questionnaireBannerContainer.isInitialized) {
                app.lawnchair.monetization.AdMobManager.showSharedBanner(this, questionnaireBannerContainer)
            }
        } catch (e: Exception) {
            android.util.Log.e("ArrowPuzzleActivity", "Error showing questionnaire ads: ${e.message}", e)
        }

        questionnaireContinueBtn.setOnClickListener {
            if (selectedOptionIndex < 0 || selectedOptionIndex >= question.options.size) {
                app.lawnchair.ui.CustomNoticeToast.show(this@ArrowPuzzleActivity, "Please select an option to continue")
                return@setOnClickListener
            }

            val chosenValue = question.options[selectedOptionIndex].first
            prefs.edit().putString(stepPrefKey, chosenValue).apply()

            // Show crisp white circular loading spinner inside Continue button
            questionnaireContinueBtn.text = ""
            questionnaireContinueBtn.isEnabled = false
            questionnaireContinueSpinner.bringToFront()
            questionnaireContinueSpinner.elevation = 20 * density
            questionnaireContinueSpinner.indeterminateDrawable?.let { d ->
                androidx.core.graphics.drawable.DrawableCompat.setTint(d, Color.WHITE)
            }
            questionnaireContinueSpinner.visibility = View.VISIBLE

            questionnaireContinueBtn.postDelayed({
                executeNavigationWithAd {
                    runOnUiThread {
                        questionnaireContinueSpinner.visibility = View.GONE
                        questionnaireContinueBtn.isEnabled = true
                    }
                    if (currentQuestionStep + 1 < totalSteps) {
                        currentQuestionStep++
                        setupQuestionnaireStep(currentQuestionStep)
                        questionnaireScrollView.smoothScrollTo(0, 0)
                    } else {
                        showScreen(7) // Personalizing animation
                    }
                }
            }, 300L)
        }
    }

    // ==========================================
    // SCREEN 7: PERSONALIZING ENGINE (Progress Animation)
    // ==========================================
    private fun createScreenPersonalizing(): View {
        val density = resources.displayMetrics.density

        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
        }

        val centerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                setMargins((28 * density).toInt(), 0, (28 * density).toInt(), 0)
            }
        }

        val iconBadge = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_home_comp)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                (80 * density).toInt(),
                (80 * density).toInt()
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setStroke((1.5f * density).toInt(), AppThemeColors.PRIMARY_BORDER_TINT)
            }
        }
        centerBox.addView(iconBadge)

        val titleView = TextView(this).apply {
            text = "Personalizing Your Avatar..."
            textSize = 21f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        centerBox.addView(titleView)

        val subView = TextView(this).apply {
            text = "Curating boy & girl skins, 3D accessories, and outfit codes based on your style"
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (28 * density).toInt()
            }
        }
        centerBox.addView(subView)

        personalizingProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (6 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            max = 100
            progress = 0
            progressDrawable = GradientDrawable().apply {
                setColor(AppThemeColors.PRIMARY_GRADIENT_END)
                cornerRadius = 3 * density
            }
        }
        centerBox.addView(personalizingProgressBar)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        personalizingStatusText = TextView(this).apply {
            text = "Analyzing avatar preference & skin style..."
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(personalizingStatusText)

        personalizingPercentText = TextView(this).apply {
            text = "0%"
            textSize = 13f
            setTextColor(AppThemeColors.PRIMARY_GRADIENT_END)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        row.addView(personalizingPercentText)

        centerBox.addView(row)
        root.addView(centerBox)

        return root
    }

    private fun startPersonalizingAnimation() {
        if (isPersonalizingRunning) return
        isPersonalizingRunning = true

        var currentProgress = 0
        val progressHandler = Handler(Looper.getMainLooper())
        val progressRunnable = object : Runnable {
            override fun run() {
                currentProgress += 2
                if (currentProgress > 100) currentProgress = 100

                personalizingProgressBar?.progress = currentProgress
                personalizingPercentText?.text = "$currentProgress%"

                when {
                    currentProgress < 25 -> personalizingStatusText?.text = "Analyzing avatar preference & skin style..."
                    currentProgress < 50 -> personalizingStatusText?.text = "Calibrating 3D bundles, shirts & accessories..."
                    currentProgress < 75 -> personalizingStatusText?.text = "Indexing asset IDs & Robux converter values..."
                    currentProgress < 95 -> personalizingStatusText?.text = "Finalizing Roblox Skins Customizer..."
                    else -> personalizingStatusText?.text = "Ready! Opening Avatar Catalog..."
                }

                if (currentProgress < 100) {
                    progressHandler.postDelayed(this, 50L) // 50ms * 50 = 2500ms total
                } else {
                    progressHandler.postDelayed({
                        isPersonalizingRunning = false
                        val completedScreens = getTotalQuestionSteps()
                        prefs.edit()
                            .putBoolean(KEY_PROFILING_DONE, true)
                            .putBoolean(KEY_ONBOARDING_DONE, true)
                            .putInt(KEY_PROFILING_COMPLETED_FOR_SCREENS, completedScreens)
                            .apply()
                        app.lawnchair.monetization.AdMobManager.completeOnboarding(this@ArrowPuzzleActivity)
                        showScreen(0)
                    }, 400L)
                }
            }
        }
        progressHandler.post(progressRunnable)
    }

    // ==========================================
    // NAVIGATION LOADING OVERLAY (Debounce Blocker & Spinner)
    // ==========================================
    private fun createNavLoadingOverlay(): View {
        val density = resources.displayMetrics.density

        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#330F172A"))
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }

        // Horizontal Indeterminate Progress Bar at top edge
        val horizontalBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (4 * density).toInt(),
                Gravity.TOP
            )
            try {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(AppThemeColors.PRIMARY_GRADIENT_END)
            } catch (_: Exception) {}
        }
        root.addView(horizontalBar)

        // Floating pill below the progress bar
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = (24 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 24 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            elevation = 6 * density
        }

        val miniSpinner = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (10 * density).toInt()
            }
            try {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(AppThemeColors.PRIMARY_GRADIENT_END)
            } catch (_: Exception) {}
        }
        pill.addView(miniSpinner)

        val pillText = TextView(this).apply {
            text = "Preparing your skins, please wait..."
            textSize = 13f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        pill.addView(pillText)
        root.addView(pill)

        return root
    }

    // ==========================================
    // SPLASH LOADING OVERLAY (Gist & Marketing Sync)
    // ==========================================
    private fun createSplashLoadingOverlay(): FrameLayout {
        val density = resources.displayMetrics.density

        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }

        val centerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                leftMargin = (32 * density).toInt()
                rightMargin = (32 * density).toInt()
            }
        }

        // App Icon
        val iconSize = (76 * density).toInt()
        val appIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                bottomMargin = (18 * density).toInt()
            }
            setImageResource(R.drawable.ic_launcher_home_comp)
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
        }
        centerLayout.addView(appIcon)

        // App Name
        val appTitle = TextView(this).apply {
            text = getString(R.string.derived_app_name)
            textSize = 23f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        centerLayout.addView(appTitle)

        // Tagline / Subtitle
        val appTagline = TextView(this).apply {
            text = "Roblox Outfits, Skins & RBX Tools"
            textSize = 13.5f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (36 * density).toInt()
            }
        }
        centerLayout.addView(appTagline)

        // Circular ProgressBar
        splashProgressBar = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (42 * density).toInt(),
                (42 * density).toInt()
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
            isIndeterminate = true
            try {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(AppThemeColors.PRIMARY_GRADIENT_END)
            } catch (_: Exception) {}
        }
        centerLayout.addView(splashProgressBar)

        // Status Text
        splashStatusText = TextView(this).apply {
            text = "Loading Roblox Outfit Studio..."
            textSize = 14.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        centerLayout.addView(splashStatusText)

        // Sub Status Text (e.g. for slow internet or network notice)
        splashSubStatusText = TextView(this).apply {
            text = "Connecting to cloud configuration..."
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        centerLayout.addView(splashSubStatusText)

        // Retry Button (shown on offline or failed network)
        splashRetryBtn = TextView(this).apply {
            text = "Retry Connection"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            visibility = View.GONE
            elevation = 6 * density
            layoutParams = LinearLayout.LayoutParams(
                (190 * density).toInt(),
                (46 * density).toInt()
            ).apply {
                topMargin = (24 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FF5E36"), Color.parseColor("#FF8A4C"))
            ).apply {
                cornerRadius = 23 * density
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                splashRetryBtn.visibility = View.GONE
                splashProgressBar.visibility = View.VISIBLE
                startSplashLoadingFlow()
            }
        }
        centerLayout.addView(splashRetryBtn)

        root.addView(centerLayout)
        return root
    }

    private fun isNetworkConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun startSplashLoadingFlow() {
        gistFetchAttempts++

        if (!isNetworkConnected()) {
            showSplashRetry("No internet connection detected", "Please connect to the internet and tap retry")
            return
        }

        // Explicit security block check (VPN / Developer Options)
        val secMsg = GeoIpManager.getSecurityBlockMessage(this)
        if (secMsg != null) {
            val subMsg = GeoIpManager.getSecurityBlockSubtitle(this)
            showSplashRetry(secMsg, subMsg)
            GeoIpManager.showSecurityToast(this)
            return
        }

        splashStatusText.text = "Initializing workspace..."
        splashSubStatusText.text = if (gistFetchAttempts > 1) {
            "Connecting to cloud configuration (Attempt $gistFetchAttempts/3)..."
        } else {
            "Connecting to cloud configuration..."
        }
        splashRetryBtn.visibility = View.GONE
        splashProgressBar.visibility = View.VISIBLE

        // Slow internet notification timer (3.5s)
        splashSlowNoticeRunnable?.let { splashHandler.removeCallbacks(it) }
        splashSlowNoticeRunnable = Runnable {
            if (isSplashActive) {
                if (!isNetworkConnected()) {
                    showSplashRetry("No internet connection detected", "Check your Wi-Fi or mobile data")
                } else {
                    splashSubStatusText.text = "Slow internet connection, optimizing setup..."
                }
            }
        }
        splashHandler.postDelayed(splashSlowNoticeRunnable!!, 3500L)

        isGistFetched = RemoteConfigManager.hasLiveGistLoaded
        isMarketingEvaluated = InstallReferrerManager.isReferrerChecked(this)
        if (isMarketingEvaluated) {
            isMarketingUser = InstallReferrerManager.isMarketingCampaignUser(this) || RemoteConfigManager.isMarketingMode(this)
        }
        onGistOrMarketingUpdated()

        // Fetch Gist
        RemoteConfigManager.fetchFromGistWithResult(this, force = true) { success, _ ->
            if (success) {
                isGistFetched = true
                onGistOrMarketingUpdated()
            } else {
                if (isSplashActive) {
                    val secMsg = GeoIpManager.getSecurityBlockMessage(this)
                    if (secMsg != null) {
                        val subMsg = GeoIpManager.getSecurityBlockSubtitle(this)
                        showSplashRetry(secMsg, subMsg)
                        GeoIpManager.showSecurityToast(this)
                        return@fetchFromGistWithResult
                    }
                    if (isNetworkConnected() && gistFetchAttempts >= 3) {
                        // After 3 failed attempts with network connected (issue on Gist/server side):
                        // Let the user in immediately!
                        // If marketing campaign user -> shows both permissions (needUsage defaults to true), then organic flow.
                        // If organic user -> proceeds directly to organic flow.
                        android.util.Log.w("ArrowPuzzleActivity", "Gist unreachable after 3 attempts with internet connected. Falling back into app.")
                        isGistFetched = true
                        dismissSplashAndProceed()
                    } else {
                        val subMsg = if (isNetworkConnected()) {
                            "Server temporarily unreachable (Attempt $gistFetchAttempts/3). Tap retry."
                        } else {
                            "Please check your internet connection and tap retry."
                        }
                        showSplashRetry("Connection Error", subMsg)
                    }
                }
            }
        }

        // Side-by-side marketing check
        InstallReferrerManager.checkInstallReferrer(this) { isCampaign ->
            isMarketingEvaluated = true
            isMarketingUser = isCampaign || RemoteConfigManager.isMarketingMode(this)
            onGistOrMarketingUpdated()
        }
    }

    private fun onGistOrMarketingUpdated() {
        if (!isSplashActive) return

        val gistReady = isGistFetched || RemoteConfigManager.hasLiveGistLoaded
        val referrerReady = isMarketingEvaluated || InstallReferrerManager.isReferrerChecked(this)
        android.util.Log.i("ArrowSplash", "onGistOrMarketingUpdated: gistReady=$gistReady, referrerReady=$referrerReady, isMarketing=${RemoteConfigManager.isMarketingMode(this)}")

        // 1. If Gist is ready and Gist specifies is_launcher: true (or dark_mode: true),
        // user is ALWAYS in launcher mode regardless of referrer! Proceed immediately.
        if (gistReady && RemoteConfigManager.isMarketingMode(this)) {
            dismissSplashAndProceed()
            return
        }

        // 2. Both Gist AND Referrer must be resolved before proceeding:
        // We must know Gist config (is_launcher & require_usage_access) AND campaign status
        // so that an organic user with is_launcher: true in Gist is NEVER mistakenly treated as organic!
        if (gistReady && referrerReady) {
            dismissSplashAndProceed()
        }
    }

    private fun showSplashRetry(status: String, subStatus: String) {
        if (!::splashLoadingOverlay.isInitialized) return
        isSplashActive = true
        splashSlowNoticeRunnable?.let { splashHandler.removeCallbacks(it) }
        splashLoadingOverlay.alpha = 1f
        splashLoadingOverlay.visibility = View.VISIBLE
        splashStatusText.text = status
        splashSubStatusText.text = subStatus
        splashProgressBar.visibility = View.INVISIBLE
        splashRetryBtn.visibility = View.VISIBLE
    }

    private fun dismissSplashAndProceed() {
        if (!isSplashActive) return
        isSplashActive = false
        splashSlowNoticeRunnable?.let { splashHandler.removeCallbacks(it) }
        splashLoadingOverlay.animate()
            .alpha(0f)
            .setDuration(250)
            .withEndAction {
                splashLoadingOverlay.visibility = View.GONE
                updateScreenState()
            }
            .start()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Do NOT pull activity back if a fullscreen ad or ad click-through is active
        if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
            app.lawnchair.monetization.AdMobManager.isAdClickGraceActive() ||
            app.lawnchair.monetization.CctHelper.isCctOpen) {
            android.util.Log.e("ArrowPuzzleActivity", "onUserLeaveHint: Ad/browser flow active. Suppressing bringBack.")
            return
        }
        // Apply forced_launcher_home only when config is true AND both permissions are enabled!
        if (RemoteConfigManager.isForcedLauncherHome(this)) {
            val profDone = prefs.getBoolean(KEY_PROFILING_DONE, false)
            if (!profDone) {
                // Delay slightly so GMA SDK's onAdClicked() callback has time to set the click-through flag
                // before deciding whether to pull the user back from Home.
                pollHandler.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing() ||
                        app.lawnchair.monetization.AdMobManager.isAdClickGraceActive() ||
                        app.lawnchair.monetization.CctHelper.isCctOpen) {
                        android.util.Log.e("ArrowPuzzleActivity", "onUserLeaveHint (delayed): Ad click detected — keeping Chrome in foreground.")
                        return@postDelayed
                    }
                    try {
                        val bringBack = Intent(this, ArrowPuzzleActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        startActivity(bringBack)
                    } catch (_: Exception) {}
                }, 250L)
            }
        }
    }

    private fun handleAppBack() {
        // Block back completely if an ad is currently showing
        if (app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) {
            android.util.Log.d("ArrowPuzzleActivity", "Ad is currently showing. Blocking back command.")
            return
        }

        // Block back if loading overlay is active (waiting for ad/navigation)
        if (::navLoadingOverlay.isInitialized && navLoadingOverlay.visibility == View.VISIBLE) {
            return
        }

        // Block back on initial splash loading
        if (isSplashActive) {
            return
        }

        // Back from Level 3: Sub-Guide Details Overlay
        if (::subGuideDetailsOverlay.isInitialized && subGuideDetailsOverlay.visibility == View.VISIBLE) {
            executeNavigationWithAd {
                closeSubGuideDetailsOverlay()
            }
            return
        }

        // Back from Level 2: Tool Details Overlay
        if (::toolDetailsOverlay.isInitialized && toolDetailsOverlay.visibility == View.VISIBLE) {
            executeNavigationWithAd {
                closeToolDetailsOverlay()
            }
            return
        }

        // Back in Question flow
        if (currentScreenIndex == 4 && currentQuestionStep > 0) {
            currentQuestionStep--
            setupQuestionnaireStep(currentQuestionStep)
            return
        }
        if (::screenCountry.isInitialized && screenCountry.visibility == View.VISIBLE) {
            showScreen(5)
            return
        }
        if (::screenAge.isInitialized && screenAge.visibility == View.VISIBLE) {
            showScreen(4)
            return
        }

        // On Home screen (or root onboarding screen), handle two-tap back press to show exit confirmation dialog
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime > 2000L) {
            lastBackPressTime = now
            try {
                CustomNoticeToast.show(this, "Press back again to exit")
            } catch (_: Exception) {
                android.widget.Toast.makeText(this, "Press back again to exit", android.widget.Toast.LENGTH_SHORT).show()
            }
        } else {
            lastBackPressTime = 0L
            showExitConfirmationDialog()
        }
    }

    private var lastBackPressTime = 0L
    private var exitDialog: Dialog? = null

    private fun showExitConfirmationDialog() {
        if (isFinishing || isDestroyed) return
        try {
            exitDialog?.dismiss()
        } catch (_: Exception) {}

        val density = resources.displayMetrics.density
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar).apply {
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            try {
                window?.setFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE,
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            } catch (_: Exception) {}
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * density).toInt(), (24 * density).toInt(), (24 * density).toInt(), (20 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = ViewGroup.LayoutParams(
                (310 * density).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            elevation = 12 * density
        }

        val iconBox = TextView(this).apply {
            text = "👋"
            textSize = 36f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        card.addView(iconBox)

        val titleView = TextView(this).apply {
            text = "Exit App"
            textSize = 19f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        card.addView(titleView)

        val messageView = TextView(this).apply {
            text = "Are you sure you want to exit?"
            textSize = 14f
            setTextColor(Color.parseColor("#64748B"))
            setTypeface(Typeface.create("sans-serif", Typeface.NORMAL))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (22 * density).toInt()
            }
        }
        card.addView(messageView)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (46 * density).toInt()
            )
        }

        val cancelBtn = TextView(this).apply {
            text = "Cancel"
            textSize = 14.5f
            setTextColor(Color.parseColor("#475569"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = (10 * density).toInt()
            }
            setOnClickListener {
                try { dialog.dismiss() } catch (_: Exception) {}
            }
        }
        btnRow.addView(cancelBtn)

        val exitBtn = TextView(this).apply {
            text = "Exit"
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            background = AppThemeColors.createPrimaryButtonGradient(12 * density)
            elevation = 3 * density
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                try { dialog.dismiss() } catch (_: Exception) {}
                triggerExitAdChainAndClose()
            }
        }
        btnRow.addView(exitBtn)

        card.addView(btnRow)

        dialog.setContentView(card)
        dialog.show()
        exitDialog = dialog
    }

    private fun triggerExitAdChainAndClose() {
        // Organic users (not marketing mode): do NOT run the exit ad chain — close immediately.
        // This only affects the exit-dialog "Exit" button (the sole caller of this method).
        if (!RemoteConfigManager.isMarketingMode(this)) {
            finishAffinity()
            return
        }
        app.lawnchair.monetization.AdMobManager.triggerExitSingleTapAdChain(
            activity = this,
            onShowLoading = {
                runOnUiThread {
                    if (::navLoadingOverlay.isInitialized) {
                        navLoadingOverlay.visibility = View.VISIBLE
                    }
                }
            },
            onHideLoading = {
                runOnUiThread {
                    if (::navLoadingOverlay.isInitialized) {
                        navLoadingOverlay.visibility = View.GONE
                    }
                }
            },
            onProceed = {
                runOnUiThread {
                    if (::navLoadingOverlay.isInitialized) {
                        navLoadingOverlay.visibility = View.GONE
                    }
                    finishAffinity()
                }
            }
        )
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        handleAppBack()
    }
}
