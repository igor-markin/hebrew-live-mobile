package com.markin.hebrewlive

import java.io.File

/**
 * The one-time clean-up of 0.38.0 (T-737: the Mac recognizes and translates, the phone is only its client): the
 * models the phone downloaded for its own recognizer and translator are deleted, with the temporary files of what
 * earlier versions took out. Kept: recordings, sessions, logs, the history and the simulator's own files. Safe to run
 * again: it only removes what is there.
 */
object Cleanup {
    /** Folders of the external files of the removed on-device models: the translator's sets and the recognizers. */
    val MODEL_DIRS: List<String> = listOf("bergamot", "models")

    /** Files in the external folder that only removed features wrote. */
    val OLD_FILES: List<String> = listOf("mt_ab.txt", "mt_marks.txt", "sim/phrases-he.wav")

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
            for (dir in MODEL_DIRS) drop(File(external, dir), dir)
            for (name in OLD_FILES) drop(File(external, name), name)
        }
        for (f in cache?.listFiles().orEmpty()) if (OLD_CACHE.matches(f.name)) drop(f, "cache/${f.name}")
        return Result(freed, removed)
    }

    private fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
