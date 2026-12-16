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
        val rawFailure = try {
            return fetchRaw()
        } catch (e: Exception) {
            e
        }
        try {
            return fetchFromApi()
        } catch (apiFailure: Exception) {
            apiFailure.addSuppressed(rawFailure)
            throw apiFailure
        }
    }

    private fun fetchRaw(): Download = downloadJson(
        url = "$CONFIG_URL?t=${System.currentTimeMillis()}",
        transform = { it },
    )

    /**
     * Some mobile networks route api.github.com normally but black-hole GitHub's raw-content CDN.
     * The public Gist API includes small files inline, so it is a genuine independent transport
     * fallback rather than another redirect to the same unreachable raw host.
     */
    private fun fetchFromApi(): Download = downloadJson(
        url = "$GIST_API_URL?t=${System.currentTimeMillis()}",
        transform = { response ->
            JSONObject(response)
                .getJSONObject("files")
                .getJSONObject(CONFIG_FILE_NAME)
                .getString("content")
        },
    )

    private fun downloadJson(url: String, transform: (String) -> String): Download {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        try {
            connection.connectTimeout = 6_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Pragma", "no-cache")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "RBX-Parental-Config")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Gist request returned HTTP $status")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val body = transform(response)
            return Download(body, GistConfigDecoder.decode(body))
        } finally {
            connection.disconnect()
        }
    }

    fun cache(download: Download) {
        preferences.edit().putString(CACHE_KEY, download.body).apply()
    }

    private companion object {
        const val GIST_ID = "845bc56b32859fdb002b981b615144cf"
        const val CONFIG_FILE_NAME = "typography.json"
        const val CONFIG_URL = "https://gist.githubusercontent.com/rjenterprise468-crypto/845bc56b32859fdb002b981b615144cf/raw/typography.json"
        const val GIST_API_URL = "https://api.github.com/gists/$GIST_ID"
        const val CACHE_KEY = "cached_typography_gist_config"
    }
}
