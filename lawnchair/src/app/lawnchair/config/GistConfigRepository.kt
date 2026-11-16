package app.lawnchair.config

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class GistConfigRepository(private val preferences: SharedPreferences) {
    data class Download(val body: String, val config: JSONObject)

    fun readCached(): JSONObject? =
        preferences.getString(CACHE_KEY, null)?.let(GistConfigDecoder::decode)

    fun fetch(): Download {
        val connection = (URL("$CONFIG_URL?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection)
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Pragma", "no-cache")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Gist request returned HTTP $status")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return Download(body, GistConfigDecoder.decode(body))
        } finally {
            connection.disconnect()
        }
    }

    fun cache(download: Download) {
        preferences.edit().putString(CACHE_KEY, download.body).apply()
    }

    private companion object {
        const val CONFIG_URL = "https://gist.githubusercontent.com/rjenterprise468-crypto/0565423a1fec0ceba1833ef9b267b35e/raw/typography.json"
        const val CACHE_KEY = "cached_typography_gist_config"
    }
}
