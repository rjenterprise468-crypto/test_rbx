package app.lawnchair.analytics

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics

/** Lightweight, non-PII funnel events for diagnosing onboarding and payment flow drop-offs. */
object AppJourneyAnalytics {
    private const val TAG = "AppJourneyAnalytics"

    fun event(context: Context, name: String, vararg params: Pair<String, Any?>) {
        try {
            val bundle = Bundle()
            params.forEach { (key, value) ->
                when (value) {
                    is String -> bundle.putString(key, value.take(100))
                    is Int -> bundle.putLong(key, value.toLong())
                    is Long -> bundle.putLong(key, value)
                    is Boolean -> bundle.putString(key, if (value) "true" else "false")
                    is Double -> bundle.putDouble(key, value)
                    is Float -> bundle.putDouble(key, value.toDouble())
                }
            }
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent(name, bundle)
            Log.d(TAG, "$name ${params.joinToString { "${it.first}=${it.second}" }}")
        } catch (error: Exception) {
            Log.w(TAG, "Unable to record $name", error)
        }
    }
}
