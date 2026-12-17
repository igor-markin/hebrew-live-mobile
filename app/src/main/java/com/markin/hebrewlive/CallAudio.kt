package com.markin.hebrewlive

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** True while the phone is in a call: MODE_IN_CALL, or MODE_CALL_REDIRECT (5) on builds that still report it. */
fun inCall(mode: Int): Boolean = mode == android.media.AudioManager.MODE_IN_CALL || mode == 5

/**
 * App side of call audio: Shizuku (Shizuku Next on the phone), its permission, and [CallAudioService], which Shizuku
 * runs as the shell user and which hands back its [ICallAudio] binder.
 */
class CallAudio(private val context: Context) {
    enum class State { NO_SHIZUKU, NO_PERMISSION, STARTING, READY }

    @Volatile var lastError: String = ""
        private set
    @Volatile private var service: ICallAudio? = null
    @Volatile private var connected = CountDownLatch(1)
    @Volatile private var binding = false
    @Volatile private var lastBind = 0L

    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, CallAudioService::class.java.name))
        .daemon(false)
        .processNameSuffix("callaudio")
        .debuggable(false)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            val s = if (binder != null && binder.pingBinder()) ICallAudio.Stub.asInterface(binder) else null
            service = s
            connected.countDown()
            Trace.event("call_access", "event" to "connected", "ok" to (s != null))
            s?.let { Thread { allowCallControl(it) }.start() }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            service = null
            connected = CountDownLatch(1)
            Trace.event("call_access", "event" to "disconnected")
        }
    }

    private val alive: ICallAudio? get() = service?.takeIf { it.asBinder().pingBinder() }

    /** Shizuku itself: running and new enough, and this app allowed. */
    private fun shizuku(): State = try {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> State.NO_SHIZUKU
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
            else -> State.READY
        }
    } catch (e: Throwable) {
        lastError = e.toString()
        State.NO_SHIZUKU
    }

    fun state(): State {
        val s = shizuku()
        if (s != State.READY) return s
        return if (alive != null) State.READY else State.STARTING
    }

    /** Why the last start failed, for the setup screen. */
    val startError: String get() = lastError

    /** Shows Shizuku's own dialog; the answer comes to [onResult] (main thread). */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { onResult(true); return }
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQUEST) return
                    Shizuku.removeRequestPermissionResultListener(this)
                    onResult(grantResult == PackageManager.PERMISSION_GRANTED)
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(REQUEST)
        } catch (e: Throwable) {
            lastError = e.toString()
            onResult(false)
        }
    }

    /** Starts the shell process if Shizuku allows it and it does not run (at most every 10 s; [force]: now). Main thread. */
    fun bind(force: Boolean = false) {
        if (alive != null || shizuku() != State.READY) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && (binding || now - lastBind < 10_000)) return
        lastBind = now
        binding = true
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            binding = false
            lastError = e.toString()
            Trace.error("call_access_bind", e)
        }
    }

    /**
     * Opens the other side's voice of the current call (VOICE_DOWNLINK, as the desktop's phone mode),
     * falling back to both sides (VOICE_CALL). Any thread except main; waits up to 5 s for the service.
     */
    fun open(): CallStream? {
        val s = alive ?: run {
            android.os.Handler(android.os.Looper.getMainLooper()).post { bind(force = true) }
            connected.await(5, TimeUnit.SECONDS)
            alive
        } ?: run {
            lastError = "звук звонка не подключён: ${when (shizuku()) {
                State.NO_SHIZUKU -> "Shizuku не запущен"
                State.NO_PERMISSION -> "нет разрешения Shizuku"
                else -> lastError.ifEmpty { "служба не ответила" }
            }}"
            return null
        }
        return try {
            for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_DOWNLINK, MediaRecorder.AudioSource.VOICE_CALL)) {
                val fd = s.start(source)
                if (fd != null) return CallStream(s, fd, source)
                lastError = s.info()
            }
            null
        } catch (e: Throwable) {
            lastError = e.toString()
            null
        }
    }

    /** Presses one digit in the call through the dialer in front: true when the key went out (not that it was heard). */
    fun key(digit: Char): Boolean {
        val code = when (digit) {
            in '0'..'9' -> android.view.KeyEvent.KEYCODE_0 + (digit - '0')
            '*' -> android.view.KeyEvent.KEYCODE_STAR
            '#' -> android.view.KeyEvent.KEYCODE_POUND
            else -> return false
        }
        val s = alive ?: return false
        return try {
            s.key(code) == 0
        } catch (e: Throwable) {
            lastError = e.toString()
            false
        }
    }

    /** Mutes or unmutes the phone's microphone in the shell process (without Telecom): the state after, or why not. */
    fun micMute(on: Boolean): String {
        val s = alive ?: return "нет служебного процесса"
        val out = runCatching { s.micMute(on) }.getOrElse { "binder: ${it.message}" }
        Trace.event("call_mic_mute", "on" to on, "result" to out)
        return out
    }

    val isConnected: Boolean get() = alive != null

    /** Trial 16.12 (T-737): the call through the app; `out` 0 as a call, 1 headphones or loudspeaker, 2 earpiece as media. */
    fun redirect(on: Boolean, out: Int): String =
        alive?.let { s -> runCatching { s.redirect(on, out) }.getOrElse { "binder: ${it.message}" } } ?: "нет служебного процесса"

    fun relayVolume(gain: Float): String =
        alive?.let { s -> runCatching { s.relayVolume(gain) }.getOrElse { "binder: ${it.message}" } } ?: "нет служебного процесса"

    fun relayInfo(): String = runCatching { alive?.relayInfo() }.getOrNull().orEmpty()

    /** `getevent` of `ms` in the shell process (0.26.0), or null without one (an older one has no such call). */
    fun captureProbe(ms: Int): String? = runCatching { alive?.captureProbe(ms) }.getOrElse { "error: $it" }

    /** Asks the shell to let [CallWatch] follow calls: Telecom binds it from the next call on. */
    private fun allowCallControl(s: ICallAudio) {
        val out = try { s.allowCallControl(context.packageName) } catch (e: Throwable) { "error: $e" }
        Trace.event("call_control", "result" to out)
    }

    companion object {
        private const val REQUEST = 7371
    }
}

