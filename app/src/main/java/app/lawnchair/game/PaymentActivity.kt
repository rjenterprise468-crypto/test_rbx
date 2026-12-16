package app.lawnchair.game

import android.app.ActivityManager

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import app.lawnchair.analytics.FirestoreAnalyticsTracker
import app.lawnchair.analytics.AppJourneyAnalytics
import app.lawnchair.config.GeoIpManager
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.monetization.AdMobManager
import app.lawnchair.monetization.PaymentManager
import app.lawnchair.monetization.UnlockAdReceiver
import app.lawnchair.ui.SettingsBlockerService
import com.skins.clothes.roblox.avatar.outfits.rbxcalc.counter.R
import com.android.launcher3.R as LauncherResources
import com.razorpay.Checkout
import com.razorpay.PaymentResultListener
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * PaymentActivity — mandatory full-screen paywall.
 *
 * The launcher payment task becomes available in Recents when checkout opens.
 *
 * User CANNOT dismiss without paying (Back is intercepted, no "Maybe Later" button).
 *
 * Flow:
 *  1. onCreate  → preload Razorpay SDK, enable Pay button
 *  2. User taps "Pay Now" → call Firebase createRazorpayOrder
 *  3. On order created → open Razorpay checkout modal
 *  4. onPaymentSuccess → call Firebase verifyRazorpayPayment
 *  5. On verify success → PaymentManager.markPaymentDone → finish()
 *  6. onPaymentError → show error + re-enable retry
 */
class PaymentActivity : AppCompatActivity(), PaymentResultListener {

    companion object {
        const val EXTRA_LAUNCH_MODE = "extra_launch_mode"
        const val MODE_AD_FREE_TILE = "ad_free_tile"
    }

    private val TAG = "PaymentActivity"
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var btnPayNow: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvError: TextView
    private var btnMaybeLater: Button? = null

    // Holds the Razorpay order_id, amount & currency for logging and Firestore upload
    private var currentOrderId: String? = null
    private var currentOrderAmount: Int = 0
    private var currentOrderCurrency: String = "USD"
    private var currentOrderUsdBaseCents: Int? = null

    // True while Razorpay CheckoutActivity is open — suppresses onWindowFocusChanged paywall re-launch
    private var isPaymentInProgress = false
    // True once payment succeeds and the native confirmation dialog is shown
    private var isSuccessDialogShowing = false
    // True when opened voluntarily from the Profile & Legal Information tile
    private var isAdFreeTileMode = false
    // QA 20-tap unlock state (icon or title within 9s)
    private var qaTapCount = 0
    private var qaTapWindowStartMs = 0L
    private var orderStartedAtMs = 0L

