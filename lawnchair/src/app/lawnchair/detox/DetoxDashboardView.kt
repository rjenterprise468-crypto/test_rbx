package app.lawnchair.detox

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.android.launcher3.R

/**
 * Ultra-clean, premium light professional Detox Dashboard (Screen 0).
 * Displays 60-day challenge progress, streak counter, protected apps with live remaining time,
 * screen time analytics, mindfulness quotes, and quick edit sheet.
 */
class DetoxDashboardView(
    context: Context,
    private val onOpenAppPicker: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val contentLayout: LinearLayout
    private var quoteTitleView: TextView? = null
    private var quoteBodyView: TextView? = null
    private var pulseAnimator: ObjectAnimator? = null

    init {
        setBackgroundColor(Color.parseColor("#F8FAFC"))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

        val scrollView = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        contentLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding((18 * density).toInt(), (16 * density).toInt(), (18 * density).toInt(), (32 * density).toInt())
        }

        buildDashboard()

        scrollView.addView(contentLayout)
        addView(scrollView)
    }

    fun refreshData() {
        contentLayout.removeAllViews()
        buildDashboard()
    }

    private fun buildDashboard() {
        val currentDay = DetoxManager.getCurrentChallengeDay(context)
        val totalDays = DetoxManager.getChallengeDurationDays(context)
        val blockedPackages = DetoxManager.getBlockedPackages(context)
        val pm = context.packageManager

        // Top Header Bar
        val headerBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }

        val appIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt()).apply {
                marginEnd = (10 * density).toInt()
            }
            setImageResource(R.drawable.ic_launcher_home_comp)
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(Color.WHITE)
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
        }
        headerBar.addView(appIcon)

        val titleContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val appName = TextView(context).apply {
            text = "Zenith Detox"
            textSize = 18f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        titleContainer.addView(appName)

        val appSub = TextView(context).apply {
            text = "Digital Wellbeing & Focus Shield"
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
        }
        titleContainer.addView(appSub)
        headerBar.addView(titleContainer)

        val dayBadge = TextView(context).apply {
            text = "Day $currentDay of $totalDays"
            textSize = 11.5f
            setTextColor(Color.parseColor("#065F46"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ECFDF5"))
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), Color.parseColor("#A7F3D0"))
            }
        }
        headerBar.addView(dayBadge)
        contentLayout.addView(headerBar)

        // Hero Card: 60-Day Detox Challenge Progress
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (18 * density).toInt(), (18 * density).toInt(), (18 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            elevation = 1 * density
        }

        val heroHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }

        val heroTitle = TextView(context).apply {
            text = "60-Day Detox Challenge"
            textSize = 16f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        heroHeader.addView(heroTitle)

        val activeIndicator = TextView(context).apply {
            text = "● SHIELD ACTIVE"
            textSize = 10.5f
            setTextColor(Color.parseColor("#059669"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            letterSpacing = 0.05f
        }
        heroHeader.addView(activeIndicator)
        heroCard.addView(heroHeader)

        // Progress Bar
        val progressPercent = ((currentDay.toFloat() / totalDays.toFloat()) * 100).toInt().coerceIn(1, 100)
        val heroProgressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (7 * density).toInt()
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
            max = 100
            progress = progressPercent
            progressDrawable = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = 3.5f * density
            }
        }
        heroCard.addView(heroProgressBar)

        // Stats Row (Streak, Shielded Apps, Estimated Time Saved)
        val statsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun createStatPill(title: String, value: String): View {
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding((8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F8FAFC"))
                    cornerRadius = 12 * density
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6 * density).toInt()
                }

                val valText = TextView(context).apply {
                    text = value
                    textSize = 15f
                    setTextColor(Color.parseColor("#0F172A"))
                    setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                }
                addView(valText)

                val labelText = TextView(context).apply {
                    text = title
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#64748B"))
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                }
                addView(labelText)
            }
        }

        statsRow.addView(createStatPill("Streak", "🔥 $currentDay Days"))
        statsRow.addView(createStatPill("Protected", "🛡️ ${blockedPackages.size} Apps"))
        statsRow.addView(createStatPill("Saved Today", "⏱️ ~3.5h"))
        heroCard.addView(statsRow)

        contentLayout.addView(heroCard)

        // Daily Inspiring Mindfulness Quote Card
        val quote = DetoxManager.getRandomQuote()
        val quoteCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F0FDF4"))
                cornerRadius = 16 * density
                setStroke((1 * density).toInt(), Color.parseColor("#BBF7D0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val qHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }

        val qBadge = TextView(context).apply {
            text = "🌿 DAILY FOCUS INSPIRATION"
            textSize = 10.5f
            setTextColor(Color.parseColor("#059669"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        qHeader.addView(qBadge)

        val refreshIcon = TextView(context).apply {
            text = "↻"
            textSize = 15f
            setTextColor(Color.parseColor("#059669"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val newQ = DetoxManager.getRandomQuote()
                quoteTitleView?.text = newQ.first
                quoteBodyView?.text = "“${newQ.second}”"
            }
        }
        qHeader.addView(refreshIcon)
        quoteCard.addView(qHeader)

        quoteTitleView = TextView(context).apply {
            text = quote.first
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (2 * density).toInt()
            }
        }
        quoteCard.addView(quoteTitleView)

        quoteBodyView = TextView(context).apply {
            text = "“${quote.second}”"
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(2 * density, 1f)
        }
        quoteCard.addView(quoteBodyView)
        contentLayout.addView(quoteCard)

        // Protected Apps Section Card
        val protectedCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            elevation = 1 * density
        }

        val pHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }

        val pTitle = TextView(context).apply {
            text = "Restricted Apps (${blockedPackages.size})"
            textSize = 15.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        pHeader.addView(pTitle)

        val editBtn = TextView(context).apply {
            text = "⚙️ Manage Limits"
            textSize = 12f
            setTextColor(Color.parseColor("#059669"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ECFDF5"))
                cornerRadius = 10 * density
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                onOpenAppPicker()
            }
        }
        pHeader.addView(editBtn)
        protectedCard.addView(pHeader)

        if (blockedPackages.isEmpty()) {
            val emptyMsg = TextView(context).apply {
                text = "No apps currently restricted. Tap 'Manage Limits' above to select apps for your detox."
                textSize = 13f
                setTextColor(Color.parseColor("#94A3B8"))
                setLineSpacing(2 * density, 1f)
                setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            }
            protectedCard.addView(emptyMsg)
        } else {
            // Show up to 5 protected apps with their usage and limits
            var count = 0
            for (pkg in blockedPackages) {
                if (count >= 5) break
                count++

                val name = try {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(ai).toString()
                } catch (_: Exception) {
                    pkg
                }

                val icon = try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null }
                val limitMin = DetoxManager.getAppDailyLimitMinutes(context, pkg)
                val usedMin = DetoxManager.getTodayUsageMinutes(context, pkg)
                val isBlockedNow = DetoxManager.isAppBlocked(context, pkg)

                val appRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }

                val appIconView = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()).apply {
                        marginEnd = (10 * density).toInt()
                    }
                    clipToOutline = true
                    background = GradientDrawable().apply {
                        cornerRadius = 8 * density
                        setColor(Color.parseColor("#F1F5F9"))
                    }
                    if (icon != null) {
                        setImageDrawable(icon)
                    } else {
                        setImageResource(R.drawable.ic_lock)
                    }
                }
                appRow.addView(appIconView)

                val infoLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val nameView = TextView(context).apply {
                    text = name
                    textSize = 14f
                    setTextColor(Color.parseColor("#0F172A"))
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                infoLayout.addView(nameView)

                val limitDesc = TextView(context).apply {
                    text = if (limitMin <= 0) "Strict Detox (0m allowed)" else "$usedMin m / $limitMin m used today"
                    textSize = 11f
                    setTextColor(Color.parseColor("#64748B"))
                }
                infoLayout.addView(limitDesc)
                appRow.addView(infoLayout)

                val statusBadge = TextView(context).apply {
                    text = if (isBlockedNow) "🔒 LOCKED" else "⏱️ ACTIVE"
                    textSize = 10.5f
                    setTextColor(if (isBlockedNow) Color.parseColor("#991B1B") else Color.parseColor("#065F46"))
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                    setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
                    background = GradientDrawable().apply {
                        setColor(if (isBlockedNow) Color.parseColor("#FEE2E2") else Color.parseColor("#DCFCE7"))
                        cornerRadius = 8 * density
                    }
                }
                appRow.addView(statusBadge)

                protectedCard.addView(appRow)
            }

            if (blockedPackages.size > 5) {
                val moreCount = blockedPackages.size - 5
                val moreText = TextView(context).apply {
                    text = "+ $moreCount more apps restricted under 60-day challenge"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#059669"))
                    setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                    setPadding(0, (8 * density).toInt(), 0, 0)
                    isClickable = true
                    setOnClickListener { onOpenAppPicker() }
                }
                protectedCard.addView(moreText)
            }
        }
        contentLayout.addView(protectedCard)

        // 1-Minute Reset / Mindfulness Card
        val resetCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 18 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val pulseCircle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E0F2FE"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#0284C7"))
            }
        }
        resetCard.addView(pulseCircle)

        val resetTextLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val resetTitle = TextView(context).apply {
            text = "Take a 1-Minute Mindful Reset"
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        }
        resetTextLayout.addView(resetTitle)

        val resetSub = TextView(context).apply {
            text = "Breathe in for 4s, hold for 4s, exhale for 4s."
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
        }
        resetTextLayout.addView(resetSub)
        resetCard.addView(resetTextLayout)
        contentLayout.addView(resetCard)

        // Privacy Policy & Support Footer
        val footer = TextView(context).apply {
            text = "Zenith Detox v14.0 • Privacy Policy & Terms"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, (12 * density).toInt(), 0, (8 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showPrivacyDialog()
            }
        }
        contentLayout.addView(footer)
    }

    private fun showPrivacyDialog() {
        val density = resources.displayMetrics.density
        val dialogView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * density).toInt(), (20 * density).toInt(), (22 * density).toInt(), (20 * density).toInt())
            setBackgroundColor(Color.WHITE)
        }

        val title = TextView(context).apply {
            text = "Zenith Detox"
            textSize = 19f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        dialogView.addView(title)

        val sub = TextView(context).apply {
            text = "Digital Detox & Screen Time Blocker\nVersion 14.0 • Focus & Wellbeing"
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, (4 * density).toInt(), 0, (16 * density).toInt())
        }
        dialogView.addView(sub)

        val privacyBtn = TextView(context).apply {
            text = "🛡️ View Privacy Policy"
            textSize = 14.5f
            setTextColor(Color.parseColor("#059669"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
            isClickable = true
            setOnClickListener {
                try {
                    val url = app.lawnchair.config.RemoteConfigManager.getPrivacyPolicyUrl(context)
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {}
            }
        }
        dialogView.addView(privacyBtn)

        AlertDialog.Builder(context)
            .setView(dialogView)
            .setPositiveButton("Close", null)
            .show()
    }
}
