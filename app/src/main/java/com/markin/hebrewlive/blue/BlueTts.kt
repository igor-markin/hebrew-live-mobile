package com.markin.hebrewlive.blue

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Hebrew speech in any voice, my own included (0.23, Igor 06.12: «мне очень нужна возможность клонировать мой голос»,
 * «без цены, только локально»): BlueTTS / BlueV3 (maxmelichov/BlueTTS, MIT; weights notmax123/BlueV3-onnx) on ONNX
 * Runtime, ported from `blue_onnx` (release-bundle path, `tts.json` "blue_release"):
 *
 *  text → [BlueText.spellNumbers] → RenikudPlus IPA ([BlueG2P]) → ids `<he>`…`</he>` → duration (seconds) → text
 *  embedding → 8 flow steps from noise, CFG 4.0 inside the graph → vocoder → 44.1 kHz.
 *
 * A voice is two tensors ([Voice]): from a JSON of the bundle, or from 1–10 s of 44.1 kHz speech by the reference
 * encoder ([voiceFromWav]). Measured 06.12 on a 4-core cloud CPU: a phrase in 0.4–0.7 s, my clone in 1.5 s.
 */
class BlueTts(private val dir: File, threads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val onnx = File(dir, "onnx")
    private val duration = session("duration_predictor_style.onnx")
    private val textEncoder = session("text_encoder.onnx")
    private val vectorField = session(if (File(onnx, "vector_estimator.int8.onnx").isFile) "vector_estimator.int8.onnx" else "vector_estimator.onnx")
    private val vocoder = session("vocoder.onnx")
    private var reference: OrtSession? = null
    val g2p = BlueG2P(File(dir, "frontend/renikud/model.int8.onnx").takeIf { it.isFile } ?: File(dir, "frontend/renikud/model.onnx"), threads)

    private val charToId: Map<String, Int>
    private val padId: Int
    private val tag: Triple<String, String, String>
    val sampleRate: Int
    private val frameLen: Int
    private val latentChannels: Int
    private val steps: Int
    private val cfgScale: Float
    private val maxChunkTokens: Int
    private val joinSilence: Float
    private val peakLimit: Float
    private val refPad: Int

    init {
        val vocab = JSONObject(File(onnx, "vocab.json").readText())
        padId = vocab.optInt("pad_id", 0)
        val c = vocab.getJSONObject("char_to_id")
        charToId = c.keys().asSequence().associateWith { c.getInt(it) }
        val lt = vocab.getJSONObject("lang_tag")
        tag = Triple(lt.getString("open"), lt.getString("close"), lt.getString("slash"))
        val cfg = JSONObject(File(onnx, "tts.json").readText())
        val ae = cfg.getJSONObject("ae")
        val ttl = cfg.getJSONObject("ttl")
        sampleRate = ae.getInt("sample_rate")
        val factor = ttl.getInt("chunk_compress_factor")
        frameLen = ae.getInt("base_chunk_size") * factor
        latentChannels = ttl.getInt("latent_dim") * factor
        val rel = cfg.getJSONObject("blue_release")
        val inf = rel.getJSONObject("inference")
        steps = inf.optInt("steps", 8)
        cfgScale = inf.optDouble("cfg_scale", 4.0).toFloat()
        maxChunkTokens = inf.optInt("max_chunk_tokens", 300)
        joinSilence = inf.optDouble("join_silence_s", 0.1).toFloat()
        peakLimit = inf.optDouble("peak_limit", 0.95).toFloat()
        refPad = rel.optJSONObject("reference")?.optInt("pad_to_multiple", 3072) ?: 3072
    }

    private fun session(name: String): OrtSession = env.createSession(File(onnx, name).path, opts)

    /** A voice: style tokens for the flow (1×50×256) and for the duration (1×8×16), and its pace per language. */
    class Voice(val ttl: FloatArray, val ttlShape: LongArray, val dp: FloatArray, val dpShape: LongArray, val speedScale: Map<String, Float>) {
        fun toJson(meta: JSONObject = JSONObject()): JSONObject = JSONObject()
            .put("style_ttl", JSONObject().put("dims", JSONArray(ttlShape.toList())).put("data", nested(ttl, ttlShape)))
            .put("style_dp", JSONObject().put("dims", JSONArray(dpShape.toList())).put("data", nested(dp, dpShape)))
            .put("speed_scale", JSONObject(speedScale.mapValues { it.value.toDouble() }))
            .put("metadata", meta)

        companion object {
            fun fromJson(o: JSONObject): Voice {
                fun tensor(key: String): Pair<FloatArray, LongArray> {
                    val t = o.getJSONObject(key)
                    val dims = t.getJSONArray("dims").let { a -> LongArray(a.length()) { a.getLong(it) } }
                    val out = ArrayList<Float>()
                    fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out += (x as Number).toFloat() }
                    walk(t.get("data"))
                    return out.toFloatArray() to dims
                }
                val (ttl, ttlShape) = tensor("style_ttl")
                val (dp, dpShape) = tensor("style_dp")
                val scale = o.optJSONObject("speed_scale")?.let { s -> s.keys().asSequence().associateWith { s.getDouble(it).toFloat() } }.orEmpty()
                return Voice(ttl, ttlShape, dp, dpShape, scale)
            }

            private fun nested(data: FloatArray, shape: LongArray): JSONArray {
                fun level(d: Int, offset: Int): JSONArray {
                    val a = JSONArray()
                    val inner = shape.drop(d + 1).fold(1L) { x, y -> x * y }.toInt()
                    for (i in 0 until shape[d].toInt()) {
                        if (d == shape.size - 1) a.put(data[offset + i].toDouble()) else a.put(level(d + 1, offset + i * inner))
                    }
                    return a
                }
                return level(0, 0)
            }
        }
    }

    /** A voice from the bundle's `voices/<name>.json`. */
    fun stockVoice(name: String): Voice = Voice.fromJson(JSONObject(File(dir, "voices/$name.json").readText()))

    /**
     * A voice from mono 44.1 kHz speech (−1…1), at least 1 s; only about the first 9 s count. The reference encoder
     * is loaded on the first call (136 MB) and kept.
     */
    fun voiceFromWav(wav: FloatArray): Voice {
        require(wav.size >= sampleRate) { "образец ${wav.size / sampleRate.toFloat()} с: нужно хотя бы 1 с речи" }
        val ref = reference ?: session("reference_encoder.onnx").also { reference = it }
        val padded = wav.copyOf(wav.size + (refPad - wav.size % refPad) % refPad)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(padded), longArrayOf(1, padded.size.toLong())).use { t ->
            ref.run(mapOf("wav" to t)).use { r ->
                val ttl = r.get(0) as OnnxTensor
                val dp = r.get(1) as OnnxTensor
                val ttlData = floats(ttl)
                val dpData = floats(dp)
                check(ttlData.all { it.isFinite() } && dpData.all { it.isFinite() }) { "голос из образца не получился" }
                return Voice(ttlData, ttl.info.shape, dpData, dp.info.shape, emptyMap())
            }
        }
    }

    /** What one phrase became on the way, for the journal and the tests. */
    class Result(val wav: FloatArray, val ipa: List<String>, val seconds: FloatArray, val g2pMs: Long, val modelMs: Long)

    /**
     * Speaks Hebrew `text` in `voice`: 44.1 kHz mono. `speaker`/`target`: RenikudPlus gender hints (0 unknown, 1 male,
     * 2 female). `noise` (tests only) replaces the random start of the flow, one array per chunk.
     */
    fun synthesize(text: String, voice: Voice, speed: Float = 1f, speaker: Int = 0, target: Int = 0, seed: Long? = null,
                   noise: List<FloatArray>? = null): Result {
        val t0 = System.nanoTime()
        val ipa = chunks(BlueText.spellNumbers(text)).map { g2p.phonemize(it, speaker, target) }.filter { it.isNotBlank() }
        val t1 = System.nanoTime()
        val rnd = seed?.let { Random(it) } ?: Random()
        val parts = ipa.mapIndexed { i, p -> infer(BlueText.encodeTagged(p, "he", charToId, padId, tag.first, tag.second, tag.third), voice, speed, rnd, noise?.getOrNull(i)) }
        val gap = (joinSilence * sampleRate).toInt()
        val total = parts.sumOf { it.first.size } + gap * max(0, parts.size - 1)
        val wav = FloatArray(total)
        var at = 0
        parts.forEachIndexed { i, (w, _) -> if (i > 0) at += gap; w.copyInto(wav, at); at += w.size }
        val peak = wav.maxOfOrNull { abs(it) } ?: 0f
        if (peak > peakLimit) { val g = peakLimit / peak; for (i in wav.indices) wav[i] *= g }
        return Result(wav, ipa, parts.map { it.second }.toFloatArray(), (t1 - t0) / 1_000_000, (System.nanoTime() - t1) / 1_000_000)
    }

    /** Sentences packed into chunks of at most [maxChunkTokens] ids (the model's training range); phrases are one. */
    private fun chunks(text: String): List<String> {
        val sentences = text.split(Regex("(?<=[.!?…])\\s+")).filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        var cur = ""
        // the IPA is about as long as the letters plus their vowels: 2× the letters is a safe bound before G2P
        for (s in sentences) {
            if (cur.isNotEmpty() && (cur.length + s.length + 1) * 2 + 8 > maxChunkTokens) { out += cur; cur = s } else cur = if (cur.isEmpty()) s else "$cur $s"
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    private fun infer(ids: IntArray, voice: Voice, speed: Float, rnd: Random, fixedNoise: FloatArray?): Pair<FloatArray, Float> {
        val n = ids.size.toLong()
        val textIds = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }), longArrayOf(1, n))
        val textMask = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(ids.size) { 1f }), longArrayOf(1, 1, n))
        val styleDp = OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.dp), voice.dpShape)
        val styleTtl = OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.ttl), voice.ttlShape)
        val closing = mutableListOf<AutoCloseable>(textIds, textMask, styleDp, styleTtl)
        try {
            val raw = duration.run(mapOf("text_ids" to textIds, "style_dp" to styleDp, "text_mask" to textMask)).use { r -> floats(r.get(0) as OnnxTensor)[0] }
            val seconds = raw / max(speed * (voice.speedScale["he"] ?: 1f), 1e-6f)
            val textEmb = textEncoder.run(mapOf("text_ids" to textIds, "style_ttl" to styleTtl, "text_mask" to textMask)).use { r ->
                val t = r.get(0) as OnnxTensor
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floats(t)), t.info.shape)
            }
            closing += textEmb
            // latent frames: ceil(seconds * 44100 / 3072), as latent_frames_for_duration
            val frames = max(1, ((seconds * sampleRate).toLong().let { (it + frameLen - 1) / frameLen }).toInt())
            val size = latentChannels * frames
            var x = fixedNoise?.also { require(it.size == size) { "noise ${it.size} != $size" } }?.copyOf()
                ?: FloatArray(size) { rnd.nextGaussian().toFloat() }
            val latentMask = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(frames) { 1f }), longArrayOf(1, 1, frames.toLong()))
            val total = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(steps.toFloat())), longArrayOf(1))
            val cfg = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(cfgScale)), longArrayOf(1))
            closing += listOf(latentMask, total, cfg)
            val shape = longArrayOf(1, latentChannels.toLong(), frames.toLong())
            for (step in 0 until steps) {
                OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape).use { xt ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1)).use { cur ->
                        x = vectorField.run(mapOf(
                            "noisy_latent" to xt, "text_emb" to textEmb, "style_ttl" to styleTtl, "latent_mask" to latentMask,
                            "text_mask" to textMask, "current_step" to cur, "total_step" to total, "cfg_scale" to cfg,
                        )).use { r -> floats(r.get(0) as OnnxTensor) }
                    }
                }
            }
            val wav = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape).use { lat ->
                vocoder.run(mapOf("latent" to lat)).use { r -> floats(r.get(0) as OnnxTensor) }
            }
            return wav to seconds
        } finally {
            closing.forEach { runCatching { it.close() } }
        }
    }

    private fun floats(t: OnnxTensor): FloatArray {
        val b = t.floatBuffer
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    override fun close() {
        listOfNotNull(duration, textEncoder, vectorField, vocoder, reference).forEach { runCatching { it.close() } }
        g2p.close()
        opts.close()
    }

    companion object {
        /** Ceil of seconds × rate / frame, the `latent_frames_for_duration` arithmetic. */
        fun latentFrames(seconds: Float, rate: Int, frameLen: Int): Int = max(0, ceil((seconds * rate).toLong().toDouble() / frameLen).toInt())
    }
}
