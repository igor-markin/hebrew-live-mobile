package com.markin.hebrewlive.blue

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer
import java.text.Normalizer

/**
 * Hebrew letters to IPA: RenikudPlus (Apache-2.0 weights, MIT runtime `renikud-plus` 0.5.0, maxmelichov/RenikudPlus),
 * ported from `renikud_onnx.G2P.phonemize`. One model run per phrase: a consonant, a vowel and a stress score for each
 * letter. The weights are the bundle's `frontend/renikud/model.onnx` quantized to int8 (1.2 GB → 309 MB; the same
 * IPA on 10 test phrases, 06.12).
 *
 * `speaker` / `target` are its gender hints: 0 unknown, 1 male, 2 female («את» "you" f. reads as «at» before a woman).
 */
class BlueG2P(model: File, threads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(model.path, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    })
    private val vocab: Map<String, Int>
    private val consonants: Map<Int, String>
    private val vowels: Map<Int, String>
    private val cls: Long
    private val sep: Long
    private val constraints: Map<String, List<Int>>
    private val geresh: Map<String, String>
    private val gendered: Boolean = session.inputNames.containsAll(listOf("speaker", "target_speaker"))

    init {
        val meta = session.metadata.customMetadata
        vocab = JSONObject(meta.getValue("vocab")).let { o -> o.keys().asSequence().associateWith { o.getInt(it) } }
        consonants = intMap(meta.getValue("consonant_vocab"))
        vowels = intMap(meta.getValue("vowel_vocab"))
        cls = meta.getValue("cls_token_id").toLong()
        sep = meta.getValue("sep_token_id").toLong()
        constraints = JSONObject(meta.getValue("letter_consonant_constraints")).let { o ->
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> List(a.length()) { a.getInt(it) } } }
        }
        geresh = JSONObject(meta["geresh_map"] ?: "{}").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
    }

    private fun intMap(json: String): Map<Int, String> = JSONObject(json).let { o -> o.keys().asSequence().associate { it.toInt() to o.getString(it) } }

    fun phonemize(source: String, speaker: Int = 0, target: Int = 0): String {
        val text = Normalizer.normalize(normalizeGraphemes(source), Normalizer.Form.NFD)
        val unk = vocab["[UNK]"] ?: 0
        // one token per character, between [CLS] and [SEP]; token i+1 is character i
        val ids = LongArray(text.length + 2)
        ids[0] = cls
        for (i in text.indices) ids[i + 1] = (vocab[text[i].toString()] ?: unk).toLong()
        ids[ids.size - 1] = sep
        val shape = longArrayOf(1, ids.size.toLong())
        val inputs = mutableMapOf(
            "input_ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape),
            "attention_mask" to OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1 }), shape),
        )
        if (gendered) {
            inputs["speaker"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(speaker.toLong())), longArrayOf(1))
            inputs["target_speaker"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(target.toLong())), longArrayOf(1))
        }
        val (cLogits, vLogits, sLogits) = try {
            session.run(inputs, setOf("consonant_logits", "vowel_logits", "stress_logits")).use { r ->
                @Suppress("UNCHECKED_CAST")
                Triple(
                    (r.get("consonant_logits").get().value as Array<Array<FloatArray>>)[0],
                    (r.get("vowel_logits").get().value as Array<Array<FloatArray>>)[0],
                    (r.get("stress_logits").get().value as Array<Array<FloatArray>>)[0],
                )
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
        val vowelPred = IntArray(vLogits.size) { argmax(vLogits[it]) }
        val stressed = bestStressPerWord(text, sLogits, vowelPred)

        val out = StringBuilder()
        for (i in text.indices) {
            val token = i + 1
            val ch = text[i]
            if (!isHebrew(ch)) {
                if (ch != '\'' && ch != '"') out.append(ch)
                continue
            }
            var consonantId = argmax(cLogits[token])
            val allowed = constraints[ch.toString()]
            if (allowed != null && consonantId !in allowed) consonantId = allowed.maxBy { cLogits[token][it] }
            var consonant = consonants[consonantId] ?: "∅"
            if (ch.toString() in geresh && i + 1 < text.length && text[i + 1] == '\'') consonant = geresh.getValue(ch.toString())
            val vowel = vowels[vowelPred[token]] ?: "∅"
            val stress = token in stressed
            val wordFinal = i + 1 >= text.length || !Character.isLetter(text[i + 1])
            if (ch == 'ח' && wordFinal && vowel == "a") {
                out.append(if (stress) STRESS else "").append("aχ")
                continue
            }
            if (consonant != "∅") out.append(consonant)
            if (stress && vowel != "∅") out.append(STRESS)
            if (vowel != "∅") out.append(vowel)
        }
        return out.toString()
    }

    /** One stressed vowel per word: the one with the highest stress score among the letters that carry a vowel. */
    private fun bestStressPerWord(text: String, stress: Array<FloatArray>, vowelPred: IntArray): Set<Int> {
        val out = HashSet<Int>()
        for (m in Regex("\\S+").findAll(text)) {
            val tokens = (m.range.first..m.range.last).map { it + 1 }.filter { (vowels[vowelPred[it]] ?: "∅") != "∅" }
            if (tokens.isNotEmpty()) out += tokens.maxBy { stress[it][1] }
        }
        return out
    }

    override fun close() = session.close()

    companion object {
        const val STRESS = "ˈ"
        fun isHebrew(c: Char) = c in 'א'..'ת'
        fun normalizeGraphemes(text: String): String =
            text.replace(Regex("[׳'`´]"), "'").replace(Regex("[״\"\"]"), "\"")
        private fun argmax(a: FloatArray): Int { var b = 0; for (i in 1 until a.size) if (a[i] > a[b]) b = i; return b }
    }
}
