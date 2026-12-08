package com.markin.hebrewlive.live

import org.junit.Test
import java.io.File

/**
 * The Hebrew of old calls through today's fixes (0.25.1): with -Pcorpus=<tsv of «as recognized \t as the translator
 * got it»> it writes what changed to <tsv>.diff. Nothing without it: the calls are not in the repository.
 */
class CorpusReplayTest {
    private fun bare(s: String) = s.replace(Regex("[\\p{P}\\s]+"), " ").trim()

    @Test fun replay() {
        val path = System.getProperty("corpus")?.takeIf { it.isNotEmpty() } ?: return
        val out = StringBuilder()
        var n = 0
        for (line in File(path).readLines()) {
            val (raw, old) = line.split('\t').takeIf { it.size == 2 } ?: continue
            n++
            val now = MenuWords.fix(LiveText.heardFix(raw))
            if (bare(now) != bare(old)) out.append("raw: $raw\nold: $old\nnew: $now\n\n")
        }
        File("$path.diff").writeText("pairs $n\n\n$out")
    }
}
