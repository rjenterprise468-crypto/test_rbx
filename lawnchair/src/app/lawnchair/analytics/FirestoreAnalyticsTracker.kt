package app.lawnchair.analytics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object FirestoreAnalyticsTracker {
    private const val TAG = "FirestoreAnalytics"
    private const val PREFS_NAME = "analytics_tracker_prefs"
    private const val KEY_APP_OPEN_COUNTED = "key_has_counted_app_open"
    private const val KEY_DEFAULT_COUNTED = "key_has_counted_default_set"

    private const val API_KEY = "AIzaSyBLFyGwL8HMoF6jdc12hR-I-U3qMCSTNUs"
    private const val PROJECT_ID = "roblox-ph"
    private const val COMMIT_URL = "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents:commit?key=$API_KEY"
    private const val DOC_PATH = "projects/$PROJECT_ID/databases/(default)/documents/analytics/counters"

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
}
