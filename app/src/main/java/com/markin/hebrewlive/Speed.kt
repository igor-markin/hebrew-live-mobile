package com.markin.hebrewlive

import org.json.JSONObject
import java.util.Locale

/**
 * The translator's speed over many calls: how many translations, the words they wrote and the time they took. The
 * live screen and the call's history show the same numbers. Calls of 0.19 and before (MiLMMT) were saved with more
 * fields: they are read and ignored.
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

    operator fun plus(s: MtStats): Speed = copy(calls = calls + 1, tokens = tokens + s.tokens, genMs = genMs + s.genMs,
        maxMs = maxOf(maxMs, s.genMs))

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

/** Speed of the calls since [reset], per model; any thread. */
class SpeedMeter {
    private val byModel = LinkedHashMap<String, Speed>()

    @Synchronized fun reset() = byModel.clear()

    @Synchronized fun add(model: String, s: MtStats) {
        if (s.genMs <= 0) return
        val now = byModel[model] ?: Speed(model = model)
        byModel[model] = now + s
    }

    /** The model with the most calls: the one the screen shows. */
    @Synchronized fun main(): Speed? = byModel.values.maxByOrNull { it.calls }

    @Synchronized fun all(): List<Speed> = byModel.values.toList()
}
