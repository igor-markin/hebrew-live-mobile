package com.markin.hebrewlive

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * One file of a Bergamot model (Firefox's translator): the Remote Settings attachment Firefox downloads, its size and
 * SHA-256 as Mozilla publishes them (records read 06.12.2026). `pair` is the direction, «heen» is Hebrew to English.
 */
data class PackFile(val pair: String, val name: String, val attachment: String, val size: Long, val sha256: String,
                    val folder: String = pair, val base: String = LangPacks.CDN) {
    val url: String get() = base + attachment
}

/**
 * What the screen «О моделях» shows of one direction (0.25.4): Mozilla's version and the name the same files have in
 * Firefox's newer registry `translations-models-v2` (checked 07.12.2026 by SHA-256 of the unpacked files).
 */
data class PairInfo(val pair: String, val version: String, val v2: String, val kind: String)

/**
 * A set of translation models, downloaded and deleted as one (0.20.0, Igor 06.12: «скачивать и удалять наборы языков
 * для Бергамот»). Since 0.32.0 the app translates text only; since 0.32.2 (Igor 11.12: «убери big») it keeps two sets:
 * Hebrew to English tiny (the drafts and the final text) and English to Russian 3.0, the second leg of the pivot.
 */
data class LangPack(val lang: String, val label: String, val files: List<PackFile>,
                    /** Engine settings that differ from Firefox's for Mozilla's models ([BergamotEngine.config]). */
                    val engine: Map<String, String> = emptyMap()) {
    val size: Long get() = files.sumOf { it.size }
    val pairs: Set<String> get() = files.map { it.pair }.toSet()
}

object LangPacks {
    const val CDN = "https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models/"
    /** he→en 1.0 (tiny): the translation of a Hebrew sentence on the screen, draft and final (0.32.2: no bigger model). */
    val HE = LangPack("he", "Иврит → английский", listOf(
        PackFile("heen", "model.bin", "eb972efb-b367-4196-b695-ff7dc92272a6.bin", 17_141_051L, "7291cab3ec483b8cf524da96201fe947dca8c550132be21a06badeb946b5c079"),
        PackFile("heen", "lex.bin", "f565a912-e45d-476c-a94d-c69ec0224b25.bin", 4_636_028L, "427c88732cb93b28d2a947cace79f62aabceb7d6f4438516e85994b14a73b68e"),
        PackFile("heen", "vocab.spm", "b8975592-4c98-4b56-8111-83125b8200d1.spm", 845_177L, "45f5d413b9208c5f24340ab0e20a63604a572784d289baa2d788deea946f79a2"),
    ))

    /**
     * en→ru 3.0 (0.25.4, Igor 07.12: «перейти на 3.0 для en-ru»): in the registry v2 «3.0 base», the desktop build;
     * its files are the same as «2.0» of the old registry (base, 43 MB), so they come from there unpacked. Folder
     * `bergamot/enru30`. The second leg of Hebrew to Russian and the only leg of an English call.
     */
    val RU = LangPack("ru", "Английский → русский", listOf(
        PackFile("enru", "model.bin", "a6257317-71eb-4ca0-83ce-279c77f7b613.bin", 42_992_955L, "0ef9a209c5edc46692750e7505b3695655b1c7c3ec73058b641201ef18c481ce", "enru30"),
        PackFile("enru", "lex.bin", "bec0fc43-6cb1-4e63-a37f-7f6653fdda77.bin", 2_768_468L, "3587f93c10c1d457f874c2ba7ff4d5e2686fdaf7f3fd179cfefeacab3c6990b9", "enru30"),
        PackFile("enru", "vocab.spm", "fcd0f93e-defa-4990-9592-370fb368e81d.spm", 904_455L, "56ee63e14e8cb926c394242adc3ed7cc602644c3d33058cff2ce2959d52a6258", "enru30"),
    ))

    val ALL = listOf(HE, RU)

    /** The directions as the screen «О моделях» names them (versions from the registries read 07.12.2026). */
    val INFO = listOf(
        PairInfo("heen", "1.0", "3.0 (те же файлы)", "tiny"),
        PairInfo("enru", "3.0", "3.0", "base"),
    )

    fun byLang(lang: String): LangPack? = ALL.firstOrNull { it.lang == lang }

    /** The sets a translation from `from` to `to` needs (through English). */
    fun needed(from: String, to: String): List<LangPack> = listOf(from, to).filter { it != "en" }.distinct().mapNotNull { byLang(it) }

    /** The sets the live translation of a call (Hebrew to Russian) needs. */
    val LIVE: List<LangPack> get() = needed("he", "ru")
}

/**
 * The language sets live outside the APK, in the app's external folder (bergamot/<pair>/), downloaded by the app from
 * Mozilla's server and checked (SHA-256). A set is ready when all its files are there with their size and its
 * `<lang>.verified` mark is written.
 */
class ModelStore(context: Context) {
    val folder: File = File(context.getExternalFilesDir(null), "bergamot").apply { mkdirs() }

    /** Download in progress, by language; set `true` in [cancelled] to stop it. */
    val cancelled = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun dir(folderName: String) = File(folder, folderName)
    fun file(f: PackFile) = File(dir(f.folder), f.name)
    private fun part(f: PackFile) = File(dir(f.folder), f.name + ".part")
    private fun mark(p: LangPack) = File(folder, p.lang + ".verified")

    fun isReady(p: LangPack): Boolean = mark(p).isFile && p.files.all { file(it).let { f -> f.isFile && f.length() == it.size } }

    fun ready(): List<LangPack> = LangPacks.ALL.filter { isReady(it) }

    /** The directions whose models are here. */
    fun pairs(): Set<String> = dirs().keys

    /** The folder of each direction whose model is here. */
    fun dirs(): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        for (p in ready()) for (f in p.files) out[f.pair] = dir(f.folder)
        return out
    }

    /** Bytes of the set already here (whole files and unfinished ones). */
    fun downloadedBytes(p: LangPack): Long = p.files.sumOf { f ->
        file(f).let { if (it.isFile && it.length() == f.size) f.size else 0L } + part(f).let { if (it.isFile) it.length() else 0L }
    }

    /** Downloads the set's files (each resumable and checked) and marks it ready. Throws on failure. */
    fun download(p: LangPack, progress: (Long, Long) -> Unit) {
        cancelled[p.lang] = false
        mark(p).delete()
        var before = 0L
        for (f in p.files) {
            val dest = file(f)
            dest.parentFile!!.mkdirs()
            if (!(dest.isFile && dest.length() == f.size && Downloads.sha256(dest) { _, _ -> } == f.sha256)) {
                val base = before
                Downloads.fetch(f.url, f.size, f.sha256, dest, { cancelled[p.lang] == true }) { done, _ -> progress(base + done, p.size) }
            }
            before += f.size
            progress(before, p.size)
        }
        mark(p).writeText(p.files.joinToString("\n") { "${it.pair}/${it.name} ${it.sha256}" })
    }

    /** Deletes the set's files; returns the bytes freed. Only on the owner's press. */
    fun delete(p: LangPack): Long {
        mark(p).delete()
        var freed = 0L
        for (f in p.files) for (x in listOf(file(f), part(f))) {
            val bytes = x.length()
            if (x.isFile && x.delete()) freed += bytes
        }
        for (name in p.files.map { it.folder }.toSet()) dir(name).delete()   // only if empty
        return freed
    }

    /** Bytes the language sets take now. */
    fun usedBytes(): Long = LangPacks.ALL.sumOf { downloadedBytes(it) }
}

/** Resumable, checked downloads. */
object Downloads {
    /** Resumable download into `dest` through `dest.part`, checked against `sha`. `progress(done, size)`. */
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
                    val buffer = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        if (cancelled()) throw InterruptedException("Остановлено")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        have += read
                        if (have - last > 1L shl 20) {
                            last = have
                            progress(have, size)
                        }
                    }
                }
            }
            connection.disconnect()
        }
        if (part.length() != size) throw IllegalStateException("Скачано ${part.length()} из $size байт")
        if (sha256(part) { _, _ -> } != sha) {
            part.delete()
            throw IllegalStateException("Контрольная сумма не совпала, файл удалён")
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IllegalStateException("Не удалось переименовать файл")
    }

    fun sha256(f: File, progress: (Long, Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(f, "r").use { raf ->
            val buffer = ByteArray(1 shl 20)
            var done = 0L
            while (true) {
                val read = raf.read(buffer)
                if (read < 0) break
                md.update(buffer, 0, read)
                done += read
            }
            progress(done, f.length())
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
