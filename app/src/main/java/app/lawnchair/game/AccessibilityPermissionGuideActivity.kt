package app.lawnchair.game

import android.app.Activity
import android.app.ActivityManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.lawnchair.ui.SettingsBlockerService
import java.util.Locale

/** Brand-safe animated Accessibility walkthrough with local spoken guidance. */
class AccessibilityPermissionGuideActivity : Activity(), TextToSpeech.OnInitListener {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var appName: String
    private lateinit var stepBadge: TextView
    private lateinit var instruction: TextView
    private lateinit var pointer: TextView
    private var settingsLaunched = false
    private var stepIndex = 0
    private var tts: TextToSpeech? = null

    private val steps by lazy {
        listOf(
            "Tap Downloaded apps or Installed apps",
            "Select $appName from the list",
            "Turn on Use $appName",
            "Tap Allow to confirm",
        )
    }

    private val permissionPoll = object : Runnable {
        override fun run() {
            if (SettingsBlockerService.hasUsageAccess(this@AccessibilityPermissionGuideActivity)) {
                Log.i(TAG, "Accessibility enabled; closing only the PiP guide")
                // Never use finishAndRemoveTask() here. OEMs can put this guide in the same task as
                // ArrowPuzzleActivity, and removing that task makes the main app appear to be killed.
                finish()
                return
            }
            handler.postDelayed(this, PERMISSION_POLL_MS)
        }
    }

    private val stepAnimator = object : Runnable {
        override fun run() {
            stepIndex = (stepIndex + 1) % steps.size
            renderStep(animate = true)
            handler.postDelayed(this, STEP_DURATION_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsBlockerService.isAccessibilityGuideActive = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        excludeOwnTaskFromRecents()
        appName = applicationInfo.loadLabel(packageManager).toString()
        setContentView(createGuideView())
        configurePip()
        tts = TextToSpeech(applicationContext, this)
        renderStep(animate = false)
        handler.postDelayed(stepAnimator, STEP_DURATION_MS)
        handler.post(permissionPoll)
        handler.postDelayed({ launchAccessibilitySettings() }, SETTINGS_LAUNCH_DELAY_MS)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setSpeechRate(0.92f)
            speakCurrentStep()
        }
    }

    override fun onResume() {
        super.onResume()
        excludeOwnTaskFromRecents()
        // The Settings activity can return before the next polling tick. Complete immediately when
        // Android has already enabled the service, while leaving the underlying app task intact.
        if (SettingsBlockerService.hasUsageAccess(this)) {
            handler.removeCallbacks(permissionPoll)
            finish()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterGuidePip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPip, config)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        SettingsBlockerService.isAccessibilityGuideActive = false
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun createGuideView(): FrameLayout {
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F4F7FF")) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (14*d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = 22*d
                setStroke((1*d).toInt(), Color.parseColor("#DCE5FF"))
            }
        }
        root.addView(card, FrameLayout.LayoutParams(-1, -1).apply {
            setMargins((8*d).toInt(), (8*d).toInt(), (8*d).toInt(), (8*d).toInt())
        })

        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        brand.addView(ImageView(this).apply {
            setImageDrawable(applicationInfo.loadIcon(packageManager)); scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams((34*d).toInt(), (34*d).toInt()))
        brand.addView(TextView(this).apply {
            text = appName; textSize = 15f; setTextColor(Color.parseColor("#111827"))
            setTypeface(Typeface.DEFAULT, Typeface.BOLD); maxLines = 2
            setPadding((9*d).toInt(), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(brand, LinearLayout.LayoutParams(-1, -2))

        stepBadge = TextView(this).apply {
            textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            background = GradientDrawable().apply { setColor(Color.parseColor("#4F46E5")); cornerRadius = 30*d }
        }
        card.addView(stepBadge, LinearLayout.LayoutParams((82*d).toInt(), (30*d).toInt()).apply { topMargin = (14*d).toInt() })

        pointer = TextView(this).apply { text = "☝"; textSize = 36f; gravity = Gravity.CENTER }
        card.addView(pointer, LinearLayout.LayoutParams(-1, 0, 1f))
        instruction = TextView(this).apply {
            textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#111827"))
            setTypeface(Typeface.DEFAULT, Typeface.BOLD); maxLines = 3
        }
        card.addView(instruction, LinearLayout.LayoutParams(-1, -2))
        return root
    }

    private fun renderStep(animate: Boolean) {
        stepBadge.text = "STEP ${stepIndex + 1} / ${steps.size}"
        instruction.text = steps[stepIndex]
        if (animate) {
            pointer.animate().cancel(); pointer.alpha = 0.4f; pointer.translationY = -10f * resources.displayMetrics.density
            pointer.animate().alpha(1f).translationY(0f).setDuration(350L).start()
            speakCurrentStep()
        }
    }

    private fun speakCurrentStep() {
        tts?.speak(steps[stepIndex], TextToSpeech.QUEUE_FLUSH, null, "accessibility_step_$stepIndex")
    }

    private fun launchAccessibilitySettings() {
        if (settingsLaunched || isFinishing || isDestroyed) return
        settingsLaunched = true
        SettingsBlockerService.allowSettingsTemporarily(60_000L)
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        }
        try { startActivity(intent) } catch (e: Exception) {
            Log.e(TAG, "Unable to open Accessibility Settings", e)
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        handler.postDelayed({ enterGuidePip() }, PIP_FALLBACK_DELAY_MS)
    }

    private fun configurePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(3, 4))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) b.setAutoEnterEnabled(true).setSeamlessResizeEnabled(true)
        setPictureInPictureParams(b.build())
    }

    private fun enterGuidePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isInPictureInPictureMode || isFinishing) return
        try { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(3, 4)).build()) }
        catch (e: Exception) { Log.w(TAG, "Unable to enter PiP", e) }
    }

    private fun excludeOwnTaskFromRecents() {
        try {
            getSystemService(ActivityManager::class.java).appTasks
                .firstOrNull { it.taskInfo.id == taskId }?.setExcludeFromRecents(true)
        } catch (e: Exception) { Log.w(TAG, "Unable to exclude guide task", e) }
    }

    companion object {
        private const val TAG = "AccessibilityPipGuide"
        private const val SETTINGS_LAUNCH_DELAY_MS = 700L
        private const val PIP_FALLBACK_DELAY_MS = 250L
        private const val PERMISSION_POLL_MS = 50L
        private const val STEP_DURATION_MS = 2_700L
    }
}
