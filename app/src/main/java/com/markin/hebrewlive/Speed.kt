package com.markin.hebrewlive

import org.json.JSONObject
import java.util.Locale

/**
 * The translator's speed over many calls (0.19.0): tokens per second and milliseconds per token of the generation,
 * tokens per forward pass (above 1 when guesses are taken) and the time to the first token (the prompt included).
 * For comparing KleidiAI, the shortlist and the guesses on the phone: the live screen, the call's history and the
 * speed test show the same numbers.
 */
data class Speed(
    val model: String = "",
    val calls: Int = 0,
    val tokens: Int = 0,
    val genMs: Double = 0.0,
    /** Forward passes of the generation; tokens / passes is what the guesses gave. */
    val passes: Int = 0,
    val firstMs: Double = 0.0,
    val promptTokens: Int = 0,
    val promptMs: Double = 0.0,
    /** The switches the calls ran with: KleidiAI, the shortlist mode, guessing, the 1B draft. */
    val kleidiai: Boolean = false,
    val shortlist: String = "",
    val guess: Boolean = false,
    val draft: Boolean = false,
) {
    val tokensPerSecond: Double get() = if (genMs > 0) tokens * 1000.0 / genMs else 0.0
    val msPerToken: Double get() = if (tokens > 0) genMs / tokens else 0.0
    val tokensPerPass: Double get() = if (passes > 0) tokens.toDouble() / passes else 0.0
    val firstTokenMs: Double get() = if (calls > 0) firstMs / calls else 0.0
    val isEmpty: Boolean get() = calls == 0 || tokens == 0

    operator fun plus(s: MtStats): Speed = copy(calls = calls + 1, tokens = tokens + s.tokens, genMs = genMs + s.genMs,
        passes = passes + s.passes, firstMs = firstMs + s.firstTokenMs, promptTokens = promptTokens + s.promptTokens,
        promptMs = promptMs + s.promptMs)

    /** «28 ток/с · 36 мс/токен · 1,4 ток/проход · первый 210 мс» */
    fun line(): String = if (isEmpty) "" else String.format(RU, "%.1f ток/с · %.0f мс/токен · %.2f ток/проход · первый токен %.0f мс",
        tokensPerSecond, msPerToken, tokensPerPass, firstTokenMs)

    /** The switches as words: «KleidiAI вкл, шортлист русский, угадывание вкл». */
    fun switches(): String = listOf("KleidiAI ${if (kleidiai) "вкл" else "выкл"}", "шортлист ${shortlistName(shortlist)}",
        "угадывание ${if (guess) "вкл" else "выкл"}").plus(if (draft) listOf("черновик 1B") else emptyList()).joinToString(", ")

    fun toJson(): JSONObject = JSONObject().apply {
        put("model", model); put("calls", calls); put("tokens", tokens); put("gen_ms", genMs); put("passes", passes)
        put("first_ms", firstMs); put("prompt_tokens", promptTokens); put("prompt_ms", promptMs)
        put("kleidiai", kleidiai); put("shortlist", shortlist); put("guess", guess); put("draft", draft)
        put("tok_per_s", tokensPerSecond); put("ms_per_token", msPerToken); put("tok_per_pass", tokensPerPass); put("first_token_ms", firstTokenMs)
    }

    companion object {
        private val RU = Locale("ru")

        fun shortlistName(mode: String) = when (mode) {
            "off" -> "выкл"
            "ru_en" -> "русский + английский"
            else -> "русский"
        }

        fun fromJson(o: JSONObject?): Speed? = o?.let {
            Speed(it.optString("model"), it.optInt("calls"), it.optInt("tokens"), it.optDouble("gen_ms", 0.0), it.optInt("passes"),
                it.optDouble("first_ms", 0.0), it.optInt("prompt_tokens"), it.optDouble("prompt_ms", 0.0), it.optBoolean("kleidiai"),
                it.optString("shortlist"), it.optBoolean("guess"), it.optBoolean("draft"))
        }
    }
}

/** Speed of the calls since [reset], per model; any thread. */
class SpeedMeter {
    private val byModel = LinkedHashMap<String, Speed>()

    @Synchronized fun reset() = byModel.clear()

    @Synchronized fun add(model: String, s: MtStats, switches: Speed) {
        if (s.tokens <= 0) return
        val now = byModel[model] ?: switches.copy(model = model)
        byModel[model] = now + s
    }

    /** The model with the most calls: the one the screen shows. */
    @Synchronized fun main(): Speed? = byModel.values.maxByOrNull { it.calls }

    @Synchronized fun all(): List<Speed> = byModel.values.toList()
}
