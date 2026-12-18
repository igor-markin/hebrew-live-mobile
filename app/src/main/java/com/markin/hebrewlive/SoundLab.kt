package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markin.hebrewlive.live.MicGain
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * «Звуковая лаборатория» (T-737, 18.12): a microphone session to try the sound live and pick settings at a meeting.
 * While [active], [MacLink] opens [open] instead of the usual microphone, takes the gain from here, sends the Mac's
 * part ([Config.macFrame]) and gives this object the Mac's `lab`, `card` and `final` events. The app's own sessions
 * and their defaults (LiveSettings, the Mac's server.env) are never changed by it.
 */
object SoundLab {
    enum class Src(val key: String, val title: String, val hint: String) {
        MIC("mic", "Обычный микрофон", "AudioSource.MIC"),
        CAMCORDER("camcorder", "Микрофон камеры", "CAMCORDER: как запись видео"),
        VOICE_RECOGNITION("voice_rec", "Для распознавания", "VOICE_RECOGNITION: так пишет приложение"),
        UNPROCESSED("unprocessed", "Без обработки", "UNPROCESSED: сырой звук, если телефон даёт"),
        CH0("ch0", "Микрофон 1 из трёх", "канал 1, 48 кГц; какой это микрофон — проверить на слух"),
        CH1("ch1", "Микрофон 2 из трёх", "один канал, 48 кГц"),
        CH2("ch2", "Микрофон 3 из трёх", "один канал, 48 кГц"),
        ARRAY_MIX("array_mix", "Три микрофона вместе", "среднее трёх, без выравнивания"),
        ARRAY_ALIGNED("array_aligned", "Три вместе, с выравниванием", "каждый сдвинут по задержке к первому"),
        BLUETOOTH("bt", "Bluetooth-микрофон", "гарнитура, звук 16 кГц через SCO"),
    }

    /** All the lab's settings; [pause]/[join] null: as the Mac has them. */
    data class Config(
        val src: Src = Src.VOICE_RECOGNITION,
        val direction: Boolean = false,
        val zoom: Boolean = false,
        val ns: Boolean = false,
        val agc: Boolean = false,
        val gain: Boolean = true,
        val gainDb: Int = 20,
        val rnnoise: Boolean = false,
        val dfn: Boolean = false,
        val aec: Boolean = false,
        val pause: Double? = null,
        val join: Double? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().put("src", src.key).put("direction", direction).put("zoom", zoom).put("ns", ns)
            .put("agc", agc).put("gain", gain).put("gain_db", gainDb).put("rnnoise", rnnoise).put("dfn", dfn).put("aec", aec)
            .put("pause", pause ?: JSONObject.NULL).put("join", join ?: JSONObject.NULL)

        fun macFrame(): JSONObject = JSONObject().put("t", "lab").put("rnnoise", rnnoise).put("dfn", dfn).put("aec", aec)
            .apply { pause?.let { put("pause", it) }; join?.let { put("join", it) } }

        /** The settings in a file name: «camcorder-dir1-zoom1_ns0-agc0-g20_rn1-dfn0-aec0_p0.8-j2.0». */
        fun tag(): String = buildString {
            append(src.key)
            if (src == Src.CAMCORDER) append("-dir${b(direction)}-zoom${b(zoom)}")
            append("_ns${b(ns)}-agc${b(agc)}-g${if (gain) gainDb else 0}")
            append("_rn${b(rnnoise)}-dfn${b(dfn)}-aec${b(aec)}")
            append("_p${pause ?: "def"}-j${join ?: "def"}")
        }

        companion object {
            private fun b(v: Boolean) = if (v) 1 else 0
            fun fromJson(j: JSONObject) = Config(
                src = Src.entries.firstOrNull { it.key == j.optString("src") } ?: Src.VOICE_RECOGNITION,
                direction = j.optBoolean("direction"), zoom = j.optBoolean("zoom"), ns = j.optBoolean("ns"), agc = j.optBoolean("agc"),
                gain = j.optBoolean("gain", true), gainDb = j.optInt("gain_db", 20), rnnoise = j.optBoolean("rnnoise"),
                dfn = j.optBoolean("dfn"), aec = j.optBoolean("aec"),
                pause = if (j.isNull("pause")) null else j.optDouble("pause"), join = if (j.isNull("join")) null else j.optDouble("join"))
        }
    }

    /** One phrase: the zipformer draft and the final (Whisper's when the Mac has it on), with their lags. */
    data class Row(val id: Int, val draft: String = "", val draftLag: Double? = null, val final: String = "", val ru: String = "",
                   val finalLag: Double? = null, val whisper: Boolean = false)

    @Volatile var active = false; private set
    var config by mutableStateOf(Config()); private set
    /** What the phone really got for [Config]: the source, the effects, the direction (or why not). */
    var got by mutableStateOf(""); private set
    var levelDb by mutableStateOf(-120.0); private set
    var peakDb by mutableStateOf(-120.0); private set
    var clipPct by mutableStateOf(0.0); private set
    /** The Mac's last `lab` event (the audio after its processing). */
    var mac by mutableStateOf<JSONObject?>(null); private set
    val rows = mutableStateListOf<Row>()
    var recording by mutableStateOf<String?>(null); private set
    var lastProbe by mutableStateOf(""); private set
    var lags by mutableStateOf(""); private set

    @Volatile private var reopen = false
    private val main = Handler(Looper.getMainLooper())
    private fun ui(block: () -> Unit) { main.post(block) }
    @Volatile private var effects: Pair<NoiseSuppressor?, AutomaticGainControl?> = null to null
    private var gainNow: MicGain? = null
    private var gainKey = 0
    private lateinit var appContext: Context

    fun begin(context: Context) {
        appContext = context.applicationContext
        active = true; rows.clear(); mac = null; got = ""; recording = null
        Trace.event("lab_begin", "config" to config.toJson().toString())
    }

    fun end() {
        active = false; stopProbe()
        Trace.event("lab_end")
    }

    /** A change from the screen: the source reopens the microphone, the phone's effects switch at once, the Mac's part goes now. */
    fun update(c: Config) {
        val was = config
        config = c
        Trace.event("lab_config", "config" to c.toJson().toString())
        if (!active) return
        if (c.src != was.src || c.direction != was.direction || c.zoom != was.zoom) reopen = true
        effects.first?.let { runCatching { it.enabled = c.ns } }
        effects.second?.let { runCatching { it.enabled = c.agc } }
        if (c.ns != was.ns || c.agc != was.agc) got = describe(lastInputInfo)
        MacLink.send(c.macFrame())
    }

    // ---- presets ----
    private fun prefs(context: Context) = context.getSharedPreferences("lab_presets", Context.MODE_PRIVATE)

    fun presets(context: Context): List<Pair<String, Config>> = prefs(context).all.mapNotNull { (k, v) ->
        runCatching { k to Config.fromJson(JSONObject(v as String)) }.getOrNull()
    }.sortedBy { it.first }

    fun savePreset(context: Context, name: String) {
        prefs(context).edit().putString(name.trim().ifEmpty { config.tag() }, config.toJson().toString()).apply()
        Trace.event("lab_preset_saved", "name" to name, "config" to config.toJson().toString())
    }

    fun deletePreset(context: Context, name: String) {
        prefs(context).edit().remove(name).apply()
        Trace.event("lab_preset_deleted", "name" to name)
    }

    // ---- the link (called by MacLink) ----
    fun takeReopen(): Boolean = reopen.also { reopen = false }

    /** The gain for this chunk, or null when off; a new dB value makes a new limiter. */
    fun gain(): MicGain? {
        val c = config
        if (!c.gain) return null
        if (gainNow == null || gainKey != c.gainDb) { gainNow = MicGain(c.gainDb.toDouble()); gainKey = c.gainDb }
        return gainNow
    }

    private var sq = 0.0; private var peak = 0; private var n = 0; private var clips = 0; private var lastMeter = 0L

    /** The raw input, before the gain: level, peak and overload, shown 4 times a second. */
    fun meter(chunk: ShortArray, k: Int) {
        for (i in 0 until k) {
            val a = abs(chunk[i].toInt()); if (a > peak) peak = a; if (a >= 32760) clips++
            sq += a.toDouble() * a
        }
        n += k
        val now = System.currentTimeMillis()
        if (now - lastMeter < 250 || n == 0) return
        val l = 20 * log10(sqrt(sq / n) / 32768 + 1e-9); val p = 20 * log10(peak / 32768.0 + 1e-9); val c = 100.0 * clips / n
        sq = 0.0; peak = 0; n = 0; clips = 0; lastMeter = now
        ui { levelDb = l; peakDb = p; clipPct = c }
    }

    // ---- A/B probes ----
    private var probe: RandomAccessFile? = null
    private var probeFile: File? = null
    @Volatile private var probeLeft = 0
    private var probeBytes = 0L

    /** The next [seconds] of what the phone sends go to files/lab/<time>-<name>-phone.wav; the Mac keeps its own -mac.wav. */
    fun startProbe(name: String, seconds: Int = 10) {
        if (!active) return
        val safe = name.replace(Regex("[^A-Za-z0-9._=+-]"), "_").take(120)
        val dir = appContext.getExternalFilesDir("lab") ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        stopProbe()
        val f = File(dir, "$stamp-$safe-phone.wav")
        probe = RandomAccessFile(f, "rw").apply { setLength(0); write(wavHeader(0)) }
        probeFile = f; probeBytes = 0; probeLeft = seconds * AudioInput.RATE
        recording = safe
        MacLink.send(JSONObject().put("t", "lab_rec").put("name", "$stamp-$safe-mac").put("s", seconds))
        Trace.event("lab_probe", "name" to safe, "s" to seconds)
    }

    /** What goes to the Mac (after the phone's gain). */
    fun tap(chunk: ShortArray, k: Int) {
        val f = probe ?: return
        val m = minOf(k, probeLeft)
        val b = ByteBuffer.allocate(m * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until m) b.putShort(chunk[i])
        runCatching { f.write(b.array()); probeBytes += m * 2 }
        probeLeft -= m
        if (probeLeft <= 0) stopProbe()
    }

    private fun stopProbe() {
        val f = probe ?: return
        probe = null
        runCatching { f.seek(0); f.write(wavHeader(probeBytes)); f.close() }
        val name = probeFile?.name ?: ""
        ui { recording = null; lastProbe = name }
    }

    private fun wavHeader(dataBytes: Long): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((36 + dataBytes).toInt()); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(AudioInput.RATE)
        putInt(AudioInput.RATE * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataBytes.toInt())
    }.array()

    // ---- the Mac's events ----
    fun onMac(d: JSONObject) {
        when (d.optString("t")) {
            "lab" -> mac = d
            "card" -> if (d.optBoolean("closed") && !d.optBoolean("final") && d.optString("asr") != "whisper") {
                val id = d.optInt("id")
                put(id) { it.copy(draft = d.optString("he"), draftLag = if (d.has("lag")) d.optDouble("lag") else it.draftLag) }
            }
            "final" -> {
                val id = d.optInt("id")
                val lag = if (d.has("t_ru") && d.has("t_voice_end")) d.optDouble("t_ru") - d.optDouble("t_voice_end") else null
                put(id) {
                    it.copy(draft = it.draft.ifBlank { d.optString("he_draft").ifBlank { d.optString("he") } },
                        final = d.optString("he"), ru = d.optString("ru"), finalLag = lag, whisper = d.optString("asr") == "whisper")
                }
            }
        }
    }

    private fun put(id: Int, f: (Row) -> Row) {
        val at = rows.indexOfFirst { it.id == id }
        if (at >= 0) rows[at] = f(rows[at]) else { rows.add(f(Row(id))); if (rows.size > 60) rows.removeAt(0) }
    }

    // ---- inputs ----
    private var lastInputInfo = ""

    private fun describe(info: String): String {
        val (ns, agc) = effects
        val fx = listOfNotNull(
            if (config.ns) (if (ns == null) "шумодав Android недоступен" else "шумодав Android " + if (ns.enabled) "вкл" else "не включился") else null,
            if (config.agc) (if (agc == null) "автогромкость недоступна" else "автогромкость " + if (agc.enabled) "вкл" else "не включилась") else null,
        )
        return (listOf(info) + fx).joinToString(" · ")
    }

    @SuppressLint("MissingPermission")
    fun open(context: Context, am: AudioManager): AudioInput? {
        val c = config
        val input: AudioInput? = when (c.src) {
            Src.CH0, Src.CH1, Src.CH2, Src.ARRAY_MIX, Src.ARRAY_ALIGNED -> MultiMicInput.open(context, am,
                when (c.src) { Src.CH0 -> 0; Src.CH1 -> 1; Src.CH2 -> 2; Src.ARRAY_MIX -> MultiMicInput.MIX; else -> MultiMicInput.ALIGNED },
                keepWav = false, onLags = { l -> ui { lags = l } })
                ?.also { lastInputInfo = "${c.src.title}: ${it.sourceName}, 3 канала 48 кГц" }
            Src.BLUETOOTH -> BtInput.open(am)?.also { lastInputInfo = "Bluetooth: ${it.label}" }
            else -> LabMicInput.open(am, c)?.also { lastInputInfo = it.info }
        }
        if (input == null) {
            lastInputInfo = when (c.src) {
                Src.BLUETOOTH -> "Bluetooth-микрофон не найден: подключите гарнитуру"
                Src.UNPROCESSED -> "UNPROCESSED телефон не дал"
                else -> "${c.src.title}: телефон отказал"
            }
            ui { got = "✕ $lastInputInfo" }
            Trace.event("lab_input_failed", "src" to c.src.key)
            return null
        }
        val session = (input as? LabMicInput)?.session ?: (input as? MultiMicInput)?.session ?: (input as? BtInput)?.session
        effects = if (session != null) {
            (if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(session)?.apply { enabled = c.ns } }.getOrNull() else null) to
                (if (AutomaticGainControl.isAvailable()) runCatching { AutomaticGainControl.create(session)?.apply { enabled = c.agc } }.getOrNull() else null)
        } else null to null
        val text = describe(lastInputInfo)
        ui { got = "✓ $text" }
        Trace.event("lab_input", "src" to c.src.key, "got" to text)
        return object : AudioInput by input {
            override fun close() {
                effects.first?.release(); effects.second?.release(); effects = null to null
                input.close()
            }
        }
    }
}

