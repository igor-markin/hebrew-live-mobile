package com.markin.hebrewlive

import android.content.Context
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import com.markin.hebrewlive.shell.ShellLink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * App side of call audio: the app's own shell process ([ShellLink], started over Wireless debugging) and its
 * [ICallAudio] binder. No Shizuku.
 */
class CallAudio(private val context: Context) {
    companion object {
        /** Sources of my own voice, in the order tried ([openMine]). */
        val MINE_SOURCES = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        )
    }

    enum class State { NOT_PAIRED, OFF, STARTING, READY }

    @Volatile var lastError: String = ""
        private set
    @Volatile private var allowedFor: ICallAudio? = null

    init {
        ShellLink.listeners += {
            val s = ShellLink.service
            if (s != null && allowedFor?.asBinder() != s.asBinder()) {
                allowedFor = s
                Thread { allowCallControl(s) }.start()
            }
        }
    }

    private val service: ICallAudio? get() = ShellLink.service?.takeIf { it.asBinder().pingBinder() }

    fun state(): State = when (ShellLink.state(context)) {
        ShellLink.State.READY -> State.READY
        ShellLink.State.STARTING -> State.STARTING
        ShellLink.State.NOT_PAIRED -> State.NOT_PAIRED
        ShellLink.State.OFF -> State.OFF
    }

    /** Why the last start failed, for the setup screen. */
    val startError: String get() = ShellLink.lastError

    /** Starts the shell process if it should run and does not (at most once a minute; [force]: now). */
    fun bind(force: Boolean = false) = ShellLink.kick(context, force)

    /**
     * Opens the other side's voice of the current call (VOICE_DOWNLINK, as the desktop's phone mode),
     * falling back to both sides (VOICE_CALL). Any thread except main; waits up to 5 s for the service.
     */
    fun open(): CallStream? {
        val s = service ?: run {
            val came = CountDownLatch(1)
            val listener: () -> Unit = { if (service != null) came.countDown() }
            ShellLink.listeners += listener
            try {
                ShellLink.kick(context)
                came.await(5, TimeUnit.SECONDS)
            } finally {
                ShellLink.listeners -= listener
            }
            service
        } ?: run {
            lastError = "звук звонка не подключён: ${ShellLink.lastError.ifEmpty { "процесс не запущен" }}"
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

    /**
     * My own voice in the current call (VOICE_UPLINK) beside the other side's, for the call recording; null when
     * Android does not give a second call recording. Any thread except main.
     */
    fun openSecond(): CallStream? {
        val s = service ?: return null
        return try {
            val fd = s.startSecond(MediaRecorder.AudioSource.VOICE_UPLINK)
            if (fd == null) {
                lastError = s.info()
                null
            } else CallStream(s, fd, MediaRecorder.AudioSource.VOICE_UPLINK, slot = 1)
        } catch (e: Throwable) {
            lastError = e.toString()
            null
        }
    }

    /**
     * My own voice from the microphone during a call through the app (0.22, [MyVoice]), from the first source of
     * [MINE_SOURCES] after `after` that opens. Pixel 06.12 13:26: VOICE_COMMUNICATION gave only zeros in
     * MODE_CALL_REDIRECT, VOICE_RECOGNITION −29 dBFS (12:53). Null with [lastError] when none opens.
     */
    fun openMine(after: Int? = null): CallStream? {
        val s = service ?: run {
            lastError = "нет служебного процесса"
            return null
        }
        val from = after?.let { MINE_SOURCES.indexOf(it) + 1 } ?: 0
        return try {
            for (source in MINE_SOURCES.drop(from)) {
                val fd = s.startMine(source)
                if (fd != null) return CallStream(s, fd, source, slot = 2)
                lastError = s.info()
            }
            if (from >= MINE_SOURCES.size) lastError = "других источников нет"
            null
        } catch (e: Throwable) {
            lastError = "$e (старый служебный процесс?)"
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
        val s = service ?: return false
        return try {
            s.key(code) == 0
        } catch (e: Throwable) {
            lastError = e.toString()
            false
        }
    }

    val isConnected: Boolean get() = service != null

    /** `getevent` of `ms` in the shell process (0.26.0), or null without one (an older one has no such call). */
    fun captureProbe(ms: Int): String? = runCatching { service?.captureProbe(ms) }.getOrElse { "error: $it" }

    fun inputEvents(ms: Int): String? = runCatching { service?.inputEvents(ms) }.getOrNull()

    /** Asks the shell to let [CallWatch] follow calls: Telecom binds it from the next call on. */
    private fun allowCallControl(s: ICallAudio) {
        val out = try { s.allowCallControl(context.packageName) } catch (e: Throwable) { "error: $e" }
        Trace.event("call_control", "result" to out)
    }

}

/** PCM from the shell process; read() fills whole 100 ms blocks. */
class CallStream(private val service: ICallAudio, fd: ParcelFileDescriptor, val source: Int, private val slot: Int = 0) : AudioInput {
    private val input = ParcelFileDescriptor.AutoCloseInputStream(fd)
    private val bytes = ByteArray(LiveEngine.RATE / 10 * 2)
    private var checked = 0L
    @Volatile private var silent = false

    override val label: String
        get() = when (source) {
            MediaRecorder.AudioSource.VOICE_DOWNLINK -> "звонок, голос собеседника"
            MediaRecorder.AudioSource.VOICE_UPLINK -> "звонок, мой голос"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "мой микрофон (связь)"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "мой микрофон (распознавание)"
            MediaRecorder.AudioSource.MIC -> "мой микрофон"
            else -> "звонок, обе стороны"
        }

    @Volatile private var closed = false

    override fun read(out: ShortArray): Int {
        var got = 0
        while (got < bytes.size) {
            // closed under the read by LiveEngine.stop(): the end of the stream, not an error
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
            when (slot) {
                1 -> service.stopSecond()
                2 -> service.stopMine()
                else -> service.stop()
            }
        } catch (_: Throwable) {
        }
        try {
            input.close()
        } catch (_: Throwable) {
        }
    }
}
