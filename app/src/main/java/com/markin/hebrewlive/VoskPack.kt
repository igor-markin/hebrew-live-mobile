package com.markin.hebrewlive

import android.content.Context
import java.io.File

/**
 * Recognizer of my own Russian speech in a call (0.22, Igor 06.12 12:11: «Vosk small, 29 МБ»): Vosk small streaming
 * Russian (alphacep/vosk-model-small-streaming-ru, Apache 2.0) as sherpa-onnx streaming zipformer
 * (csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16). Downloaded on the owner's press in the
 * settings, into the app's external models folder. Sizes and SHA-256 checked 06.12 against the release archive.
 */
class VoskPack(context: Context) {
    val folder: File = File(File(context.getExternalFilesDir(null), "models"), FOLDER)
    private val verified = File(folder, "pack.verified")

    @Volatile var cancelled = false

    fun file(name: String) = File(folder, name)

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
        const val FOLDER = "vosk-small-ru-2025-08-16"
        const val REVISION = "31fa603e4f31279c6e1f7600fed13dc4312663ab"
        const val BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16/resolve/$REVISION"
        val PARTS = listOf(
            SpeechPack.Part("tokens.txt", 6_388, "93bbbc0bae6b78c0bbb743d4aa9fded3bb5ff3aac5f0200e3a769a5a05e0fdf6"),
            SpeechPack.Part("joiner.int8.onnx", 259_417, "b55784b071ab7512eab4c7c44e4f5478284ef33c83562cc6a249b972515a31e5"),
            SpeechPack.Part("decoder.onnx", 2_093_080, "89b3088a9e20e1ef7f2e85ce1a3478afe6a9c4ac57369cabcc4beb8e95328ea0"),
            SpeechPack.Part("encoder.int8.onnx", 26_214_060, "e0db705e94ec35d803b1df4f40cda23d064e1142977c80ab288430b109777a9d"),
        )
        val SIZE = PARTS.sumOf { it.size }
    }
}
