package com.markin.hebrewlive

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * One model of the catalog (0.19.0): a GGUF file at a pinned Hugging Face revision, its size and SHA-256, and the
 * task it is for. A new model is a new line in [Catalog.ALL], no other code.
 */
data class ModelSpec(
    val id: String,
    /** As the settings show it. */
    val label: String,
    /** "mt": MiLMMT, the translator's prompt (Translator.plainPrompt); "llm": an instruction model (the call's summary). */
    val kind: String,
    /** The tasks it may be chosen for: "live", "second", "summary". */
    val tasks: Set<String>,
    val repo: String,
    val revision: String,
    val file: String,
    val size: Long,
    val sha256: String,
    /** One line for the settings: why this one. */
    val note: String = "",
    /** Measured and not chosen (Igor 30.11: «много лишних моделей»): the settings show it only once it is on the phone. */
    val spare: Boolean = false,
) {
    val url: String get() = "https://huggingface.co/$repo/resolve/$revision/$file"
    val isTranslator: Boolean get() = kind == "mt"
}

object Catalog {
    /** The tasks, in the order the settings show them, and since which version each one runs. */
    val TASKS = listOf("live", "second", "summary")

    fun taskTitle(task: String) = when (task) {
        "live" -> "Перевод во время звонка"
        "second" -> "Второй перевод после звонка"
        else -> "Разбор звонка"
    }

    /** What the task does now; empty when it already runs. */
    fun taskLater(task: String) = when (task) {
        "summary" -> "Заработает в 0.19.2. Сейчас можно только скачать модель."
        else -> ""
    }

    // Revisions pinned 30.11.2026; sizes and SHA-256 from the Hugging Face API (LFS oid) of that revision.
    val ALL = listOf(
        ModelSpec("milmmt-1b-q8", "MiLMMT-1B 8 бит", "mt", setOf("live", "second"),
            "mradermacher/MiLMMT-46-1B-v1.0-GGUF", "34df5efbe6592773ec168cc7b307728c08623472",
            "MiLMMT-46-1B-v1.0.Q8_0.gguf", 1_069_305_536L, "e813418992ee1eae0d2859ca1a610b31ad19577078803aed4124dc9518f84b22",
            "55,1 chrF++, 0,35 с на фразу (Mac, 30.11)"),
        ModelSpec("milmmt-4b-q4km", "MiLMMT-4B Q4_K_M", "mt", setOf("live", "second"),
            "mradermacher/MiLMMT-46-4B-v1.0-GGUF", "3d05b58ace3d89a89af0574cdc49c84567f33969",
            "MiLMMT-46-4B-v1.0.Q4_K_M.gguf", 2_489_893_152L, "25424cbb5423afaa22b1b53bfb3d8aa116cfd84b5f8dcfa82363bfb3c4221ddf",
            "62,0 chrF++ (+6,9 к 1B), 0,70 с на фразу (Mac, 30.11)"),
        ModelSpec("milmmt-4b-q6k", "MiLMMT-4B Q6_K", "mt", setOf("live", "second"),
            "mradermacher/MiLMMT-46-4B-v1.0-GGUF", "3d05b58ace3d89a89af0574cdc49c84567f33969",
            "MiLMMT-46-4B-v1.0.Q6_K.gguf", 3_190_739_232L, "056d0c29d132a8f77a791720e8032b252c1d4af3c5696a132aaf85416c4fc00b",
            "61,8 chrF++: не лучше Q4_K_M, файл больше (Mac, 30.11)", spare = true),
        ModelSpec("gemma4-e4b-q4km", "Gemma 4 E4B Q4_K_M", "llm", setOf("summary", "second"),
            "unsloth/gemma-4-E4B-it-GGUF", "bfc15c382204943c3a8fff0c750b94ae2364d7a3",
            "gemma-4-E4B-it-Q4_K_M.gguf", 4_977_171_584L, "85a896a047553e842f25297ee5b031d64ff30147d9c4af17b1e4b394cd1fab87",
            "разбор: полнота фактов 85 %, 13 с на звонок; перевод: 62,1 chrF++, как 4B (Mac, 30.11)"),
        ModelSpec("gemma4-e2b-q4km", "Gemma 4 E2B Q4_K_M", "llm", setOf("summary"),
            "unsloth/gemma-4-E2B-it-GGUF", "0314792d7f1f7e229411f620751375812bb9faf2",
            "gemma-4-E2B-it-Q4_K_M.gguf", 3_106_738_272L, "740185b21d22ceb83a11c3aa62ad5842ef32c70f6096d756bbee85a1e4ec34b8",
            "для слабого телефона: 72 %, 7,6 с (Mac, 30.11)", spare = true),
        ModelSpec("qwen35-4b-q4km", "Qwen3.5-4B Q4_K_M", "llm", setOf("summary"),
            "unsloth/Qwen3.5-4B-GGUF", "e87f176479d0855a907a41277aca2f8ee7a09523",
            "Qwen3.5-4B-Q4_K_M.gguf", 2_740_937_888L, "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
            "запасная: 80 %, иногда выдумывает адреса (Mac, 30.11)", spare = true),
    )

