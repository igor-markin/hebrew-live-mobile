package com.markin.hebrewlive

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.ResponseCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Session
import com.google.ai.edge.litertlm.SessionConfig
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gemma 4 through Google's LiteRT-LM, on the Tensor G5 NPU (Google's precompiled file) or the GPU.
 *
 * The live screen's prompt is MiLMMT's («Translate this from Hebrew to Russian:\nHebrew: …\nRussian: <shown>»).
 * Gemma is a chat model, so the part before «Russian:» becomes the user's turn and the translation shown so far
 * opens the model's turn: the model continues it, as MiLMMT continues its forced prefix. A LiteRT-LM session over a
 * Gemma 4 file applies no template of its own (the file has only the Jinja template the Conversation API uses), so
 * the text below reaches the model as written, after the BOS. Greedy (top-k 1). No attention: AlignAtt is not
 * available, the live screen uses the word count. A new session per call: no prompt is reused, the journal
 * shows what reading it costs.
 */
class GemmaTranslator(model: File, val backendName: String, nativeLibraryDir: String, cacheDir: File) : MtEngine {
    override val modelName: String = model.name
    override var threads: Int = 0
    override var attention: Boolean
        get() = false
        set(_) {}
    override var lastStats: MtStats = MtStats(0, 0.0, 0, 0.0, 0.0)
        private set
    override var lastBudget: Int = 0
        private set
    @Volatile private var sessionMs = 0.0
    private val engine: Engine
    private val canceller = Executors.newSingleThreadExecutor { Thread(it, "gemma-cancel") }
    @Volatile private var current: Session? = null
    val loadMs: Long

    init {
        val backend = when (backendName) {
            NPU -> Backend.NPU(nativeLibraryDir = nativeLibraryDir)
            GPU -> Backend.GPU()
            else -> Backend.CPU(threadCount = 4)
        }
        val t0 = System.nanoTime()
        engine = Engine(EngineConfig(modelPath = model.absolutePath, backend = backend,
            maxNumTokens = if (backendName == NPU) null else MAX_TOKENS, cacheDir = cacheDir.absolutePath))
        engine.initialize()
        loadMs = (System.nanoTime() - t0) / 1_000_000
    }

    /** Stops the running call from another thread. */
    fun cancel() {
        current?.let { s -> canceller.execute { runCatching { s.cancelProcess() } } }
    }

    override fun translate(text: String, pairs: List<Pair<String, String>>, onText: (String) -> Boolean): String {
        val before = pairs.joinToString(" ") { it.first }
        val done = pairs.joinToString(" ") { it.second }
        val prompt = "Translate this from Hebrew to Russian:\nHebrew: " + (if (before.isNotEmpty()) "$before " else "") + text +
            "\nRussian:" + (if (done.isNotEmpty()) " $done" else "")
        return Translator.clean(generateRaw(prompt, (4 * (text.length / 3 + 1) + 32).coerceIn(96, 512), null, -1) { t, _ -> onText(Translator.clean(t)) })
    }

    override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
        lastBudget = maxTokens
        val text = chat(prompt)
        val t0 = System.nanoTime()
        val session = engine.createSession(SessionConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0)))
        val t1 = System.nanoTime()
        sessionMs = (t1 - t0) / 1e6
        current = session
        val out = StringBuilder()
        val stopped = AtomicBoolean(false)
        var stop = "eos"
        var tokens = 0
        var first = 0L
        var error: Throwable? = null
        val finished = CountDownLatch(1)
        fun halt(why: String) {
            if (stopped.compareAndSet(false, true)) {
                stop = why
                canceller.execute { runCatching { session.cancelProcess() } }
            }
        }
        try {
            session.generateContentStream(listOf(InputData.Text(text)), object : ResponseCallback {
                override fun onNext(response: String) {
                    if (stopped.get()) return
                    if (tokens == 0) first = System.nanoTime()
                    tokens++
                    val cut = response.indexOf('\n')
                    // a line break ends a translation, as MiLMMT's stop on «\n»; one right at the start is skipped
                    if (cut >= 0 && (out.isNotEmpty() || response.substring(0, cut).isNotBlank())) {
                        out.append(response, 0, cut)
                        if (out.isNotEmpty()) onText(out.toString(), false)
                        halt("newline")
                        return
                    }
                    out.append(if (out.isEmpty()) response.trimStart('\n') else response)
                    if (!onText(out.toString(), false)) halt("cancel")
                    else if (tokens >= maxTokens) halt("budget")
                }

                override fun onDone() = finished.countDown()

                override fun onError(throwable: Throwable) {
                    if (throwable !is java.util.concurrent.CancellationException) error = throwable
                    finished.countDown()
                }
            })
            if (!finished.await(120, TimeUnit.SECONDS)) {
                halt("cancel")
                finished.await(10, TimeUnit.SECONDS)
            }
        } finally {
            current = null
            runCatching { session.close() }
        }
        error?.let { if (!stopped.get()) stop = "error" }
        val t2 = System.nanoTime()
        val firstAt = if (first > 0) first else t2
        lastStats = MtStats(promptTokens = 0, promptMs = (firstAt - t1) / 1e6, tokens = tokens,
            genMs = (t2 - firstAt) / 1e6, firstTokenMs = (firstAt - t1) / 1e6, stop = stop)
        error?.let { if (stop == "error") throw IllegalStateException(it.message, it) }
        return out.toString()
    }

    override fun info(): Map<String, Any?> = mapOf("backend" to backendName, "session_ms" to sessionMs)

    override fun close() {
        canceller.shutdown()
        engine.close()
    }

    companion object {
        const val NPU = "npu"
        const val GPU = "gpu"
        const val CPU = "cpu"
        const val MAX_TOKENS = 2048

        /** MiLMMT's prompt as one Gemma turn: everything before «Russian:» is the task, the rest opens the answer. */
        fun chat(prompt: String): String {
            val at = prompt.lastIndexOf("\nRussian:")
            val task = if (at >= 0) prompt.substring(0, at) else prompt
            val answer = if (at >= 0) prompt.substring(at + "\nRussian:".length).trimStart() else ""
            return "<|turn>user\n$task\nAnswer with the Russian translation only, in one line.<turn|>\n<|turn>model\n$answer"
        }
    }
}
