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
 * A language set (0.20.0, Igor 06.12: «скачивать и удалять наборы языков для Бергамот»): the two models between the
 * language and English, because Mozilla trains every language only with English and Firefox translates through it.
 * Hebrew to Russian takes he→en of the Hebrew set and en→ru of the Russian set. English needs no set.
 */
data class LangPack(val lang: String, val label: String, val files: List<PackFile>,
                    /** Engine settings that differ from Firefox's for Mozilla's models ([BergamotEngine.config]). */
                    val engine: Map<String, String> = emptyMap()) {
    val size: Long get() = files.sumOf { it.size }
    val pairs: Set<String> get() = files.map { it.pair }.toSet()
}

object LangPacks {
    const val CDN = "https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models/"
    /** Our model mirror's release with the big Hebrew model (CC-BY 4.0, Helsinki-NLP OPUS-MT, converted 08.12). */
    const val MIRROR = "https://github.com/igor-markin/tirgum-models/releases/download/models-v3-heen-big/"

    /** he↔en 1.0 (tiny, the only Hebrew models). */
    val HE = LangPack("he", "Иврит", listOf(
        PackFile("heen", "model.bin", "eb972efb-b367-4196-b695-ff7dc92272a6.bin", 17_141_051L, "7291cab3ec483b8cf524da96201fe947dca8c550132be21a06badeb946b5c079"),
        PackFile("heen", "lex.bin", "f565a912-e45d-476c-a94d-c69ec0224b25.bin", 4_636_028L, "427c88732cb93b28d2a947cace79f62aabceb7d6f4438516e85994b14a73b68e"),
        PackFile("heen", "vocab.spm", "b8975592-4c98-4b56-8111-83125b8200d1.spm", 845_177L, "45f5d413b9208c5f24340ab0e20a63604a572784d289baa2d788deea946f79a2"),
        PackFile("enhe", "model.bin", "507ad0e2-1a10-419f-867c-04bb09c4566b.bin", 17_141_051L, "e37ac6e6f131704c85deb94a657aa20afbb44db2879f44aec9c33a34f4467587"),
        PackFile("enhe", "lex.bin", "31eb1832-fdd0-41f2-91f6-355866dd4232.bin", 3_066_048L, "8795f4c5e19b4a196c9ed394c275a28a09e5ddbbf47ae16faa4446bf2b8bc7d9"),
        PackFile("enhe", "vocab.spm", "bf209be5-23fb-476e-91dc-ad902de664a1.spm", 845_017L, "672b334afa84011200fdaee02c2fc7810910c35ae9ea7619be073c851703ce9e"),
    ))

    /**
     * en→ru 2.1 (the Android build Firefox takes on a phone; measured 06.12 on 376 phrases), the app's en→ru up to
     * 0.25.3. Its files stay in `bergamot/enru` (deleted only on Igor's yes): the translator uses them until 3.0 is here.
     */
    val ENRU_21 = listOf(
        PackFile("enru", "model.bin", "db6b48bb-b563-4ea1-bbf4-b033fa9cc482.bin", 31_561_787L, "184cb5cda528eeefc0f75f5d0035d787b71d74af135e3c5608d01ae02ecfb920"),
        PackFile("enru", "lex.bin", "e88cc45c-0e0b-45d3-a957-8d1ba3a9b5aa.bin", 2_774_540L, "4d91839726b960e70b6d05c53d0cffd16262832b1c0e1ea99d66f412dcc6a239"),
        PackFile("enru", "vocab.spm", "568807dd-9620-4c4d-a0b5-d651d64c0ab0.spm", 904_455L, "56ee63e14e8cb926c394242adc3ed7cc602644c3d33058cff2ce2959d52a6258"),
    )

    /**
     * en→ru 3.0 (0.25.4, Igor 07.12: «перейти на 3.0 для en-ru»): in the registry v2 «3.0 base», the desktop build;
     * its files are the same as «2.0» of the old registry (base, 43 MB), so they come from there unpacked. Folder
     * `bergamot/enru30`, so 2.1 stays.
     */
    val ENRU_30 = listOf(
        PackFile("enru", "model.bin", "a6257317-71eb-4ca0-83ce-279c77f7b613.bin", 42_992_955L, "0ef9a209c5edc46692750e7505b3695655b1c7c3ec73058b641201ef18c481ce", "enru30"),
        PackFile("enru", "lex.bin", "bec0fc43-6cb1-4e63-a37f-7f6653fdda77.bin", 2_768_468L, "3587f93c10c1d457f874c2ba7ff4d5e2686fdaf7f3fd179cfefeacab3c6990b9", "enru30"),
        PackFile("enru", "vocab.spm", "fcd0f93e-defa-4990-9592-370fb368e81d.spm", 904_455L, "56ee63e14e8cb926c394242adc3ed7cc602644c3d33058cff2ce2959d52a6258", "enru30"),
    )

