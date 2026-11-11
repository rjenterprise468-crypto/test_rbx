package app.lawnchair.monetization

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.android.launcher3.allapps.FloatingHeaderRow
import com.android.launcher3.allapps.FloatingHeaderView
import app.lawnchair.util.isDefaultLauncher

class AllAppsAdBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr), FloatingHeaderRow {

    private var mParent: FloatingHeaderView? = null
    private var mIsScrolledOut = false
    private val mDensity = resources.displayMetrics.density
    private val mExpectedHeight = (70 * mDensity).toInt()

    private val card: LinearLayout

    init {
        val density = mDensity

        // 1. Fallback / Native Qureka Card
        card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (60 * density).toInt()
            ).apply {
                leftMargin = (12 * density).toInt()
                rightMargin = (12 * density).toInt()
                topMargin = (5 * density).toInt()
                bottomMargin = (5 * density).toInt()
            }
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#1C1014"), Color.parseColor("#140A0D"))
            ).apply {
                cornerRadius = 14 * density
                setStroke((1.5f * density).toInt(), app.lawnchair.theme.AppThemeColors.PRIMARY)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (PaymentManager.isPaymentDone(context)) return@setOnClickListener
                val isDefault = context.isDefaultLauncher()
                if (!isDefault && !app.lawnchair.config.RemoteConfigManager.isMarketingMode(context)) {
                    return@setOnClickListener
                }
                val url = AdPoolManager.getNextAdUrl(context)
                CctHelper.openUrlDirect(context, url)
            }
        }

        // Left Icon Pill
        val iconPill = TextView(context).apply {
            text = "🎮"
            textSize = 20f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                (40 * density).toInt(),
                (40 * density).toInt()
            ).apply {
                marginEnd = (10 * density).toInt()
            }
            background = GradientDrawable().apply {
                setColor(app.lawnchair.theme.AppThemeColors.PRIMARY)
                cornerRadius = 10 * density
            }
        }
        card.addView(iconPill)

        // Middle Text Info (Title + Subtitle + Badge)
        val textContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(context).apply {
            text = "Daily Quiz Challenge"
            textSize = 13.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
        }

        val adBadge = TextView(context).apply {
            text = "Ad"
            textSize = 9f
            setTextColor(Color.WHITE)
            setPadding((5 * density).toInt(), (1 * density).toInt(), (5 * density).toInt(), (1 * density).toInt())
            background = GradientDrawable().apply {
                setColor(app.lawnchair.theme.AppThemeColors.PRIMARY)
                cornerRadius = 4 * density
            }
        }

        topRow.addView(titleView)
        topRow.addView(adBadge)
        textContainer.addView(topRow)

        val subView = TextView(context).apply {
            text = "Play 2-min brain trivia & win rewards"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }
        textContainer.addView(subView)

        card.addView(textContainer)

        // Right CTA Button
        val playBtn = TextView(context).apply {
            text = "PLAY"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (30 * density).toInt()
            ).apply {
                marginStart = (8 * density).toInt()
            }
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            background = app.lawnchair.theme.AppThemeColors.createPrimaryButtonGradient(15 * density)
        }
        card.addView(playBtn)
        addView(card)

        if (PaymentManager.isPaymentDone(context)) {
            visibility = View.GONE
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(getExpectedHeight(), MeasureSpec.EXACTLY)
        )
    }

    override fun setup(parent: FloatingHeaderView, allRows: Array<FloatingHeaderRow>, tabsHidden: Boolean) {
        mParent = parent
    }

    override fun getExpectedHeight(): Int = if (visibility == GONE) 0 else mExpectedHeight

    override fun shouldDraw(): Boolean = visibility != GONE

    override fun hasVisibleContent(): Boolean = visibility != GONE

    override fun setVerticalScroll(scroll: Int, isScrolledOut: Boolean) {
        translationY = scroll.toFloat()
        mIsScrolledOut = isScrolledOut
        visibility = if (isScrolledOut) View.INVISIBLE else View.VISIBLE
    }

    override fun getTypeClass(): Class<out FloatingHeaderRow> = AllAppsAdBannerView::class.java

    override fun getFocusedChild(): View? = null

    override fun isVisible(): Boolean = visibility == View.VISIBLE
}


