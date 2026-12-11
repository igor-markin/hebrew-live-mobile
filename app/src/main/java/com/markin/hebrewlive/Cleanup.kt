package com.markin.hebrewlive

import java.io.File

/**
 * The one-time clean-up of 0.32.0 (Igor 10.12: «Остальные модели удаляй. Кеш удаляй»), run once more by 0.32.2 for the
 * big Hebrew model (Igor 11.12: «убери big»): the app is text only now, so the models and files of everything that was
 * taken out are deleted from the phone. Kept: the two translation sets of [LangPacks], the recognizers of the other side (Parakeet en/ru, Kroko en), recordings, sessions, logs, the
 * history, and the simulator's own files. Safe to run again: it only removes what is there.
 */
object Cleanup {
    /** Folders of `models/` that are still used: the recognizers of the other side. */
    val KEEP_MODELS: Set<String> = setOf(SpeechPack.FOLDER, VoskPack.EN.folder)

    /** Folders of `bergamot/` that are not a current direction: he→en is «heen», en→ru 3.0 is «enru30». «heen-big»: 0.32.2 (Igor 11.12: «убери big»). */
    val OLD_PAIRS: List<String> = listOf("enhe", "ruen", "enru", "heen-big")

    /** Files in the external folder that only removed features wrote (the 2.1/3.0 A/B list and marks, the Hebrew sim phrases). */
    val OLD_FILES: List<String> = listOf("mt_ab.txt", "mt_marks.txt", "sim/phrases-he.wav", "bergamot/he-big.verified")

    /** Temporary sound files of the removed voices in the cache folder. */
    private val OLD_CACHE = Regex("(call-voice|sim-phrase|blue-call|to-me.*)\\.wav")

    /** Result: the bytes freed and the names removed (for the journal). */
    class Result(val freed: Long, val removed: List<String>)

    fun run(external: File?, cache: File?): Result {
        var freed = 0L
        val removed = ArrayList<String>()
        fun drop(f: File, name: String) {
            if (!f.exists()) return
            val bytes = size(f)
            if (f.deleteRecursively()) { freed += bytes; removed += name }
        }
        if (external != null) {
            for (pair in OLD_PAIRS) drop(File(external, "bergamot/$pair"), "bergamot/$pair")
            val models = File(external, "models")
            for (f in models.listFiles().orEmpty()) if (f.name !in KEEP_MODELS) drop(f, "models/${f.name}")
            for (name in OLD_FILES) drop(File(external, name), name)
        }
        for (f in cache?.listFiles().orEmpty()) if (OLD_CACHE.matches(f.name)) drop(f, "cache/${f.name}")
        return Result(freed, removed)
    }

    private fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
