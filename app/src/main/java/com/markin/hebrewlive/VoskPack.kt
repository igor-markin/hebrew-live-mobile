package com.markin.hebrewlive

import android.content.Context
import java.io.File

/**
 * A streaming zipformer recognizer downloaded on the owner's press in the settings, into the app's external models
 * folder (0.32.0: only the other side's English, [EN]; the Russian one for my own speech went with the voice).
 * Sizes and SHA-256 are checked against the Hub's files.
 */
class VoskPack(context: Context, val spec: Spec) {
    /** A streaming recognizer's files on Hugging Face at one revision. */
    class Spec(val folder: String, val revision: String, val base: String, val parts: List<SpeechPack.Part>,
               val encoder: String, val decoder: String, val joiner: String) {
        val size: Long = parts.sumOf { it.size }
    }

    private val FOLDER = spec.folder
    private val REVISION = spec.revision
    private val BASE = spec.base
    private val PARTS = spec.parts
    private val SIZE = spec.size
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
        /**
         * The other side's English (0.25.0): Kroko streaming zipformer en 2025-08-06 (Banafo, community model, CC-BY-SA)
         * as sherpa-onnx packs it. It writes case and punctuation, so cards close at a sentence's end. Checked 06.12 on
         * the Mac at 8 kHz: an answering machine's 10.6 s in 0.2 s, with full stops. Sizes and SHA-256 from the Hub.
         */
        val EN = Spec(
            "kroko-en-2025-08-06", "572aaf4e2e0c603c3fc2a574d096e755a178faa1",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06/resolve/572aaf4e2e0c603c3fc2a574d096e755a178faa1",
            listOf(
                SpeechPack.Part("tokens.txt", 6_310, "396dbeb5f4858875690716084f54e90d339679d0ba3e6b5b584f3d7589254d2d"),
                SpeechPack.Part("joiner.onnx", 336_817, "d406f616736350e2a7df3e39398b78eb2fc1a2ca6973a19d3853fa3227e25b52"),
                SpeechPack.Part("decoder.onnx", 617_488, "455ba38466fce8d5a57e7db68a323b684079ca4d9e1dd93a740d9b2429aae3b1"),
                SpeechPack.Part("encoder.onnx", 70_092_599, "d4881c57449d581e0770fd53fa66c2fdc6cd167d92ece7c715e603defc96d9d4"),
            ), "encoder.onnx", "decoder.onnx", "joiner.onnx",
        )
    }
}
