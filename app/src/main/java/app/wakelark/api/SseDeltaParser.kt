package app.wakelark.api

import org.json.JSONObject

/**
 * Pure JSON parsing for `response.output_text.delta` SSE payloads — testable without OkHttp.
 */
object SseDeltaParser {

    /**
     * Extracts a text chunk from the `delta` field of a response.output_text.delta JSON body.
     * Returns null if the payload has no usable text chunk.
     */
    fun parseOutputTextDeltaJson(data: String): String? {
        val json = JSONObject(data)
        val deltaVal = json.opt("delta") ?: return null

        if (deltaVal is JSONObject) {
            val contentArr = deltaVal.optJSONArray("content")
            if (contentArr != null && contentArr.length() > 0) {
                val item = contentArr.optJSONObject(0)
                if (item?.optString("type") == "output_text") {
                    return item.getString("text").takeIf { it.isNotBlank() }
                }
            }
            return null
        }

        // Plain string delta (must be after JSONObject — String is final)
        return when (deltaVal) {
            is String -> deltaVal.takeIf { it.isNotBlank() }
            else -> deltaVal.toString().takeIf { it.isNotBlank() }
        }
    }
}