/** One microphone at 16 kHz from a given source; for CAMCORDER the direction toward the back camera and its zoom. */
@SuppressLint("MissingPermission")
class LabMicInput private constructor(private val record: AudioRecord, override val label: String, val info: String) : AudioInput {
    override val silenced = false
    val session: Int get() = record.audioSessionId
    private var closed = false

    init { record.startRecording() }

    override fun read(out: ShortArray): Int = record.read(out, 0, out.size).let { if (it < 0) 0 else it }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { record.stop() }
        record.release()
    }

    companion object {
        fun open(am: AudioManager, c: SoundLab.Config): LabMicInput? {
            val src = when (c.src) {
                SoundLab.Src.MIC -> MediaRecorder.AudioSource.MIC
                SoundLab.Src.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
                SoundLab.Src.UNPROCESSED -> {
                    if (am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != "true") return null
                    MediaRecorder.AudioSource.UNPROCESSED
                }
                else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val r = try {
                AudioRecord(src, AudioInput.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(AudioRecord.getMinBufferSize(AudioInput.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), AudioInput.RATE * 2))
            } catch (e: Throwable) { return null }
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
            val parts = mutableListOf(c.src.title)
            if (c.src == SoundLab.Src.CAMCORDER) {
                if (c.direction) {
                    val ok = runCatching { r.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER) }.getOrDefault(false)
                    parts += if (ok) "направленный: да" else "направленный: телефон не дал"
                }
                if (c.zoom) {
                    val ok = runCatching { r.setPreferredMicrophoneFieldDimension(1f) }.getOrDefault(false)
                    parts += if (ok) "зум: да" else "зум: телефон не дал"
                }
            }
            return LabMicInput(r, c.src.title, parts.joinToString(", "))
        }
    }
}

/** A Bluetooth headset's microphone: the app asks Android to route its communication audio to the headset (SCO). */
@SuppressLint("MissingPermission")
class BtInput private constructor(private val am: AudioManager, private val record: AudioRecord, override val label: String) : AudioInput {
    override val silenced = false
    val session: Int get() = record.audioSessionId
    private var closed = false

    init { record.startRecording() }

    override fun read(out: ShortArray): Int = record.read(out, 0, out.size).let { if (it < 0) 0 else it }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { record.stop() }
        record.release()
        runCatching { am.clearCommunicationDevice() }
    }

    companion object {
        private val BT = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)

        fun open(am: AudioManager): BtInput? {
            val dev = am.availableCommunicationDevices.firstOrNull { it.type in BT } ?: return null
            if (!am.setCommunicationDevice(dev)) return null
            val inputDev = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type in BT }
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, AudioInput.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, AudioInput.RATE * 2)
            } catch (e: Throwable) { am.clearCommunicationDevice(); return null }
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); am.clearCommunicationDevice(); return null }
            if (inputDev != null) r.setPreferredDevice(inputDev)
            return BtInput(am, r, dev.productName?.toString()?.ifBlank { null } ?: "гарнитура")
        }
    }
}