    /** The model each task starts with (the plan of 30.11). */
    val DEFAULTS = mapOf("live" to "milmmt-1b-q8", "second" to "milmmt-4b-q4km", "summary" to "gemma4-e4b-q4km")

    fun byId(id: String): ModelSpec? = ALL.firstOrNull { it.id == id }
    fun byFile(name: String): ModelSpec? = ALL.firstOrNull { it.file == name }
    fun forTask(task: String): List<ModelSpec> = ALL.filter { task in it.tasks }
    val LIVE_DEFAULT: ModelSpec get() = byId(DEFAULTS.getValue("live"))!!
}

/**
 * The models live outside the APK, in the app's own external folder, so they can be downloaded by the app or copied
 * with `adb push` (README). Each file of [Catalog.ALL] is checked once (SHA-256) and marked `<file>.verified`.
 */
class ModelStore(context: Context) {
    val folder: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }

    /** Download or check in progress, by model id; set `true` in [cancelled] to stop it. */
    val cancelled = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun file(m: ModelSpec) = File(folder, m.file)
    private fun part(m: ModelSpec) = File(folder, m.file + ".part")
    private fun verified(m: ModelSpec) = File(folder, m.file + ".verified")

    fun isReady(m: ModelSpec): Boolean = file(m).let { it.isFile && it.length() == m.size } && verified(m).isFile

    /** A copied file of the right size that has not been checked yet. */
    fun needsCheck(m: ModelSpec): Boolean = file(m).let { it.isFile && it.length() == m.size } && !verified(m).isFile

    fun partialBytes(m: ModelSpec): Long = part(m).let { if (it.isFile) it.length() else 0L }

    /** Checks the SHA-256 of a present file. `progress(done, total)`. */
    fun verify(m: ModelSpec, progress: (Long, Long) -> Unit): Boolean {
        val ok = Downloads.sha256(file(m), progress) == m.sha256
        if (ok) verified(m).writeText(m.sha256) else verified(m).delete()
        return ok
    }

    /** Downloads with resume, then checks SHA-256. Throws on failure. */
    fun download(m: ModelSpec, progress: (Long, Long) -> Unit) {
        cancelled[m.id] = false
        Downloads.fetch(m.url, m.size, m.sha256, file(m), { cancelled[m.id] == true }, progress)
        verified(m).writeText(m.sha256)
    }

    /** Deletes the model's files (and an unfinished download); returns the bytes freed. Only on the owner's press. */
    fun delete(m: ModelSpec): Long {
        var freed = 0L
        for (f in listOf(file(m), part(m), verified(m))) {
            val bytes = f.length()
            if (f.isFile && f.delete()) freed += bytes
        }
        return freed
    }

    /** Bytes the catalog's models take now (downloaded and partial). */
    fun usedBytes(): Long = Catalog.ALL.sumOf { m -> (if (file(m).isFile) file(m).length() else 0L) + partialBytes(m) }

    // ---- Files of earlier versions (Gemma LiteRT-LM, the NPU build, MiLMMT-1B Q4_0) ----

    private val kept: Set<String> get() = Catalog.ALL.flatMap { listOf(it.file, it.file + ".part", it.file + ".verified") }.toSet()

    /** Files in the models folder that no model of the catalog uses. */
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
