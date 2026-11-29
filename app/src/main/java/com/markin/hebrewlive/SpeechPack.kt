package com.markin.hebrewlive

import android.content.Context
import java.io.File

/**
 * The language pack: the recognizer for English and Russian in a call (NeMo Parakeet TDT 0.6B v3, int8, from
 * csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8, CC BY 4.0). Downloaded on the owner's press in the
 * settings (Igor 28.11: «Отдельно, кнопкой в настройках»), into the app's external models folder.
 */
class SpeechPack(context: Context) {
    class Part(val name: String, val size: Long, val sha256: String)

    val folder: File = File(File(context.getExternalFilesDir(null), "models"), FOLDER)
    private val verified = File(folder, "pack.verified")

    @Volatile var cancelled = false

    fun isReady(): Boolean = verified.isFile && PARTS.all { File(folder, it.name).let { f -> f.isFile && f.length() == it.size } }

    fun downloadedBytes(): Long = PARTS.sumOf { p ->
        val f = File(folder, p.name)
        if (f.isFile) f.length() else File(folder, p.name + ".part").let { if (it.isFile) it.length() else 0L }
    }

    /** Downloads every file with resume and checks it. `progress(done, total)` over the whole pack. */
    fun download(progress: (Long, Long) -> Unit) {
        cancelled = false
        folder.mkdirs()
        var before = 0L
        for (p in PARTS) {
            val dest = File(folder, p.name)
            if (!(dest.isFile && dest.length() == p.size)) {
                val base = before
                progress(base + (File(folder, p.name + ".part").takeIf { it.isFile }?.length() ?: 0L), SIZE)
                Downloads.fetch("$BASE/${p.name}", p.size, p.sha256, dest, { cancelled }) { done, _ -> progress(base + done, SIZE) }
            }
            before += p.size
        }
        verified.writeText(REVISION)
    }

    /** Deletes the pack; returns the bytes freed. Only on the owner's press. */
    fun delete(): Long {
        var freed = 0L
        folder.listFiles()?.forEach { f -> freed += f.length(); f.delete() }
        folder.delete()
        return freed
    }

    companion object {
        const val FOLDER = "parakeet-tdt-0.6b-v3-int8"
        const val REVISION = "ed5d745623472f97cfc2e6c2916ee248798fc5a8"
        const val BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/$REVISION"
        val PARTS = listOf(
            Part("tokens.txt", 93_939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
            Part("decoder.int8.onnx", 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
            Part("joiner.int8.onnx", 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
            Part("encoder.int8.onnx", 652_282_294, "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
        )
        val SIZE = PARTS.sumOf { it.size }
    }
}
