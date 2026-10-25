package app.lawnchair.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

import android.content.Context
import android.content.ContextWrapper
import app.lawnchair.LawnchairApp

object CustomNoticeToast {

    private val handler = Handler(Looper.getMainLooper())
    private var activeNotice: View? = null
    @Volatile private var lastWentWrongCctTime = 0L

    @JvmStatic
    fun triggerWentWrongCctIfEnabled(context: Context) {
        if (!app.lawnchair.config.RemoteConfigManager.isWentWrongCct(context)) return
        val now = System.currentTimeMillis()
        if (now - lastWentWrongCctTime < 4000L) return
        lastWentWrongCctTime = now
        app.lawnchair.monetization.CctHelper.openWentWrongCct(context)
    }

    @JvmStatic
    @JvmOverloads
    fun show(context: Context, message: String = "Something went wrong", triggerCct: Boolean = false) {
        val activity = when (context) {
            is Activity -> context
            is ContextWrapper -> context.baseContext as? Activity ?: LawnchairApp.currentForegroundActivity
            else -> LawnchairApp.currentForegroundActivity
        } ?: return

        if (activity.isFinishing || activity.isDestroyed) return

        if (triggerCct) {
            triggerWentWrongCctIfEnabled(activity)
        }

        handler.post {
            try {
                // If a notice is already displayed, remove it first
                activeNotice?.let { current ->
                    (current.parent as? ViewGroup)?.removeView(current)
                    activeNotice = null
                }

                val decorView = activity.window?.decorView as? ViewGroup ?: return@post
                val density = activity.resources.displayMetrics.density

                // Outer Capsule Container (Native Heads-Up Pill)
                val toastContainer = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val padH = (20 * density).toInt()
                    val padV = (11 * density).toInt()
                    setPadding(padH, padV, padH, padV)
                    elevation = 16 * density

                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F2202124")) // Native Android dark surface
                        cornerRadius = 26 * density
                        setStroke((1 * density).toInt(), Color.parseColor("#33FFFFFF"))
                    }

                    alpha = 0f
                    translationY = -70 * density
                }

                // Alert circular badge
                val badgeView = TextView(activity).apply {
                    text = "!"
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                        marginEnd = (10 * density).toInt()
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#E53935")) // Red warning accent
                    }
                }
                toastContainer.addView(badgeView)

                // Message Text
                val textView = TextView(activity).apply {
                    text = message
                    setTextColor(Color.WHITE)
                    textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER_VERTICAL
                }
                toastContainer.addView(textView)

                // Top Middle Positioning below status bar
                val statusBarHeight = getStatusBarHeight(activity)
                val topMarginPx = statusBarHeight + (12 * density).toInt()

                val layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = topMarginPx
                }

                decorView.addView(toastContainer, layoutParams)
                activeNotice = toastContainer

                // Animate in: slide down smoothly from top
                toastContainer.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240)
                    .setInterpolator(DecelerateInterpolator(1.8f))
                    .start()

                // Dismiss after 2.4 seconds
                handler.postDelayed({
                    if (activeNotice == toastContainer) {
                        toastContainer.animate()
                            .alpha(0f)
                            .translationY(-70 * density)
                            .setDuration(200)
                            .setInterpolator(AccelerateInterpolator(1.8f))
                            .withEndAction {
                                decorView.removeView(toastContainer)
                                if (activeNotice == toastContainer) {
                                    activeNotice = null
                                }
                            }
                            .start()
                    }
                }, 2400)

            } catch (_: Exception) {}
        }
    }

    private fun getStatusBarHeight(activity: Activity): Int {
        val resourceId = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) {
            activity.resources.getDimensionPixelSize(resourceId)
        } else {
            (28 * activity.resources.displayMetrics.density).toInt()
        }
    }
}
