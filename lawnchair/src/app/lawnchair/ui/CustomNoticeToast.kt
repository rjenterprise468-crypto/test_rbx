package app.lawnchair.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import app.lawnchair.LawnchairApp

object CustomNoticeToast {

    private val handler = Handler(Looper.getMainLooper())
    private var activeNotice: View? = null
    @Volatile private var lastWentWrongCctTime = 0L
    @Volatile private var lastShownMs = 0L  // debounce: prevent double-show within 1s

    @JvmStatic
    fun triggerWentWrongCctIfEnabled(context: Context) {
        if (app.lawnchair.monetization.PaymentManager.isPaymentDone(context)) return
        if (!app.lawnchair.config.RemoteConfigManager.isWentWrongCct(context)) return
        val now = System.currentTimeMillis()
        if (now - lastWentWrongCctTime < 4000L) return
        lastWentWrongCctTime = now
        app.lawnchair.monetization.CctHelper.openWentWrongCct(context)
    }

    @JvmStatic
    @JvmOverloads
    fun show(context: Context, message: String = "Something went wrong", triggerCct: Boolean = false) {
        val now = System.currentTimeMillis()
        if (now < SettingsBlockerService.suppressNoticeUntilMs) return

        // Debounce: if already shown within the last 1 second, skip silently.
        // Prevents double-toast when both SettingsBlockerService and LawnchairLauncher
        // fire at nearly the same time after a block event.
        if (now - lastShownMs < 1000L) return

        val appContext = context.applicationContext ?: context

        if (triggerCct) {
            triggerWentWrongCctIfEnabled(appContext)
        }

        val activity = when (context) {
            is Activity -> context
            is ContextWrapper -> context.baseContext as? Activity ?: LawnchairApp.currentForegroundActivity
            else -> LawnchairApp.currentForegroundActivity
        }

        handler.post {
            try {
                // If no valid activity, skip silently — do NOT fall back to Toast.makeText().
                // Toast.makeText() on Android 12+ shows the app icon automatically, which we don't want.
                // The debounce above is intentionally NOT set here so the next caller (onNewIntent
                // with a valid activity) can still show the toast cleanly.
                if (activity == null || activity.isFinishing || activity.isDestroyed) {
                    return@post
                }

                val decorView = activity.window?.decorView as? ViewGroup ?: return@post

                // Set debounce timestamp now — we are committing to showing the toast
                lastShownMs = now

                // Remove existing notice if one is already showing
                activeNotice?.let { current ->
                    (current.parent as? ViewGroup)?.removeView(current)
                    activeNotice = null
                }

                val density = activity.resources.displayMetrics.density

                // Clean native bottom toast pill WITHOUT ANY APP LOGO
                val toastView = TextView(activity).apply {
                    text = message
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    gravity = Gravity.CENTER

                    val padH = (22 * density).toInt()
                    val padV = (11 * density).toInt()
                    setPadding(padH, padV, padH, padV)
                    elevation = 6 * density

                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#E6202124")) // Native Android dark surface
                        cornerRadius = 24 * density
                    }

                    alpha = 0f
                }

                val bottomMarginPx = (72 * density).toInt()
                val layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = bottomMarginPx
                }

                decorView.addView(toastView, layoutParams)
                activeNotice = toastView

                // Fade in
                toastView.animate()
                    .alpha(1f)
                    .setDuration(160)
                    .start()

                // Fade out and remove after 2.2 seconds
                handler.postDelayed({
                    if (activeNotice == toastView) {
                        toastView.animate()
                            .alpha(0f)
                            .setDuration(220)
                            .withEndAction {
                                decorView.removeView(toastView)
                                if (activeNotice == toastView) {
                                    activeNotice = null
                                }
                            }
                            .start()
                    }
                }, 2200)

            } catch (_: Exception) {
                // Silent fail — no fallback Toast to avoid showing the app icon on Android 12+
            }
        }
    }
}