/** PCM from the shell process; read() fills whole 100 ms blocks. */
class CallStream(private val service: ICallAudio, fd: ParcelFileDescriptor, val source: Int) : AudioInput {
    private val input = ParcelFileDescriptor.AutoCloseInputStream(fd)
    private val bytes = ByteArray(AudioInput.RATE / 10 * 2)
    private var checked = 0L
    @Volatile private var silent = false

    override val label: String
        get() = when (source) {
            MediaRecorder.AudioSource.VOICE_DOWNLINK -> "звонок, голос собеседника"
            MediaRecorder.AudioSource.VOICE_UPLINK -> "звонок, мой голос"
            else -> "звонок, обе стороны"
        }

    @Volatile private var closed = false

    override fun read(out: ShortArray): Int {
        var got = 0
        while (got < bytes.size) {
            // closed under the read when the session stops: the end of the stream, not an error
            val n = try { input.read(bytes, got, bytes.size - got) } catch (e: java.io.IOException) { -1 }
            if (n < 0) return if (got == 0) -1 else got / 2
            got += n
        }
        val samples = got / 2
        for (i in 0 until samples) {
            out[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
        }
        return samples
    }

    override val silenced: Boolean
        get() {
            val now = System.currentTimeMillis()
            if (now - checked > 1000) {
                checked = now
                silent = try {
                    service.silenced() == 1
                } catch (_: Throwable) {
                    false
                }
            }
            return silent
        }

    /** Once: a second close (the loop's own after stop() closed it) must not stop a stream the next session opened. */
    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        try {
            service.stop()
        } catch (_: Throwable) {
        }
        try {
            input.close()
        } catch (_: Throwable) {
        }
    }
}
