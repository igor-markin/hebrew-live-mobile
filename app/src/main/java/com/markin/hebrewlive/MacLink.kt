package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.MicGain
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Tirgum core on the Mac (stage 1, T-737): the phone sends the call's or the microphone's audio to the Mac over
 * Tailscale (WebSocket, PCM 16 kHz mono) and shows the Hebrew and the Russian the Mac sends back.
 *
 * Every session of the app goes through here (0.37.0): a call (by autostart or by a press) and the microphone. [Core]
 * owns the session and gives a [Sink]: the Mac's phrases go to the call's screen and its history, every block of
 * audio read goes to the recording (whether the Mac is reachable or not).
 *
 * The Mac says it is alive once a second; 3 s without a word from it is «Мак недоступен»: audio read meanwhile is
 * thrown away (never queued), and the link tries again every 2 s by itself.
 */
object MacLink {
    enum class Conn { OFF, CONNECTING, ONLINE, OFFLINE, BUSY }
    enum class Source { CALL, MIC }
    data class Line(val id: Int, val he: String, val ru: String, val latencyS: Double?)

    /** Who owns the session (the [Core]): told on the main thread, except [audio], on the audio thread. */
    interface Sink {
        /** A phrase from the Mac; the same id again replaces it. */
        fun final(line: Line) {}
        /** What is heard now, or null while nothing is open. */
        fun input(label: String?) {}
        /** Every block of audio read, before the gain: the recording. */
        fun audio(block: ShortArray, n: Int) {}
    }

    var conn by mutableStateOf(Conn.OFF); private set
    /** Why the Mac is not reachable, or the server's refusal; "" when all is well. */
    var detail by mutableStateOf(""); private set
    var rttMs by mutableStateOf<Long?>(null); private set
    var input by mutableStateOf<String?>(null); private set
    var partial by mutableStateOf(""); private set
    var running by mutableStateOf(false); private set
    var source by mutableStateOf(Source.MIC); private set
    /** Audio seconds thrown away while the Mac was unreachable, this session. */
    var droppedS by mutableStateOf(0.0); private set
    val lines = mutableStateListOf<Line>()
    /** «Пауза» of a microphone session: the audio is read (and recorded) but not sent. */
    @Volatile var paused = false
    @Volatile private var sink: Sink? = null

    private const val SILENT_MS = 3000L
    private const val RETRY_MS = 2000L
    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    private lateinit var appContext: Context
    @Volatile private var ws: WebSocket? = null
    @Volatile private var online = false
    @Volatile private var lastHeard = 0L
    @Volatile private var nextTry = 0L
    @Volatile private var gen = 0
    private var audioThread: Thread? = null

