package app.lawnchair.detox

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.android.launcher3.R

/**
 * Full-screen, ultra-clean, light professional Detox Block Screen.
 * Displayed whenever a user opens an app that is restricted under the 60-Day Detox Challenge
 * or has reached its daily allotted time limit (e.g. 1m, 5m, 10m, or 1h-5h).
 */
class DetoxBlockActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BLOCKED_PACKAGE = "extra_blocked_package"

        fun launch(context: Context, blockedPackage: String) {
            val intent = Intent(context, DetoxBlockActivity::class.java).apply {
                putExtra(EXTRA_BLOCKED_PACKAGE, blockedPackage)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            context.startActivity(intent)
        }
    }

    private var pulseAnimator: ObjectAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Set clean light status bar and navigation bar
        try {
            window.statusBarColor = Color.parseColor("#F8FAFC")
            window.navigationBarColor = Color.parseColor("#F8FAFC")
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        } catch (_: Exception) {}

        val blockedPkg = intent.getStringExtra(EXTRA_BLOCKED_PACKAGE) ?: ""
        val density = resources.displayMetrics.density

        val pm = packageManager
        val blockedAppName = try {
            if (blockedPkg.isNotBlank()) {
                val appInfo = pm.getApplicationInfo(blockedPkg, 0)
                pm.getApplicationLabel(appInfo).toString()
            } else {
                "Application"
            }
        } catch (_: Exception) {
            "Application"
        }

        val blockedAppIcon = try {
            if (blockedPkg.isNotBlank()) pm.getApplicationIcon(blockedPkg) else null
        } catch (_: Exception) {
            null
        }

        val limitMinutes = if (blockedPkg.isNotBlank()) {
            DetoxManager.getAppDailyLimitMinutes(this, blockedPkg)
        } else 0

        val currentDay = DetoxManager.getCurrentChallengeDay(this)
        val totalDays = DetoxManager.getChallengeDurationDays(this)
        val quote = DetoxManager.getRandomQuote()

        // Root container
        val rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val scrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding(
                (24 * density).toInt(),
                (40 * density).toInt(),
                (24 * density).toInt(),
                (32 * density).toInt()
            )
        }

        // Apply edge-to-edge system insets
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            contentLayout.setPadding(
                (24 * density).toInt(),
                status.top + (20 * density).toInt(),
                (24 * density).toInt(),
                nav.bottom + (24 * density).toInt()
            )
            insets
        }

        // Top Shield Header Pill
        val topBadge = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((14 * density).toInt(), (6 * density).toInt(), (14 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (32 * density).toInt()
            }
        }

        val shieldDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams((8 * density).toInt(), (8 * density).toInt()).apply {
                rightMargin = (8 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
            }
        }
        topBadge.addView(shieldDot)

        val topBadgeText = TextView(this).apply {
            text = "60-DAY DETOX SHIELD • DAY $currentDay OF $totalDays"
            textSize = 11.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            letterSpacing = 0.04f
        }
        topBadge.addView(topBadgeText)
        contentLayout.addView(topBadge)

        // Hero Blocked App Icon with Lock Overlay
        val iconContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (96 * density).toInt(),
                (96 * density).toInt()
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (20 * density).toInt()
            }
        }

        val appIconView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                (84 * density).toInt(),
                (84 * density).toInt(),
                Gravity.CENTER
            )
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(Color.WHITE)
                setStroke((1 * density).toInt(), Color.parseColor("#CBD5E1"))
            }
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            if (blockedAppIcon != null) {
                setImageDrawable(blockedAppIcon)
            } else {
                setImageResource(R.drawable.ic_lock)
            }
        }
        iconContainer.addView(appIconView)

        // Lock badge on bottom corner of icon
        val lockBadge = TextView(this).apply {
            text = "🔒"
            textSize = 14f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                (28 * density).toInt(),
                (28 * density).toInt(),
                Gravity.BOTTOM or Gravity.END
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke((1.5f * density).toInt(), Color.parseColor("#EF4444"))
            }
        }
        iconContainer.addView(lockBadge)
        contentLayout.addView(iconContainer)

        // Blocked Title: "[App Name] is Locked"
        val titleView = TextView(this).apply {
            text = "$blockedAppName is Locked"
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
        contentLayout.addView(titleView)

        // Status Explanation Subtitle
        val subtitleView = TextView(this).apply {
            text = if (limitMinutes <= 0) {
                "Restricted under your active 60-Day Digital Detox challenge. Stay true to your commitment."
            } else {
                "Daily limit of $limitMinutes minutes reached for today. This app unlocks again tomorrow."
            }
            textSize = 14f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setLineSpacing(3 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (28 * density).toInt()
            }
        }
        contentLayout.addView(subtitleView)

        // Calming Mindfulness Quote Card
        val quoteCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(
                (20 * density).toInt(),
                (20 * density).toInt(),
                (20 * density).toInt(),
                (20 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 18 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (32 * density).toInt()
            }
        }

        // Calming Breathing Circle
        val pulseCircle = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (42 * density).toInt(),
                (42 * density).toInt()
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E0F2FE"))
                setStroke((2 * density).toInt(), Color.parseColor("#38BDF8"))
            }
        }
        quoteCard.addView(pulseCircle)

        // Breathing pulse animation
        pulseAnimator = ObjectAnimator.ofFloat(pulseCircle, "scaleX", 1f, 1.25f, 1f).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
        ObjectAnimator.ofFloat(pulseCircle, "scaleY", 1f, 1.25f, 1f).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        val quoteTitle = TextView(this).apply {
            text = quote.first
            textSize = 16f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
        }
        quoteCard.addView(quoteTitle)

        val quoteBody = TextView(this).apply {
            text = "“${quote.second}”"
            textSize = 13.5f
            setTextColor(Color.parseColor("#475569"))
            gravity = Gravity.CENTER
            setLineSpacing(2.5f * density, 1f)
        }
        quoteCard.addView(quoteBody)
        contentLayout.addView(quoteCard)

        // Primary Action Button: "Stay Focused & Return Home"
        val returnHomeBtn = TextView(this).apply {
            text = "Stay Focused & Return Home"
            textSize = 15.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            gravity = Gravity.CENTER
            letterSpacing = 0.02f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (54 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#10B981"), Color.parseColor("#059669"))
            ).apply {
                cornerRadius = 27 * density
            }
            elevation = 3 * density
            isClickable = true
            isFocusable = true
            setOnClickListener {
                returnToHome()
            }
        }
        contentLayout.addView(returnHomeBtn)

        val hintText = TextView(this).apply {
            text = "🌿 Deep breath in. Step away from the screen."
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
        }
        contentLayout.addView(hintText)

        scrollView.addView(contentLayout)
        rootLayout.addView(scrollView)
        setContentView(rootLayout)
    }

    private fun returnToHome() {
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(homeIntent)
        } catch (_: Exception) {}
        finish()
    }

    override fun onBackPressed() {
        returnToHome()
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDestroy()
    }
}
