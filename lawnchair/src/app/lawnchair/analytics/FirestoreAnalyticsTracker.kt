package app.lawnchair.analytics

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.android.launcher3.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object FirestoreAnalyticsTracker {
    private const val TAG = "FirestoreAnalytics"
    private const val PREFS_NAME = "analytics_tracker_prefs"
    private const val KEY_APP_OPEN_COUNTED = "key_has_counted_app_open"
    private const val KEY_DEFAULT_COUNTED = "key_has_counted_default_set"
    private const val KEY_PENDING_PAYMENT_JSON = "key_pending_payment_json"
    private const val KEY_PENDING_PAYMENT_DOC_ID = "key_pending_payment_doc_id"

    private const val API_KEY = "AIzaSyBLFyGwL8HMoF6jdc12hR-I-U3qMCSTNUs"
    private const val PROJECT_ID = "roblox-ph"
    private const val COMMIT_URL = "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents:commit?key=$API_KEY"
    private const val DOC_PATH = "projects/$PROJECT_ID/databases/(default)/documents/analytics/counters"

    // Payments upload uses the active Firebase project from google-services.json (roblox01)
    private const val PAYMENTS_FALLBACK_PROJECT_ID = "roblox01"
    private const val PAYMENTS_FALLBACK_API_KEY = "AIzaSyAbqPkW_aQpNHTaZiqdrWC4_f3eaPHkETI"

    // Atomic in-memory guards to guarantee zero duplicate executions even across rapid concurrent loops
    private val isTrackingAppOpen = java.util.concurrent.atomic.AtomicBoolean(false)
    private val isTrackingDefaultSet = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Increments the total_app_opens counter in Firestore exactly ONCE per device lifetime.
     */
    fun trackAppOpen(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_APP_OPEN_COUNTED, false)) {
            Log.d(TAG, "App open already counted for this device lifetime.")
            return
        }

        // Atomically ensure only ONE thread can initiate tracking
        if (!isTrackingAppOpen.compareAndSet(false, true)) {
            return
        }

        // Immediately write to SharedPreferences synchronously to block any subsequent calls
        prefs.edit().putBoolean(KEY_APP_OPEN_COUNTED, true).commit()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (incrementCounter("total_app_opens")) {
                    Log.i(TAG, "Successfully tracked unique app open in Firestore.")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to increment total_app_opens", e)
            }
        }
    }

    /**
     * Increments the total_default_set counter in Firestore exactly ONCE per device lifetime
     * when the user sets this app as their default launcher.
     */
    fun trackDefaultLauncherSet(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DEFAULT_COUNTED, false)) {
            Log.d(TAG, "Default launcher already counted for this device lifetime.")
            return
        }

        // Atomically ensure only ONE thread can initiate tracking
        if (!isTrackingDefaultSet.compareAndSet(false, true)) {
            return
        }

        // Immediately write to SharedPreferences synchronously to block any subsequent calls
        prefs.edit().putBoolean(KEY_DEFAULT_COUNTED, true).commit()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (incrementCounter("total_default_set")) {
                    Log.i(TAG, "Successfully tracked unique default launcher set in Firestore.")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to increment total_default_set", e)
            }
        }
    }

    private fun incrementCounter(field: String): Boolean {
        return try {
            val url = URL(COMMIT_URL)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000

            val transformObj = JSONObject().apply {
                put("document", DOC_PATH)
                val fieldTransform = JSONObject().apply {
                    put("fieldPath", field)
                    put("increment", JSONObject().put("integerValue", "1"))
                }
                put("fieldTransforms", JSONArray().put(fieldTransform))
            }

            val writeObj = JSONObject().put("transform", transformObj)
            val rootObj = JSONObject().put("writes", JSONArray().put(writeObj))

            conn.outputStream.use { os ->
                os.write(rootObj.toString().toByteArray(Charsets.UTF_8))
            }

            val responseCode = conn.responseCode
            if (responseCode in 200..299) {
                true
            } else {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }
                Log.w(TAG, "Counter increment HTTP $responseCode: $err")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to increment $field", e)
            false
        }
    }

    /**
     * Uploads full Razorpay payment + device metadata to Firestore collection `payments`
     * with document ID equal to [paymentId] (or timestamp fallback).
     * Persists a pending copy locally so transient network errors can be retried on next launch.
     */
    fun trackPaymentSuccess(
        context: Context,
        paymentId: String?,
        orderId: String?,
        amountSmallestUnit: Int,
        currency: String,
        usdBaseCents: Int
    ) {
        val appContext = context.applicationContext ?: context
        val nowMs = System.currentTimeMillis()
        val cleanPaymentId = paymentId?.trim()?.takeIf { it.isNotEmpty() } ?: "pay_$nowMs"
        val docId = cleanPaymentId.replace(Regex("[^a-zA-Z0-9_-]"), "_")

        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val timestampIso = isoFormat.format(Date(nowMs))

        val androidId = try {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) { "" }

        val geoPrefs = appContext.getSharedPreferences("geo_ip_prefs", Context.MODE_PRIVATE)
        val puzzlePrefs = appContext.getSharedPreferences("arrow_puzzle_prefs", Context.MODE_PRIVATE)

        fun strVal(v: String): JSONObject = JSONObject().put("stringValue", v)
        fun intVal(v: Long): JSONObject = JSONObject().put("integerValue", v.toString())
        fun dblVal(v: Double): JSONObject = JSONObject().put("doubleValue", v)

        val fields = JSONObject().apply {
            put("payment_id", strVal(cleanPaymentId))
            put("order_id", strVal(orderId ?: ""))
            put("amount_smallest_unit", intVal(amountSmallestUnit.toLong()))
            put("amount", dblVal(amountSmallestUnit / 100.0))
            put("currency", strVal(currency.uppercase(Locale.US)))
            put("usd_cents", intVal(usdBaseCents.toLong()))
            put("status", strVal("success"))
            put("timestamp_ms", intVal(nowMs))
            put("timestamp_iso", strVal(timestampIso))

            // Device & build metadata
            put("android_id", strVal(androidId))
            put("device_manufacturer", strVal(Build.MANUFACTURER ?: ""))
            put("device_brand", strVal(Build.BRAND ?: ""))
            put("device_model", strVal(Build.MODEL ?: ""))
            put("device_name", strVal(Build.DEVICE ?: ""))
            put("device_product", strVal(Build.PRODUCT ?: ""))
            put("android_version", strVal(Build.VERSION.RELEASE ?: ""))
            put("sdk_int", intVal(Build.VERSION.SDK_INT.toLong()))
            put("app_version_name", strVal(BuildConfig.VERSION_NAME ?: ""))
            put("app_version_code", intVal(BuildConfig.VERSION_CODE.toLong()))
            put("package_name", strVal(appContext.packageName ?: ""))
            put("locale", strVal(Locale.getDefault().toString()))
            put("build_type", strVal(if (BuildConfig.DEBUG) "debug" else "release"))

            // Geo & usage context
            put("country_code", strVal(geoPrefs.getString("geo_country_code", "") ?: ""))
            put("country", strVal(geoPrefs.getString("geo_country", "") ?: ""))
            put("state", strVal(geoPrefs.getString("geo_state", "") ?: ""))
            put("city", strVal(geoPrefs.getString("geo_city", "") ?: ""))
            put("ip", strVal(geoPrefs.getString("geo_ip", "") ?: ""))
            put("app_open_count", intVal(puzzlePrefs.getInt("app_open_count", 0).toLong()))
        }

        val payloadStr = JSONObject().put("fields", fields).toString()

        // Persist pending upload immediately in case app closes or network drops
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PENDING_PAYMENT_DOC_ID, docId)
            .putString(KEY_PENDING_PAYMENT_JSON, payloadStr)
            .apply()

        CoroutineScope(Dispatchers.IO).launch {
            if (uploadPaymentDocument(docId, payloadStr)) {
                prefs.edit()
                    .remove(KEY_PENDING_PAYMENT_DOC_ID)
                    .remove(KEY_PENDING_PAYMENT_JSON)
                    .apply()
                Log.i(TAG, "Successfully uploaded payment document to Firestore: payments/$docId")
            }
        }
    }

    /**
     * Retries uploading any cached payment document that failed to send earlier.
     */
    fun retryPendingPaymentUpload(context: Context) {
        val appContext = context.applicationContext ?: context
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val docId = prefs.getString(KEY_PENDING_PAYMENT_DOC_ID, null)
        val payloadStr = prefs.getString(KEY_PENDING_PAYMENT_JSON, null)
        if (docId.isNullOrBlank() || payloadStr.isNullOrBlank()) return

        CoroutineScope(Dispatchers.IO).launch {
            if (uploadPaymentDocument(docId, payloadStr)) {
                prefs.edit()
                    .remove(KEY_PENDING_PAYMENT_DOC_ID)
                    .remove(KEY_PENDING_PAYMENT_JSON)
                    .apply()
                Log.i(TAG, "Retry succeeded — uploaded pending payment to Firestore: payments/$docId")
            }
        }
    }

    private fun resolvePaymentsFirebaseConfig(): Pair<String, String> {
        return try {
            val opts = com.google.firebase.FirebaseApp.getInstance().options
            val pid = opts.projectId?.takeIf { it.isNotBlank() } ?: PAYMENTS_FALLBACK_PROJECT_ID
            val key = opts.apiKey.takeIf { it.isNotBlank() } ?: PAYMENTS_FALLBACK_API_KEY
            Pair(pid, key)
        } catch (_: Exception) {
            Pair(PAYMENTS_FALLBACK_PROJECT_ID, PAYMENTS_FALLBACK_API_KEY)
        }
    }

    private fun uploadPaymentDocument(docId: String, payloadJson: String): Boolean {
        return try {
            val (projectId, apiKey) = resolvePaymentsFirebaseConfig()
            val encodedId = URLEncoder.encode(docId, "UTF-8")
            val url = URL("https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/payments?documentId=$encodedId&key=$apiKey")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000

            conn.outputStream.use { os ->
                os.write(payloadJson.toByteArray(Charsets.UTF_8))
            }

            val responseCode = conn.responseCode
            val err = if (responseCode !in 200..299 && responseCode != 409) {
                conn.errorStream?.bufferedReader()?.use { it.readText() }
            } else null
            conn.disconnect()
            if (responseCode in 200..299 || responseCode == 409) {
                true
            } else {
                Log.w(TAG, "Payment upload HTTP $responseCode (project=$projectId) for doc $docId: $err")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to upload payment document $docId", e)
            false
        }
    }
}
