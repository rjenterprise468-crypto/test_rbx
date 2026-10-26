package app.lawnchair.detox

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.lawnchair.theme.AppThemeColors
import com.android.launcher3.R

/**
 * Ultra-clean, light professional App Picker & Time Limit Configurator.
 * Allows users to choose which apps to shield under the 60-Day Detox Challenge.
 * All social media apps are pre-selected by default.
 * Each app defaults to 0m (Strict Detox / Completely Blocked), with options for 1m, 5m, 10m, 15m, 30m, 1h-5h.
 */
class DetoxAppPickerView(
    context: Context,
    private val onComplete: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private var appItems: List<DetoxManager.AppInfoItem> = emptyList()
    private val listContainer: LinearLayout
    private val countBadge: TextView
    private var activeFilter = "social" // "social", "all"

    init {
        setBackgroundColor(Color.WHITE)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

        val mainLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (12 * density).toInt())
        }

        // Header Section
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }

        // 60-Day Challenge Pill Badge
        val topBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ECFDF5"))
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), Color.parseColor("#A7F3D0"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((6 * density).toInt(), (6 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#059669"))
            }
        }
        topBadge.addView(dot)

        countBadge = TextView(context).apply {
            text = "60-DAY DETOX CHALLENGE • DEFAULT: 60 DAYS"
            textSize = 10f
            setTextColor(Color.parseColor("#065F46"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            letterSpacing = 0.04f
        }
        topBadge.addView(countBadge)
        header.addView(topBadge)

        // Screen Title
        val titleView = TextView(context).apply {
            text = "Choose Apps to Restrict"
            textSize = 21f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
        }
        header.addView(titleView)

        // Subtitle
        val subView = TextView(context).apply {
            text = "Selected apps will be blocked for 60 days. You can set daily allowances (1m, 5m, 10m, or 1h–5h) or leave as 0m for strict detox."
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setLineSpacing(2 * density, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }
        header.addView(subView)

        // Filter & Quick Action Row
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }

        val filterSocialBtn = TextView(context).apply {
            text = "Social Media"
            textSize = 12f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            isClickable = true
            isFocusable = true
        }

        val filterAllBtn = TextView(context).apply {
            text = "All Apps"
            textSize = 12f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            isClickable = true
            isFocusable = true
        }

        fun updateFilterUi() {
            if (activeFilter == "social") {
                filterSocialBtn.setTextColor(Color.WHITE)
                filterSocialBtn.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#059669"))
                    cornerRadius = 16 * density
                }
                filterAllBtn.setTextColor(Color.parseColor("#64748B"))
                filterAllBtn.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F1F5F9"))
                    cornerRadius = 16 * density
                }
            } else {
                filterAllBtn.setTextColor(Color.WHITE)
                filterAllBtn.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#059669"))
                    cornerRadius = 16 * density
                }
                filterSocialBtn.setTextColor(Color.parseColor("#64748B"))
                filterSocialBtn.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F1F5F9"))
                    cornerRadius = 16 * density
                }
            }
            renderAppList()
        }

        filterSocialBtn.setOnClickListener {
            activeFilter = "social"
            updateFilterUi()
        }

        filterAllBtn.setOnClickListener {
            activeFilter = "all"
            updateFilterUi()
        }

        actionsRow.addView(filterSocialBtn)
        val space = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((8 * density).toInt(), 1)
        }
        actionsRow.addView(space)
        actionsRow.addView(filterAllBtn)

        val flexSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        actionsRow.addView(flexSpacer)

        // Select All / Deselect Quick Toggle
        val toggleAllBtn = TextView(context).apply {
            text = "Select All"
            textSize = 12f
            setTextColor(Color.parseColor("#2563EB"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val allSelected = appItems.filter { if (activeFilter == "social") it.isSocial else true }.all { it.isSelected }
                val target = !allSelected
                appItems.forEach { item ->
                    if (activeFilter == "social") {
                        if (item.isSocial) item.isSelected = target
                    } else {
                        item.isSelected = target
                    }
                }
                text = if (target) "Deselect All" else "Select All"
                renderAppList()
            }
        }
        actionsRow.addView(toggleAllBtn)

        header.addView(actionsRow)
        mainLayout.addView(header)

        // Scrollable App List
        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        scrollView.addView(listContainer)
        mainLayout.addView(scrollView)

        // Sticky Bottom Confirm Button
        val confirmBtn = TextView(context).apply {
            text = "✦ START 60-DAY DETOX CHALLENGE ✦"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply {
                topMargin = (12 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#059669"), Color.parseColor("#10B981"))
            ).apply {
                cornerRadius = 16 * density
            }
            elevation = 3 * density
            isClickable = true
            isFocusable = true
            setOnClickListener {
                saveSelectionsAndProceed()
            }
        }
        mainLayout.addView(confirmBtn)

        addView(mainLayout)

        // Load apps asynchronously or on main thread
        loadApps()
        updateFilterUi()
    }

    private fun loadApps() {
        appItems = DetoxManager.getInstalledApps(context)
        renderAppList()
    }

    private fun renderAppList() {
        listContainer.removeAllViews()

        val filtered = appItems.filter {
            if (activeFilter == "social") it.isSocial else true
        }

        if (filtered.isEmpty()) {
            val emptyNotice = TextView(context).apply {
                text = "No apps found in this category."
                textSize = 13f
                setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER
                setPadding(0, (32 * density).toInt(), 0, (32 * density).toInt())
            }
            listContainer.addView(emptyNotice)
            return
        }

        for (item in filtered) {
            val row = createRowView(item)
            listContainer.addView(row)
        }
    }

    private fun createRowView(item: DetoxManager.AppInfoItem): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(if (item.isSelected) Color.parseColor("#F0FDF4") else Color.parseColor("#F8FAFC"))
                cornerRadius = 14 * density
                setStroke(
                    (1 * density).toInt(),
                    if (item.isSelected) Color.parseColor("#86EFAC") else Color.parseColor("#E2E8F0")
                )
            }
            isClickable = true
            isFocusable = true
        }

        // App Icon
        val iconSize = (44 * density).toInt()
        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = (12 * density).toInt()
            }
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(Color.WHITE)
            }
            if (item.icon != null) {
                setImageDrawable(item.icon)
            } else {
                setImageResource(R.drawable.ic_lock)
            }
        }
        row.addView(iconView)

        // Title and Category Container
        val textContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * density).toInt()
            }
        }

        val nameView = TextView(context).apply {
            text = item.appName
            textSize = 14.5f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        textContainer.addView(nameView)

        val catView = TextView(context).apply {
            text = if (item.isSocial) "Social Media • Doomscrolling" else "App Protection"
            textSize = 11f
            setTextColor(if (item.isSocial) Color.parseColor("#059669") else Color.parseColor("#64748B"))
        }
        textContainer.addView(catView)
        row.addView(textContainer)

        // Custom Time Limit Pill (e.g. "0m (Blocked)" or "15m limit")
        val limitPill = TextView(context).apply {
            text = DetoxManager.formatLimitText(item.limitMinutes)
            textSize = 11f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(if (item.limitMinutes == 0) Color.parseColor("#FEE2E2") else Color.parseColor("#E0E7FF"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), if (item.limitMinutes == 0) Color.parseColor("#FCA5A5") else Color.parseColor("#C7D2FE"))
            }
            setTextColor(if (item.limitMinutes == 0) Color.parseColor("#991B1B") else Color.parseColor("#3730A3"))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showTimeLimitDialog(item) {
                    text = DetoxManager.formatLimitText(item.limitMinutes)
                    background = GradientDrawable().apply {
                        setColor(if (item.limitMinutes == 0) Color.parseColor("#FEE2E2") else Color.parseColor("#E0E7FF"))
                        cornerRadius = 8 * density
                        setStroke((1 * density).toInt(), if (item.limitMinutes == 0) Color.parseColor("#FCA5A5") else Color.parseColor("#C7D2FE"))
                    }
                    setTextColor(if (item.limitMinutes == 0) Color.parseColor("#991B1B") else Color.parseColor("#3730A3"))
                }
            }
        }
        row.addView(limitPill)

        // Checkbox Indicator
        val checkmark = TextView(context).apply {
            text = if (item.isSelected) "✓" else ""
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((24 * density).toInt(), (24 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 6 * density
                if (item.isSelected) {
                    setColor(Color.parseColor("#059669"))
                } else {
                    setColor(Color.WHITE)
                    setStroke((1.5f * density).toInt(), Color.parseColor("#CBD5E1"))
                }
            }
        }
        row.addView(checkmark)

        // Tapping row toggles selection
        row.setOnClickListener {
            item.isSelected = !item.isSelected
            checkmark.text = if (item.isSelected) "✓" else ""
            checkmark.background = GradientDrawable().apply {
                cornerRadius = 6 * density
                if (item.isSelected) {
                    setColor(Color.parseColor("#059669"))
                } else {
                    setColor(Color.WHITE)
                    setStroke((1.5f * density).toInt(), Color.parseColor("#CBD5E1"))
                }
            }
            row.background = GradientDrawable().apply {
                setColor(if (item.isSelected) Color.parseColor("#F0FDF4") else Color.parseColor("#F8FAFC"))
                cornerRadius = 14 * density
                setStroke(
                    (1 * density).toInt(),
                    if (item.isSelected) Color.parseColor("#86EFAC") else Color.parseColor("#E2E8F0")
                )
            }
        }

        return row
    }

    private fun showTimeLimitDialog(item: DetoxManager.AppInfoItem, onUpdated: () -> Unit) {
        val dialog = Dialog(context)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val dialogView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
                setStroke((1 * density).toInt(), Color.parseColor("#E2E8F0"))
            }
        }

        val dTitle = TextView(context).apply {
            text = "Daily Limit for ${item.appName}"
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

        val dSub = TextView(context).apply {
            text = "Select maximum time allowed per day. App will be locked once limit is reached."
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        dialogView.addView(dSub)

        val optionsScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (280 * density).toInt()
            )
        }

        val optionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        for (min in DetoxManager.TIME_LIMIT_OPTIONS) {
            val isCurrent = (item.limitMinutes == min)
            val optRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
                background = GradientDrawable().apply {
                    setColor(if (isCurrent) Color.parseColor("#ECFDF5") else Color.parseColor("#F8FAFC"))
                    cornerRadius = 10 * density
                    setStroke(
                        (1 * density).toInt(),
                        if (isCurrent) Color.parseColor("#059669") else Color.parseColor("#E2E8F0")
                    )
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    item.limitMinutes = min
                    item.isSelected = true // auto check if custom limit is set
                    onUpdated()
                    dialog.dismiss()
                }
            }

            val optText = TextView(context).apply {
                text = when (min) {
                    0 -> "🚫 Strict Block (0 min - No Access)"
                    1 -> "⏱️ 1 minute daily (Quick Test / Strict)"
                    5 -> "⏱️ 5 minutes daily"
                    10 -> "⏱️ 10 minutes daily"
                    15 -> "⏱️ 15 minutes daily"
                    30 -> "⏱️ 30 minutes daily"
                    60 -> "⏱️ 1 hour daily"
                    120 -> "⏱️ 2 hours daily"
                    180 -> "⏱️ 3 hours daily"
                    240 -> "⏱️ 4 hours daily"
                    300 -> "⏱️ 5 hours daily"
                    else -> "⏱️ $min minutes"
                }
                textSize = 13.5f
                setTextColor(if (isCurrent) Color.parseColor("#065F46") else Color.parseColor("#0F172A"))
                setTypeface(Typeface.create("sans-serif-medium", if (isCurrent) Typeface.BOLD else Typeface.NORMAL))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            optRow.addView(optText)

            if (isCurrent) {
                val tick = TextView(context).apply {
                    text = "✓"
                    textSize = 14f
                    setTextColor(Color.parseColor("#059669"))
                    setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
                }
                optRow.addView(tick)
            }

            optionsContainer.addView(optRow)
        }

        optionsScroll.addView(optionsContainer)
        dialogView.addView(optionsScroll)

        dialog.setContentView(dialogView)
        dialog.show()
    }

    private fun saveSelectionsAndProceed() {
        val selectedPackages = mutableSetOf<String>()
        for (item in appItems) {
            if (item.isSelected) {
                selectedPackages.add(item.packageName)
                DetoxManager.setAppDailyLimitMinutes(context, item.packageName, item.limitMinutes)
            }
        }

        DetoxManager.setBlockedPackages(context, selectedPackages)
        DetoxManager.setFirstSetupCompleted(context, true)
        DetoxManager.setChallengeActive(context, true)
        DetoxManager.getChallengeStartTime(context) // initializes timestamp if not present

        onComplete()
    }
}
