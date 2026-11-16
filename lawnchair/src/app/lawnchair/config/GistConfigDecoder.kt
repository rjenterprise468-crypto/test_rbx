package app.lawnchair.config

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal object GistConfigDecoder {
    fun decode(payload: String): JSONObject {
        val reader = JSONTokener(payload.removePrefix("\uFEFF"))
        val config = reader.nextValue()
        if (config !is JSONObject || reader.nextClean() != '\u0000') {
            throw JSONException("Expected a single JSON configuration object")
        }
        return config
    }
}