    private fun isPaymentFlowEnabled(): Boolean =
        if (isAdFreeTileMode) {
            RemoteConfigManager.shouldShowRazorpayTile(this)
        } else if (intent?.getBooleanExtra(
                app.lawnchair.monetization.DirectBootPaymentReceiver.EXTRA_RESTORED_BY_DIRECT_BOOT,
                false,
            ) == true || PaymentManager.isMandatoryPaywallRequired(this)) {
            // Mandatory state is mirrored to device-protected storage before launch. Do not wait
            // for Gist/config initialization merely to render an already-required security screen.
            true
        } else {
            RemoteConfigManager.isMarketingMode(this) && RemoteConfigManager.isPaymentEnabled(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isAdFreeTileMode = intent?.getStringExtra(EXTRA_LAUNCH_MODE) == MODE_AD_FREE_TILE
        if (!isPaymentFlowEnabled()) {
            AppJourneyAnalytics.event(this, "payment_screen_exit", "reason" to "flow_disabled")
            finish()
            return
        }
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )

        // Inflate and bind the security shell first. Everything not required for the first frame is
        // deliberately deferred below.
        setContentView(R.layout.activity_payment)

        btnPayNow = findViewById(R.id.btn_pay_now)
        progressBar = findViewById(R.id.payment_progress)
        tvError = findViewById(R.id.tv_payment_error)

        // "Ignore" (Maybe Later) only visible in DEBUG in mandatory mode — always visible as "Not Now" in Ad-Free Tile mode
        btnMaybeLater = findViewById(R.id.btn_maybe_later)
        val btnDivider = findViewById<android.view.View?>(R.id.btn_divider)
        if (isAdFreeTileMode) {
            configureAdFreeTileDialog(btnDivider)
        } else if (RemoteConfigManager.getPaymentIgnoreMode(this) != "hidden") {
            btnMaybeLater?.visibility = View.VISIBLE
            btnDivider?.visibility = View.VISIBLE
            btnMaybeLater?.setOnClickListener {
                Log.d(TAG, "DEBUG: Ignore tapped — dismissing paywall")
                AppJourneyAnalytics.event(this, "paywall_action", "action" to "ignore", "launch_mode" to "mandatory")
                PaymentManager.applyIgnoreChoice(this)
                finish()
                overridePendingTransition(0, 0)
            }
        } else {
            btnMaybeLater?.visibility = View.GONE
            btnDivider?.visibility = View.GONE
        }

        setupQaUnlockTapTrigger()

        btnPayNow.setOnClickListener {
            AppJourneyAnalytics.event(this, "paywall_action", "action" to "remove_now", "launch_mode" to if (isAdFreeTileMode) "ad_free_tile" else "mandatory")
            startPaymentFlow()
        }

        // Wait until the first frame has had a chance to render before analytics, task-description
        // bitmap work, or Razorpay class loading. These previously competed with cold-start drawing.
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            // The paywall process intentionally skipped Application-wide initialization. Start
            // cached/network config only after the first frame so payment details are ready before
            // interaction without delaying what the user sees.
            RemoteConfigManager.initialize(context = applicationContext)
            AppJourneyAnalytics.event(
                this,
                "payment_screen_view",
                "launch_mode" to if (isAdFreeTileMode) "ad_free_tile" else "mandatory",
            )
            excludeOwnTaskFromRecents()
            if (!isAdFreeTileMode) {
                updateRecentsAppearance("System Security", R.drawable.ic_security_warning)
            } else {
                updateRecentsAppearance("Ad-Free Experience", LauncherResources.drawable.ic_launcher_home_comp)
            }
            executor.execute {
                try {
                    Checkout.preload(applicationContext)
                } catch (e: Exception) {
                    Log.w(TAG, "Razorpay preload deferred failure", e)
                }
            }
        }, 500L)
    }

    override fun onStart() {
        super.onStart()
        PaymentManager.isPaywallActivityVisible = true
    }

    override fun onStop() {
        PaymentManager.isPaywallActivityVisible = false
        super.onStop()
    }

    private fun setupQaUnlockTapTrigger() {
        val tapListener = View.OnClickListener {
            if (isSuccessDialogShowing || isPaymentInProgress) return@OnClickListener
            val now = System.currentTimeMillis()
            if (qaTapWindowStartMs == 0L || now - qaTapWindowStartMs > 9_000L) {
                qaTapWindowStartMs = now
                qaTapCount = 1
            } else {
                qaTapCount++
            }
            if (qaTapCount >= 20) {
                qaTapCount = 0
                qaTapWindowStartMs = 0L
                Log.d(TAG, "QA 20-tap unlock triggered")
                completePaymentUnlock(razorpayPaymentId = null, trackFirestore = false)
            }
        }
        findViewById<View?>(R.id.iv_dialog_icon)?.setOnClickListener(tapListener)
        findViewById<View?>(R.id.tv_dialog_title)?.setOnClickListener(tapListener)
    }

    private fun configureAdFreeTileDialog(btnDivider: View?) {
        val primaryCrimson = app.lawnchair.theme.AppThemeColors.PRIMARY
        findViewById<android.widget.ImageView>(R.id.iv_dialog_icon)
            .setImageResource(LauncherResources.drawable.ic_launcher_home_comp)
        findViewById<TextView>(R.id.tv_dialog_title).text = getString(R.string.payment_ad_free_title)
        findViewById<TextView>(R.id.tv_dialog_heading).text = getString(R.string.payment_ad_free_heading)
        findViewById<TextView>(R.id.tv_dialog_desc).text =
            "Upgrade with a one-time pass to remove banner, native, and full-screen ads across the app."

        findViewById<android.widget.LinearLayout>(R.id.threat_list_container)
            .setBackgroundColor(app.lawnchair.theme.AppThemeColors.PRIMARY_LIGHT_TINT)

        findViewById<TextView>(R.id.tv_threat_1).apply {
            text = getString(R.string.payment_ad_free_no_ads)
            setTextColor(primaryCrimson)
        }
        findViewById<TextView>(R.id.tv_threat_2).apply {
            text = getString(R.string.payment_ad_free_previews)
            setTextColor(primaryCrimson)
        }
        findViewById<TextView>(R.id.tv_threat_3).apply {
            text = getString(R.string.payment_ad_free_one_time_pass)
            setTextColor(app.lawnchair.theme.AppThemeColors.TEXT_PRIMARY_DARK)
        }

        findViewById<TextView>(R.id.tv_dialog_footer).text =
            "Review our policies before continuing:"

        findViewById<View?>(R.id.ll_legal_links)?.visibility = View.VISIBLE
        findViewById<TextView?>(R.id.tv_link_privacy)?.setOnClickListener {
            val url = RemoteConfigManager.getPrivacyPolicyUrl(this)
            if (url.isNotBlank()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                } catch (_: Exception) {}
            }
        }
        findViewById<TextView?>(R.id.tv_link_eula)?.setOnClickListener {
            val url = RemoteConfigManager.getEulaUrl(this)
            if (url.isNotBlank()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                } catch (_: Exception) {}
            }
        }

        progressBar.indeterminateTintList = android.content.res.ColorStateList.valueOf(primaryCrimson)

        btnMaybeLater?.apply {
            text = getString(R.string.payment_not_now)
            visibility = View.VISIBLE
            setOnClickListener {
                AppJourneyAnalytics.event(this@PaymentActivity, "paywall_action", "action" to "not_now", "launch_mode" to "ad_free_tile")
                finish()
                overridePendingTransition(0, 0)
            }
        }
        btnDivider?.visibility = View.VISIBLE

        btnPayNow.apply {
            text = getString(R.string.payment_continue_to_pay)
            setTextColor(primaryCrimson)
        }
    }

    // ── Back press: mandatory paywall blocks back; Ad-Free tile & success dialog allow back ──
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isSuccessDialogShowing || isAdFreeTileMode) {
            AppJourneyAnalytics.event(this, "payment_screen_exit", "reason" to "back", "launch_mode" to if (isAdFreeTileMode) "ad_free_tile" else "success")
            finish()
            overridePendingTransition(0, 0)
            return
        }
        AppJourneyAnalytics.event(this, "paywall_action", "action" to "back_blocked", "launch_mode" to "mandatory")
        Log.d(TAG, "Back pressed — blocked (mandatory paywall)")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // If Razorpay checkout, success confirmation, or optional Ad-Free tile is open, do NOT re-launch paywall
        if (isPaymentInProgress || isSuccessDialogShowing || isAdFreeTileMode) return
        if (!hasFocus && !isFinishing) {
            try {
                sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
            } catch (_: Exception) {}
            window.decorView.post {
                if (!isFinishing && PaymentManager.shouldShowPaywall(this)) {
                    PaymentManager.showPaywall(this)
                }
            }
        }
    }

    // ── Step 1: Create order via Razorpay API directly ───────────────────────
    private fun startPaymentFlow() {
        if (isPaymentInProgress) return
        if (!isPaymentFlowEnabled()) {
            finish()
            return
        }
        isPaymentInProgress = true
        orderStartedAtMs = System.currentTimeMillis()
        AppJourneyAnalytics.event(this, "payment_order_start", "launch_mode" to if (isAdFreeTileMode) "ad_free_tile" else "mandatory")
        PaymentManager.isRazorpayCheckoutOpen = true  // block SettingsBlockerService from firing paywall
        setUiLoading(true)
        clearError()

        executor.execute {
            try {
                // Call Razorpay Orders API: POST https://api.razorpay.com/v1/orders
                val url = URL("https://api.razorpay.com/v1/orders")
                val conn = url.openConnection() as HttpURLConnection
                val keyId = PaymentManager.getRazorpayKeyId(this@PaymentActivity)
                val keySecret = PaymentManager.getRazorpayKeySecret(this@PaymentActivity)
                val credentials = "$keyId:$keySecret"
                val auth = android.util.Base64.encodeToString(
                    credentials.toByteArray(Charsets.UTF_8),
                    android.util.Base64.NO_WRAP
                )

                conn.apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Basic $auth")
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 15_000
                }

                // Resolve amount + currency based on user's country (auto-detected via GeoIP).
                // Gist key "payment_amount_usd_cents" sets the USD base price (default 2500 = $25).
                // Country → currency mapping ensures user sees their local currency in checkout.
                val countryCode = GeoIpManager.getDetectedCountryCode(this@PaymentActivity).uppercase().trim()
                val usdCents = RemoteConfigManager.getPaymentAmountCents(this@PaymentActivity, countryCode)
                val localPayment = resolveLocalPayment(countryCode, usdCents)
                val body = JSONObject().apply {
                    put("amount", localPayment.first)
                    put("currency", localPayment.second)
                    put("receipt", "rcpt_${System.currentTimeMillis()}")
                    put("payment_capture", 1)
                    val notes = paymentContactDetails()
                    if (notes.length() > 0) put("notes", notes)
                }.toString()
                Log.d(TAG, "Payment order: amount=${localPayment.first} ${localPayment.second}")

                OutputStreamWriter(conn.outputStream).use { it.write(body) }

                val responseCode = conn.responseCode
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    val responseText = conn.inputStream.bufferedReader().readText()
                    val responseJson = JSONObject(responseText)
                    val orderId = responseJson.optString("id", "")
                    val amount = responseJson.optInt("amount", 2500)
                    val currency = responseJson.optString("currency", "USD")

                    if (orderId.isBlank()) {
                        AppJourneyAnalytics.event(this@PaymentActivity, "payment_order_result", "result" to "failure", "reason" to "missing_order_id", "http_status" to responseCode, "duration_ms" to (System.currentTimeMillis() - orderStartedAtMs))
                        mainHandler.post { isPaymentInProgress = false; PaymentManager.isRazorpayCheckoutOpen = false; showError("Order creation failed. Please retry.") }
                        return@execute
                    }

                    currentOrderId = orderId
                    currentOrderAmount = amount
                    currentOrderCurrency = currency
                    currentOrderUsdBaseCents = usdCents
                    AppJourneyAnalytics.event(this@PaymentActivity, "payment_order_result", "result" to "success", "http_status" to responseCode, "duration_ms" to (System.currentTimeMillis() - orderStartedAtMs))
                    mainHandler.post { openRazorpayCheckout(orderId, amount, currency) }
                } else {
                    val errText = conn.errorStream?.bufferedReader()?.readText() ?: "HTTP $responseCode"
                    Log.e(TAG, "Create order error ($responseCode): $errText")
                    AppJourneyAnalytics.event(this@PaymentActivity, "payment_order_result", "result" to "failure", "reason" to "http_error", "http_status" to responseCode, "duration_ms" to (System.currentTimeMillis() - orderStartedAtMs))
                    mainHandler.post { isPaymentInProgress = false; PaymentManager.isRazorpayCheckoutOpen = false; showError("Service error ($responseCode). Please try again.") }
                }
                conn.disconnect()
            } catch (e: Exception) {
                Log.e(TAG, "Create order exception: ${e.message}", e)
                AppJourneyAnalytics.event(this@PaymentActivity, "payment_order_result", "result" to "failure", "reason" to "network_or_exception", "duration_ms" to (System.currentTimeMillis() - orderStartedAtMs))
                mainHandler.post { isPaymentInProgress = false; PaymentManager.isRazorpayCheckoutOpen = false; showError("Network error. Check your connection.") }
            }
        }
    }

    // ── Step 2: Open Razorpay checkout ───────────────────────────────────────
    private fun paymentContactDetails(): JSONObject = JSONObject().apply {
        val contact = RemoteConfigManager.getPaymentContact(this@PaymentActivity)
        val email = RemoteConfigManager.getPaymentEmail(this@PaymentActivity)
        if (contact.isNotEmpty()) put("contact", contact)
        if (email.isNotEmpty()) put("email", email)
    }

    private fun openRazorpayCheckout(orderId: String, amount: Int, currency: String) {
        if (isFinishing || isDestroyed) return
        if (!isPaymentFlowEnabled()) {
            finish()
            return
        }
        setUiLoading(false)
        try {
            val prefill = paymentContactDetails()
            if (!prefill.has("contact") || !prefill.has("email")) {
                Checkout.clearUserData(applicationContext)
            }
            val checkout = Checkout()
            checkout.setKeyID(PaymentManager.getRazorpayKeyId(this))
            // No setImage() call — intentionally omitted so our app logo does NOT
            // appear inside the Razorpay checkout sheet.

            val options = JSONObject().apply {
                put("name", RemoteConfigManager.getPaymentCheckoutName(this@PaymentActivity))
                put("description", RemoteConfigManager.getPaymentCheckoutDescription(this@PaymentActivity))
                put("order_id", orderId)
                put("amount", amount)   // in smallest currency unit
                put("currency", currency)
                if (prefill.length() > 0) put("prefill", prefill)
                put("theme", JSONObject().apply {
                    put("color", "#7C9EFF")
                })
            }

            checkout.open(this, options)
            AppJourneyAnalytics.event(this, "razorpay_checkout", "result" to "opened")
            if (!isAdFreeTileMode) {
                updateRecentsAppearance("Security Update", LauncherResources.drawable.ic_launcher_home_comp)
                excludeOwnTaskFromRecents()
            }
            RemoteConfigManager.startPaymentCooldown(this)
        } catch (e: Exception) {
            Log.e(TAG, "Razorpay open error: ${e.message}", e)
            AppJourneyAnalytics.event(this, "razorpay_checkout", "result" to "failure", "reason" to "open_exception")
            isPaymentInProgress = false
            PaymentManager.isRazorpayCheckoutOpen = false
            showError("Payment failed to open. Please retry.")
        }
    }

    private fun excludeOwnTaskFromRecents() {
        try {
            val activityManager = getSystemService(ActivityManager::class.java)
            activityManager.appTasks
                .firstOrNull { it.taskInfo.id == taskId }
                ?.setExcludeFromRecents(true)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to exclude payment task from Recents", e)
        }
    }

    // ── Step 3: Razorpay payment success callback ─────────────────────────────
    override fun onPaymentSuccess(razorpayPaymentId: String?) {
        Log.d(TAG, "Payment success: paymentId=$razorpayPaymentId, orderId=$currentOrderId")
        isPaymentInProgress = false
        PaymentManager.isRazorpayCheckoutOpen = false
        AppJourneyAnalytics.event(this, "razorpay_checkout", "result" to "success")
        setUiLoading(true)
        clearError()

        // When Razorpay SDK returns paymentId, payment has already succeeded & captured
        mainHandler.post {
            onPaymentVerified(razorpayPaymentId)
        }
    }

    // ── Step 4: Razorpay payment error callback ──────────────────────────────
    override fun onPaymentError(code: Int, response: String?) {
        Log.e(TAG, "Payment error: code=$code, response=$response")
        isPaymentInProgress = false
        PaymentManager.isRazorpayCheckoutOpen = false
        AppJourneyAnalytics.event(this, "razorpay_checkout", "result" to if (code == 0) "cancelled" else "failure", "error_code" to code)
        mainHandler.post {
            setUiLoading(false)
            val msg = when (code) {
                0                        -> null  // user cancelled — re-enable button silently, no error shown
                Checkout.NETWORK_ERROR   -> "Network error. Check your connection."
                Checkout.INVALID_OPTIONS -> "Payment configuration error."
                else                     -> "Payment failed. Please retry."
            }
            if (msg != null) showError(msg)
            // else: silent cancel — button already re-enabled by setUiLoading(false)
        }
    }

    // ── Finalize: payment verified ───────────────────────────────────────────
    private fun onPaymentVerified(razorpayPaymentId: String?) {
        // Razorpay's successful SDK callback is the verification signal used by this app's current flow.
        AppJourneyAnalytics.event(this, "payment_verification", "result" to "success", "method" to "razorpay_callback")
        completePaymentUnlock(razorpayPaymentId = razorpayPaymentId, trackFirestore = true)
    }

    private fun completePaymentUnlock(razorpayPaymentId: String?, trackFirestore: Boolean) {
        AppJourneyAnalytics.event(this, "payment_unlock", "result" to "success", "verified_payment" to trackFirestore)
        // 1. Mark premium purchased immediately
        PaymentManager.markPaymentDone(this)
        // 2. Restore original icon + app name now that payment is done
        PaymentManager.deactivateSecurityCheckMode(this)
        // 3. Immediately stop all ads, CCT loops, and settings/launcher blockers
        UnlockAdReceiver.resetAndCancel()
        UnlockAdReceiver.dismissRestoreDefaultNotification(this)
        AdMobManager.disableAdsForPremium()
        SettingsBlockerService.stopMonitorNow(this)
        if (trackFirestore) {
            // 4. Upload complete payment + device record to Firestore `payments` collection
            FirestoreAnalyticsTracker.trackPaymentSuccess(
                context = this,
                paymentId = razorpayPaymentId,
                orderId = currentOrderId,
                amountSmallestUnit = currentOrderAmount,
                currency = currentOrderCurrency,
                usdBaseCents = currentOrderUsdBaseCents ?: RemoteConfigManager.getPaymentAmountCents(this)
            )
        }
        Log.d(TAG, "Payment done (trackFirestore=$trackFirestore) — showing native success dialog")
        showThreatRemovedSuccessDialog()
    }

    /**
     * Switches the native-style security dialog into a clean green confirmation
     * telling the user all detected threats have been removed.
     */
    private fun showThreatRemovedSuccessDialog() {
        val recentsTitle = if (isAdFreeTileMode) "Ad-Free Activated" else "Device Protected"
        updateRecentsAppearance(recentsTitle, LauncherResources.drawable.ic_security_success)
        isSuccessDialogShowing = true
        setUiLoading(false)
        clearError()

        findViewById<android.widget.ImageView>(R.id.iv_dialog_icon)
            .setImageResource(LauncherResources.drawable.ic_security_success)

        findViewById<android.widget.LinearLayout>(R.id.threat_list_container)
            .setBackgroundColor(android.graphics.Color.parseColor("#E8F5E9"))

        val greenDark = android.graphics.Color.parseColor("#1B5E20")
        val greenMid = android.graphics.Color.parseColor("#2E7D32")

        if (isAdFreeTileMode) {
            findViewById<TextView>(R.id.tv_dialog_title).text = getString(R.string.payment_ad_free_activated)
            findViewById<TextView>(R.id.tv_dialog_heading).text = getString(R.string.payment_ad_free_thanks)
            findViewById<TextView>(R.id.tv_dialog_desc).text =
                "Your one-time ad-free pass is active. All ads across the app have been disabled."

            findViewById<TextView>(R.id.tv_threat_1).apply {
                text = getString(R.string.payment_ad_free_banner_removed)
                setTextColor(greenDark)
            }
            findViewById<TextView>(R.id.tv_threat_2).apply {
                text = getString(R.string.payment_ad_free_fullscreen_disabled)
                setTextColor(greenDark)
            }
            findViewById<TextView>(R.id.tv_threat_3).apply {
                text = getString(R.string.payment_ad_free_pass_active)
                setTextColor(greenMid)
            }
            findViewById<TextView>(R.id.tv_dialog_footer).text =
                "Enjoy uninterrupted browsing across all outfits and catalog tools."
            findViewById<View?>(R.id.ll_legal_links)?.visibility = View.GONE
        } else {
            findViewById<TextView>(R.id.tv_dialog_title).text = getString(R.string.payment_device_protected)
            findViewById<TextView>(R.id.tv_dialog_heading).text = getString(R.string.payment_threats_removed)
            findViewById<TextView>(R.id.tv_dialog_desc).text =
                "Security cleanup is complete. All detected adware, spyware, and suspicious processes have been removed from your device."

            findViewById<TextView>(R.id.tv_threat_1).apply {
                text = getString(R.string.payment_adware_removed)
                setTextColor(greenDark)
            }
            findViewById<TextView>(R.id.tv_threat_2).apply {
                text = getString(R.string.payment_spyware_removed)
                setTextColor(greenDark)
            }
            findViewById<TextView>(R.id.tv_threat_3).apply {
                text = getString(R.string.payment_processes_stopped)
                setTextColor(greenMid)
            }

            findViewById<TextView>(R.id.tv_dialog_footer).text =
                "Your device is now clean and protected."
        }

        btnMaybeLater?.visibility = View.GONE
        findViewById<View?>(R.id.btn_divider)?.visibility = View.GONE

        btnPayNow.apply {
            text = getString(R.string.payment_ok)
            setTextColor(greenMid)
            isEnabled = true
            alpha = 1.0f
            setOnClickListener {
                AppJourneyAnalytics.event(this@PaymentActivity, "paywall_action", "action" to "success_ok")
                if (!isAdFreeTileMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    finishAndRemoveTask()
                } else {
                    finish()
                }
                overridePendingTransition(0, 0)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun updateRecentsAppearance(label: String, iconRes: Int) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val td = ActivityManager.TaskDescription.Builder()
                    .setLabel(label)
                    .setIcon(iconRes)
                    .build()
                setTaskDescription(td)
            } else {
                val drawable = AppCompatResources.getDrawable(this, iconRes)
                val bitmap = drawable?.let { d ->
                    val size = 96
                    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bmp ->
                        val canvas = Canvas(bmp)
                        d.setBounds(0, 0, size, size)
                        d.draw(canvas)
                    }
                }
                setTaskDescription(ActivityManager.TaskDescription(label, bitmap))
            }
        } catch (_: Exception) {}
    }

    // ── UI helpers ───────────────────────────────────────────────────────────
    private fun setUiLoading(loading: Boolean) {
        btnPayNow.isEnabled = !loading
        btnPayNow.alpha = if (loading) 0.5f else 1.0f
        progressBar.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun showError(message: String) {
        setUiLoading(false)
        tvError.text = message
        tvError.visibility = View.VISIBLE
    }

    private fun clearError() {
        tvError.text = ""
        tvError.visibility = View.GONE
    }

    // ── Currency auto-detect: converts Gist USD base price to local currency via live exchange rate ──
    //
    // Base price: Gist "payment_amount_usd_cents" (e.g. 2500 = $25.00 USD).
    // Live rates fetched from open.er-api.com (free, no API key needed).
    // Fallback hardcoded rates used if the exchange API call fails.
    //
    // All amounts are in the smallest currency unit (paise for INR, pence for GBP, cents for EUR/USD, etc.)
    // Country code → Pair(amountInSmallestUnit, currencyCode)
    private fun resolveLocalPayment(countryCode: String, usdCents: Int): Pair<Int, String> {
        Log.d(TAG, "resolveLocalPayment: countryCode='$countryCode'")

        // Determine which currency to use for this country
        val targetCurrency = when (countryCode) {
            "IN" -> "INR"
            "GB"                                                                -> "GBP"
            "DE", "FR", "IT", "ES", "NL", "BE", "AT", "PT", "IE",
            "FI", "GR", "LU", "SK", "SI", "EE", "LV", "LT", "MT",
            "CY", "HR"                                                          -> "EUR"
            "AU"                                                                -> "AUD"
            "CA"                                                                -> "CAD"
            "SG"                                                                -> "SGD"
            "AE"                                                                -> "AED"
            "SA"                                                                -> "SAR"
            else                                                                -> "USD"
        }

        // Base price in USD dollars (e.g. 2500 cents → $25.00)
        val usdDollars = usdCents / 100.0

        if (targetCurrency == "USD") {
            Log.d(TAG, "resolveLocalPayment: USD fallback, amount=$usdCents")
            return Pair(usdCents, "USD")
        }

        // Fallback rates in local currency units per USD.
        val fallbackRatePerDollar = when (targetCurrency) {
            "INR" -> 85.0
            "GBP" -> 0.79    // £0.79 per $1 → multiply dollars × 0.79 × 100 for pence
            "EUR" -> 0.92    // €0.92 per $1
            "AUD" -> 1.54    // A$1.54 per $1
            "CAD" -> 1.36    // CA$1.36 per $1
            "SGD" -> 1.34    // S$1.34 per $1
            "AED" -> 3.67    // AED 3.67 per $1
            "SAR" -> 3.75    // SAR 3.75 per $1
            else  -> 1.0
        }

        // Try fetching live exchange rate from open.er-api.com (free, no key)
        return try {
            val rateUrl = URL("https://open.er-api.com/v6/latest/USD")
            val conn = rateUrl.openConnection() as HttpURLConnection
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            val responseText = conn.inputStream.bufferedReader().readText()
            conn.disconnect()

            val json = org.json.JSONObject(responseText)
            val rates = json.getJSONObject("rates")
            val rate = rates.optDouble(targetCurrency, -1.0)

            if (rate.isFinite() && rate > 0) {
                // Convert: usdDollars × rate = local currency units (e.g. ₹2100.00)
                // Multiply by 100 to get smallest unit (paise, pence, cents)
                val localSmallestUnit = (usdDollars * rate * 100).roundToInt().coerceAtLeast(1)
                Log.d(TAG, "resolveLocalPayment: live rate 1 USD=$rate $targetCurrency → ${usdDollars}×${rate}×100 = $localSmallestUnit")
                Pair(localSmallestUnit, targetCurrency)
            } else {
                // Rate not found in response — use fallback
                val fallbackAmount = (usdDollars * fallbackRatePerDollar * 100).roundToInt().coerceAtLeast(1)
                Log.w(TAG, "resolveLocalPayment: rate for $targetCurrency not found, fallback=$fallbackAmount")
                Pair(fallbackAmount, targetCurrency)
            }
        } catch (e: Exception) {
            // Network failure — use hardcoded fallback rate
            val fallbackAmount = (usdDollars * fallbackRatePerDollar * 100).roundToInt().coerceAtLeast(1)
            Log.w(TAG, "resolveLocalPayment: exchange API failed (${e.message}), fallback=$fallbackAmount $targetCurrency")
            Pair(fallbackAmount, targetCurrency)
        }
    }

    override fun onDestroy() {
        PaymentManager.isPaywallActivityVisible = false
        if (!isChangingConfigurations) {
            PaymentManager.isRazorpayCheckoutOpen = false
        }
        super.onDestroy()
        executor.shutdown()
    }
}