    /** en→ru 3.0 and ru→en 2.1 (in the registry v2 «3.1», the same files). */
    val RU = LangPack("ru", "Русский", ENRU_30 + listOf(
        PackFile("ruen", "model.bin", "20260901210056--9781ee2a-d15e-4fe8-893d-687193373fff--37b65106-c6cd-4ed2-a28e-3acd72725429.bin", 31_561_787L, "aa0efa194b3dbd2da129ba0b8db8ef139126cb0914e57072f62061294746f1e2"),
        PackFile("ruen", "lex.bin", "20260901210100--fd808a7b-0081-427d-83a5-7043bdd97a87--215ca362-0436-495d-b89d-542187b696cb.bin", 4_397_908L, "c944e753f298bbdf6506388de7257fb48cbd12c83e2807e2c284fc323771895b"),
        PackFile("ruen", "vocab.spm", "20260901210058--222363ca-4a98-48a9-9162-65acdffc2572--ba370dc8-709d-42cd-b68c-83b912bd3e38.spm", 952_371L, "de8af5f87e231ee4016cec4bb482e6b584cb1ca34dcb624fc7b8398f25bb35df"),
    ))

    /**
     * Hebrew to English with OPUS-MT big (Helsinki-NLP, CC-BY 4.0), Igor 08.12: «переключатель», beside Mozilla's tiny
     * he→en. Downloaded on its own, not needed for a call; [LiveSettings.heModel] chooses it. Its files are OPUS-MT's
     * converted for Bergamot: no shortlist, a source and a target vocab (srcvocab.spm, trgvocab.spm), int8 without
     * alphas (gemm-precision int8shiftAll). From our mirror's release, not Mozilla's server. 08.12 on x86, one thread:
     * about 20 times slower than tiny.
     */
    val HE_BIG: LangPack? = LangPack("he-big", "Иврит, точная модель", listOf(
        PackFile(HE_BIG_PAIR, "model.bin", "heen-opus-big-model.bin", 238_948_782L, "bda8b3d537f33969de7bbc032d84da95844b0e050eac75c5ca44224a78566a61", base = MIRROR),
        PackFile(HE_BIG_PAIR, "srcvocab.spm", "heen-opus-big-src.spm", 1_512_632L, "3e3ef6cc5084bc0acef70d9f737ffbff230035c12d9bf41c350d7c5e6044b766", base = MIRROR),
        PackFile(HE_BIG_PAIR, "trgvocab.spm", "heen-opus-big-trg.spm", 1_512_632L, "e18d42745a1a6ff4c71f9b00ca8897c00dad71b17478514067e0c8c3f7ce5639", base = MIRROR),
    ), engine = mapOf("gemm-precision" to "int8shiftAll"))

    /** The direction of the big Hebrew model, beside «heen». */
    const val HE_BIG_PAIR = "heen-big"

    val ALL = listOfNotNull(HE, RU, HE_BIG)

    /** The directions as the screen «О моделях» names them (versions from the registries read 07.12.2026). */
    val INFO = listOf(
        PairInfo("heen", "1.0", "3.0 (те же файлы)", "tiny"),
        PairInfo("enhe", "1.0", "3.0 (те же файлы)", "tiny"),
        PairInfo("enru", "3.0", "3.0", "base"),
        PairInfo("ruen", "2.1", "3.1 (те же файлы)", "tiny"),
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
    /** The folder of the language models of 0.19 and before (MiLMMT, Gemma): only cleared out now. */
    private val oldFolder: File = File(context.getExternalFilesDir(null), "models")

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

    private fun whole(files: List<PackFile>) = files.all { file(it).let { f -> f.isFile && f.length() == it.size } }

    /**
     * The Russian set of 0.25.3 (en→ru 2.1, ru→en 2.1) is here and en→ru 3.0 is not yet: the translator keeps working
     * with 2.1 until 3.0 is downloaded (0.25.4).
     */
    fun olderRu(): Boolean = !isReady(LangPacks.RU) && whole(LangPacks.ENRU_21) && whole(LangPacks.RU.files.filter { it.pair == "ruen" })

    /** The set is ready, or (Russian) its older files are, which the translator uses meanwhile. */
    fun usable(p: LangPack): Boolean = isReady(p) || (p == LangPacks.RU && olderRu())

    /** The folder of each direction whose model is here (en→ru 2.1's while 3.0 is missing). */
    fun dirs(): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        for (p in ready()) for (f in p.files) out[f.pair] = dir(f.folder)
        if (olderRu()) { out["enru"] = dir("enru"); out["ruen"] = dir("ruen") }
        // en→ru 2.1 beside 3.0: the translator's second try when 3.0 loses a digit (П21 of the log review 07.12)
        else if (isReady(LangPacks.RU) && whole(LangPacks.ENRU_21)) out[BergamotEngine.ENRU_SPARE] = dir("enru")
        return out
    }

    /** The version of en→ru the translator loads now (for the screen and the journal). */
    fun enruVersion(): String? = when {
        isReady(LangPacks.RU) -> "3.0"
        olderRu() -> "2.1"
        else -> null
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
    fun usedBytes(): Long = LangPacks.ALL.sumOf { downloadedBytes(it) } + if (whole(LangPacks.ENRU_21)) LangPacks.ENRU_21.sumOf { it.size } else 0L

    // ---- Files of the language models of 0.19 and before (MiLMMT-1B/4B, Gemma; 1–5 GB each) ----

    fun oldFiles(): List<File> = oldFolder.listFiles()?.filter { it.isFile }.orEmpty()

    /** Deletes [oldFiles]; returns the bytes freed. Only on the owner's press of the button. */
    fun deleteOld(): Long {
        var freed = 0L
        for (f in oldFiles()) {
            val bytes = f.length()
            if (f.delete()) freed += bytes
        }
        oldFolder.delete()
        return freed
    }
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
