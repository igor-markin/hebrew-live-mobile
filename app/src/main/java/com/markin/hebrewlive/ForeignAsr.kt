package com.markin.hebrewlive

import com.markin.hebrewlive.live.Heard
import org.json.JSONObject
import java.io.File

/** JNI bridge to the sherpa-onnx C API for the English/Russian recognizer (app/src/main/cpp/foreign_jni.cpp). */
object NativeForeign {
    init {
        System.loadLibrary("hebrewforeign")
    }

    external fun loadError(): String
    external fun create(encoder: String, decoder: String, joiner: String, tokens: String, threads: Int): Long
    /** UTF-8 JSON: text, tokens, timestamps, ys_log_probs. */
    external fun decode(handle: Long, samples: FloatArray): ByteArray
    external fun destroy(handle: Long)
}

/** NeMo Parakeet TDT 0.6B v3 (int8) from the language pack: English, Russian and 23 other European languages. */
class ForeignAsr(folder: File, threads: Int = 2) : AutoCloseable {
    private val handle: Long = NativeForeign.create(
        File(folder, "encoder.int8.onnx").path, File(folder, "decoder.int8.onnx").path,
        File(folder, "joiner.int8.onnx").path, File(folder, "tokens.txt").path, threads,
    )

    init {
        if (handle == 0L) throw IllegalStateException("Модель английского и русского не загрузилась: ${NativeForeign.loadError().ifEmpty { "ошибка sherpa-onnx" }}")
    }

    private val lock = Any()
    @Volatile private var closed = false

    fun recognize(samples: FloatArray): Heard = synchronized(lock) {
        if (closed || samples.isEmpty()) return Heard.EMPTY
        parse(String(NativeForeign.decode(handle, samples), Charsets.UTF_8))
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            NativeForeign.destroy(handle)
        }
    }

    companion object {
        fun parse(json: String): Heard {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return Heard.EMPTY
            fun floats(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optDouble(it).toFloat() } } ?: emptyList()
            val tokens = o.optJSONArray("tokens")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
            return Heard(o.optString("text"), tokens, floats("timestamps"), floats("ys_log_probs"))
        }
    }
}
