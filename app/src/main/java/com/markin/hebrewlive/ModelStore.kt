package com.markin.hebrewlive

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The translation model lives outside the APK, in the app's own external folder, so it can be
 * downloaded by the app or copied with `adb push` (android/README.md).
 */
class ModelStore(context: Context) {
    val folder: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    val file = File(folder, FILE_NAME)
    private val part = File(folder, "$FILE_NAME.part")
    private val verified = File(folder, "$FILE_NAME.verified")

    @Volatile
    var cancelled = false

    fun isReady(): Boolean = file.isFile && file.length() == SIZE && verified.isFile

    /** A copied file of the right size that has not been checked yet. */
    fun needsCheck(): Boolean = file.isFile && file.length() == SIZE && !verified.isFile

    fun partialBytes(): Long = if (part.isFile) part.length() else 0L

    /** Checks the SHA-256 of a present file. `progress(done, total)`. */
    fun verify(progress: (Long, Long) -> Unit): Boolean {
        val ok = Downloads.sha256(file, progress) == SHA256
        if (ok) verified.writeText(SHA256) else verified.delete()
        return ok
    }

    /** Downloads Q8_0 with resume, then checks SHA-256. Throws on failure. */
    fun download(progress: (Long, Long) -> Unit) {
        cancelled = false
        Downloads.fetch(URL_STRING, SIZE, SHA256, file, { cancelled }, progress)
        verified.writeText(SHA256)
    }

    // ---- Files of earlier versions (MiLMMT-4B, Gemma, the NPU build, MiLMMT-1B Q4_0) ----

    private val kept get() = setOf(file, part, verified).map { it.name }.toSet()

    /** Files in the models folder that this version does not use. */
    fun oldFiles(): List<File> = folder.listFiles()?.filter { it.isFile && it.name !in kept }.orEmpty()

    /** Deletes [oldFiles]; returns the bytes freed. Only on the owner's press of the button. */
    fun deleteOld(): Long {
        var freed = 0L
        for (f in oldFiles()) {
            val bytes = f.length()
            if (f.delete()) freed += bytes
        }
        return freed
    }

    companion object {
        // Pinned revision of mradermacher/MiLMMT-46-1B-v1.0-GGUF (static quants of xiaomi-research/MiLMMT-46-1B-v1.0).
        const val REVISION = "34df5efbe6592773ec168cc7b307728c08623472"
        const val FILE_NAME = "MiLMMT-46-1B-v1.0.Q8_0.gguf"
        const val SIZE = 1_069_305_536L
        const val SHA256 = "e813418992ee1eae0d2859ca1a610b31ad19577078803aed4124dc9518f84b22"
        const val URL_STRING =
            "https://huggingface.co/mradermacher/MiLMMT-46-1B-v1.0-GGUF/resolve/$REVISION/$FILE_NAME"
    }
}

/** Resumable, checked downloads of model files. */
object Downloads {
    /** Resumable download into `dest` through `dest.part`, checked against `sha`. */
    fun fetch(url: String, size: Long, sha: String, dest: File, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val part = File(dest.parentFile, dest.name + ".part")
        var have = if (part.isFile) part.length() else 0L
        if (have > size) {
            part.delete()
            have = 0
        }
        if (have < size) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = connection.responseCode
            if (code != 200 && code != 206) throw IllegalStateException("Сервер ответил $code")
            if (code == 200) have = 0  // no resume support: start over
            progress(have, size)
            connection.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var last = 0L
                    while (true) {
                        if (cancelled()) throw InterruptedException("Остановлено")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        have += read
                        if (have - last > 8L shl 20) {
                            last = have
                            progress(have, size)
                        }
                    }
                }
            }
            connection.disconnect()
        }
        if (part.length() != size) throw IllegalStateException("Скачано ${part.length()} из $size байт")
        val digest = sha256(part, progress)
        if (digest != sha) {
            part.delete()
            throw IllegalStateException("Контрольная сумма не совпала, файл удалён")
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IllegalStateException("Не удалось переименовать файл")
    }

    fun sha256(f: File, progress: (Long, Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(f, "r").use { raf ->
            val buffer = ByteArray(4 shl 20)
            var done = 0L
            while (true) {
                val read = raf.read(buffer)
                if (read < 0) break
                md.update(buffer, 0, read)
                done += read
                if (done % (256L shl 20) < buffer.size) progress(done, f.length())
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
