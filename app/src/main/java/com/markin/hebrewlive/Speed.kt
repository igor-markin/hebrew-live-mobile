package com.markin.hebrewlive

import org.json.JSONObject
import java.util.Locale

/**
 * The phone's own translator's speed over a call: how many translations, the words they wrote and the time they
 * took. Only read now (0.38.0: the Mac translates): the history of calls of 0.19 to 0.37 shows it. Calls of 0.19 and
 * before (MiLMMT) were saved with more fields: they are read and ignored.
 */
data class Speed(
    val model: String = "",
    val calls: Int = 0,
    val tokens: Int = 0,
    val genMs: Double = 0.0,
    /** The slowest call. */
    val maxMs: Double = 0.0,
) {
    val msPerCall: Double get() = if (calls > 0) genMs / calls else 0.0
    val isEmpty: Boolean get() = calls == 0

    /** «12 мс на перевод (до 40 мс), 85 переводов» */
    fun line(): String = if (isEmpty) "" else String.format(RU, "%.0f мс на перевод (до %.0f мс), переводов: %d", msPerCall, maxMs, calls)

    fun toJson(): JSONObject = JSONObject().apply {
        put("model", model); put("calls", calls); put("tokens", tokens); put("gen_ms", genMs); put("max_ms", maxMs)
        put("ms_per_call", msPerCall)
    }

    companion object {
        private val RU = Locale("ru")

        fun fromJson(o: JSONObject?): Speed? = o?.let {
            Speed(it.optString("model"), it.optInt("calls"), it.optInt("tokens"), it.optDouble("gen_ms", 0.0), it.optDouble("max_ms", 0.0))
        }
    }
}