    fun url(context: Context): String =
        context.getSharedPreferences("mac", Context.MODE_PRIVATE).getString("url", null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.MAC_URL

    fun setUrl(context: Context, url: String) {
        context.getSharedPreferences("mac", Context.MODE_PRIVATE).edit().putString("url", url.trim()).apply()
    }

    private fun ui(block: () -> Unit) = main.post(block)

    fun start(context: Context, src: Source, sink: Sink? = null) {
        if (running) stop()
        appContext = context.applicationContext
        val g = ++gen
        this.sink = sink
        running = true; source = src; droppedS = 0.0; partial = ""; detail = ""; paused = false; lines.clear()
        Trace.event("mac_start", "source" to src.name, "url_set" to url(appContext).isNotBlank())
        audioThread = Thread({ loop(g) }, "mac-audio").apply { start() }
    }

    fun stop() {
        if (!running) return
        gen++
        running = false
        ws?.close(1000, "stop"); ws = null; online = false
        audioThread?.join(2000); audioThread = null
        sink = null; paused = false
        conn = Conn.OFF; input = null; partial = ""; rttMs = null
        Trace.event("mac_stop", "dropped_s" to droppedS)
    }

    private fun connect(g: Int) {
        val u = url(appContext)
        if (u.isBlank()) { ui { conn = Conn.OFFLINE; detail = "Не задан адрес Мака" }; nextTry = SystemClock.elapsedRealtime() + RETRY_MS; return }
        // the first try shows «Подключаюсь»; a retry after a loss keeps «Мак недоступен» until the Mac answers
        ui { if (conn == Conn.OFF) conn = Conn.CONNECTING }
        val req = Request.Builder().url(u).header("X-Tirgum-Device", Build.MODEL.replace(' ', '-')).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (g != gen) return webSocket.cancel()
                lastHeard = SystemClock.elapsedRealtime()
                webSocket.send(JSONObject().put("t", "hello").put("device", Build.MODEL)
                    .put("mode", if (source == Source.CALL) "call" else "meeting").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (g != gen) return
                lastHeard = SystemClock.elapsedRealtime()
                val d = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (d.optString("t")) {
                    "ready" -> { online = true; ui { conn = Conn.ONLINE; detail = "" }; Trace.event("mac_online", "mt" to d.optString("mt_device")) }
                    "loading" -> ui { detail = "Мак загружает модели" }
                    "pong" -> { val c = d.optLong("c"); ui { rttMs = System.currentTimeMillis() - c } }
                    "partial" -> { val he = d.optString("he"); ui { partial = he } }
                    "final" -> {
                        val line = Line(d.optInt("id"), d.optString("he"), d.optString("ru"),
                            if (d.has("t_ru") && d.has("t_voice_end")) d.optDouble("t_ru") - d.optDouble("t_voice_end") else null)
                        ui {
                            if (g != gen) return@ui
                            val at = lines.indexOfFirst { it.id == line.id }
                            if (at >= 0) lines[at] = line else { lines.add(line); if (lines.size > 200) lines.removeAt(0) }
                            sink?.final(line)
                        }
                    }
                    "busy" -> { online = false; val m = d.optString("msg"); ui { conn = Conn.BUSY; detail = m }; Trace.event("mac_busy", "msg" to m) }
                    "err" -> { val m = d.optString("msg"); ui { detail = m }; Trace.event("mac_err", "msg" to m) }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(g, webSocket, "закрыто: $code $reason")
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                lost(g, webSocket, when (response?.code) {
                    null -> t.message ?: t.javaClass.simpleName
                    502 -> "сервер на Маке не запущен"
                    403 -> "доступ запрещён (allow.txt на Маке)"
                    else -> "HTTP ${response.code}"
                })
        })
    }

    private fun lost(g: Int, socket: WebSocket, why: String) {
        if (g != gen || socket !== ws) return
        ws = null; online = false
        nextTry = SystemClock.elapsedRealtime() + RETRY_MS
        Trace.event("mac_lost", "why" to why)
        ui { if (conn != Conn.BUSY) { conn = Conn.OFFLINE; detail = why }; partial = ""; rttMs = null }
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioInput? = when (source) {
        // «Пробный звонок»: the other side is a file
        Source.CALL -> if (Sim.on) Sim.input()
            else App.core.calls.open().also { if (it == null) ui { detail = "Звук звонка не открылся: ${App.core.calls.lastError}" } }
        Source.MIC -> MicInput(appContext.getSystemService(AudioManager::class.java)).takeIf { it.ok }
    }

    private fun loop(g: Int) {
        val chunk = ShortArray(LiveEngine.RATE / 10)
        val floats = FloatArray(chunk.size)
        val gain = MicGain()
        val bytes = ByteBuffer.allocate(chunk.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var inp: AudioInput? = null
        var lastPing = 0L
        try {
            while (g == gen) {
                val now = SystemClock.elapsedRealtime()
                // the link: connect, notice a silent Mac, ping for the round trip shown on the screen
                if (ws == null && now >= nextTry) connect(g)
                if (online && now - lastHeard > SILENT_MS) {
                    ws?.let { w -> lost(g, w, "нет ответа ${SILENT_MS / 1000} с"); w.cancel() }
                }
                if (online && now - lastPing > 2000) {
                    lastPing = now; ws?.send(JSONObject().put("t", "ping").put("c", System.currentTimeMillis()).toString())
                }
                if (inp == null) {
                    inp = open()
                    val label = inp?.label
                    ui { if (g == gen) { input = label; sink?.input(label) } }
                    if (inp == null) { Thread.sleep(1000); continue }
                }
                val n = inp.read(chunk)
                if (n < 0) { inp.close(); inp = null; ui { if (g == gen) { input = null; sink?.input(null) } }; continue }
                if (n == 0) continue
                sink?.audio(chunk, n)
                if (paused) continue
                if (!online) { val s = n.toDouble() / LiveEngine.RATE; ui { droppedS += s }; continue }   // thrown away, never queued
                if (source == Source.MIC && LiveSettings.micGain) {
                    for (i in 0 until n) floats[i] = chunk[i] / 32768f
                    gain.process(floats, n)
                    for (i in 0 until n) chunk[i] = (floats[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }
                bytes.clear(); for (i in 0 until n) bytes.putShort(chunk[i])
                ws?.send(bytes.array().toByteString(0, n * 2))
            }
        } catch (e: Exception) {
            Trace.event("mac_audio_error", "error" to e.toString())
            ui { detail = "Звук: ${e.message}" }
        } finally {
            inp?.close()
        }
    }
}
