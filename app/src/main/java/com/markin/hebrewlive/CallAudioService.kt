package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.IOException
import java.io.OutputStream

/**
 * The call-audio service, run by Shizuku as the shell user (a Shizuku user service), the same way scrcpy and call
 * recorders get call audio without root. An ordinary app is silenced by Android during a phone call; the shell user
 * is not. The audio goes to the app through a pipe.
 */
class CallAudioService() : ICallAudio.Stub() {
    /** Shizuku 13+ prefers the constructor with a Context; it calls it on the process's main thread. */
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    init {
        // AudioRecord needs an ActivityThread with a system context, made on the main thread (see ShellEnv)
        runCatching { ShellEnv.prepare() }.onFailure { Log.w("HebrewLiveCall", "shell environment", it) }
    }

    /** One AudioRecord and the thread that pumps it into a pipe. */
    private inner class Slot(val record: AudioRecord, val pump: Thread) {
        @Volatile var running = true
        fun stop() {
            running = false
            // After a call ends the source gives nothing and the pump waits in read(): stop() wakes it, so the pipe
            // closes and the app's read ends too (Pixel 29.11: the next call's session found the old loop still reading).
            try {
                record.stop()
            } catch (_: Throwable) {
            }
            pump.join(1000)
        }
    }

    private var first: Slot? = null
    @Volatile private var info = "не запускалась"

    override fun start(source: Int): ParcelFileDescriptor? = withShellIdentity {
        synchronized(this) {
            stopLocked()
            ShellEnv.prepare()
            val (slot, fd) = begin(source) ?: return@withShellIdentity null
            first = slot
            fd
        }
    }

    /** Opens `source`, starts it and its pump; null with [info] saying why. */
    private fun begin(source: Int, what: String = ""): Pair<Slot, ParcelFileDescriptor>? {
        val opened = open(source) ?: return null
        val (rec, rate) = opened
        val pipe = ParcelFileDescriptor.createPipe()
        try {
            rec.startRecording()
        } catch (e: Throwable) {
            info = "${what}startRecording: ${describe(e)}"
            rec.release()
            pipe.forEach { it.close() }
            return null
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            info = "${what}источник $source не пишет (занят)"
            rec.release()
            pipe.forEach { it.close() }
            return null
        }
        info = "${what}uid ${Process.myUid()}, источник $source, $rate Гц"
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        lateinit var slot: Slot
        val pump = Thread({ pumpLoop(slot, rate, out) }, "call-audio-$source")
        slot = Slot(rec, pump)
        pump.start()
        return slot to pipe[0]
    }

    override fun silenced(): Int = withShellIdentity {
        val rec = first?.record ?: return@withShellIdentity -1
        when (rec.activeRecordingConfiguration?.isClientSilenced) {
            true -> 1
            false -> 0
            null -> -1
        }
    }

    override fun info(): String = info

    override fun stop() = withShellIdentity { synchronized(this) { stopLocked() } }

    override fun key(keyCode: Int): Int = withShellIdentity {
        try {
            val p = Runtime.getRuntime().exec(arrayOf("/system/bin/input", "keyevent", keyCode.toString()))
            p.waitFor()
        } catch (e: Throwable) {
            info = "input keyevent: $e"
            -1
        }
    }

    override fun allowCallControl(pkg: String): String = withShellIdentity {
        val out = StringBuilder()
        for (op in listOf("MANAGE_ONGOING_CALLS", "android:manage_ongoing_calls")) {
            try {
                val p = Runtime.getRuntime().exec(arrayOf("/system/bin/appops", "set", pkg, op, "allow"))
                val text = (p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()).trim()
                val code = p.waitFor()
                out.append("$op: $code $text; ")
                if (code == 0 && text.isEmpty()) break
            } catch (e: Throwable) {
                out.append("$op: error: $e; ")
            }
        }
        // «Ответить с Тиргум» (0.53.0): TelecomManager.acceptRingingCall when Telecom has not bound CallWatch
        try {
            val p = Runtime.getRuntime().exec(arrayOf("/system/bin/pm", "grant", pkg, "android.permission.ANSWER_PHONE_CALLS"))
            val text = (p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()).trim()
            out.append("ANSWER_PHONE_CALLS: ${p.waitFor()} $text")
        } catch (e: Throwable) {
            out.append("ANSWER_PHONE_CALLS: error: $e")
        }
        out.toString().trim()
    }

    private val audio: AudioManager get() = ShellContext.instance.getSystemService(AudioManager::class.java)

    override fun micMute(on: Boolean): String = withShellIdentity {
        try {
            ShellEnv.prepare()
            audio.isMicrophoneMute = on
            "mic muted ${audio.isMicrophoneMute}, mode ${audio.mode}"
        } catch (e: Throwable) {
            "mute: ${describe(e)}"
        }
    }

    override fun destroy() {
        stop()
        System.exit(0)
    }

    private fun stopLocked() {
        first?.stop()
        first = null
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): Pair<AudioRecord, Int>? {
        for (rate in intArrayOf(AudioInput.RATE, 48000)) {
            try {
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord.Builder()
                    .setContext(ShellContext.instance)
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(min, rate * 2))
                    .build()
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec to rate
                rec.release()
                info = "источник $source, $rate Гц: не инициализирован"
            } catch (e: Throwable) {
                Log.w(TAG, "open source $source at $rate Hz", e)
                info = "источник $source, $rate Гц: ${describe(e)}"
            }
        }
        return null
    }

    /** Reads 100 ms blocks, brings 48 kHz down to 16 kHz by averaging threes, writes PCM to the pipe. */
    private fun pumpLoop(slot: Slot, rate: Int, out: OutputStream) {
        val rec = slot.record
        val factor = rate / AudioInput.RATE
        val input = ShortArray(rate / 10)
        val bytes = ByteArray(input.size / factor * 2)
        try {
            while (slot.running) {
                val n = rec.read(input, 0, input.size)
                if (n <= 0) {
                    if (n < 0) {
                        info = "read: $n"
                        break
                    }
                    continue
                }
                val m = n / factor
                for (i in 0 until m) {
                    var sum = 0
                    for (k in 0 until factor) sum += input[i * factor + k]
                    val v = sum / factor
                    bytes[2 * i] = (v and 0xFF).toByte()
                    bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
                }
                out.write(bytes, 0, m * 2)
            }
        } catch (_: IOException) {
            // The app closed its end: it stopped listening.
        } finally {
            slot.running = false
            try {
                rec.stop()
            } catch (_: Throwable) {
            }
            rec.release()
            try {
                out.close()
            } catch (_: IOException) {
            }
        }
    }

    private inline fun <T> withShellIdentity(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try {
            return block()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    companion object {
        private const val TAG = "HebrewLiveCall"
        private const val RATE = 16000
        /** The error with its causes, so a reflection failure says what actually went wrong. */
        fun describe(e: Throwable): String {
            val parts = mutableListOf<String>()
            var t: Throwable? = e
            while (t != null && parts.size < 4) {
                if (t !is java.lang.reflect.InvocationTargetException) parts += t.toString()
                t = t.cause.takeIf { it !== t }
            }
            return parts.ifEmpty { listOf(e.toString()) }.joinToString(" ← ").take(400)
        }
    }
}

/**
 * Makes the shell process look enough like an app for AudioRecord, as scrcpy does
 * (Workarounds.java): bound application info and an initial Application for com.android.shell.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi")
internal object ShellEnv {
    private val activityThreadClass by lazy { Class.forName("android.app.ActivityThread") }
    /**
     * As scrcpy does: a bare ActivityThread made current, which is enough for a system context. Not systemMain(),
     * which also attaches as the system process. Either one builds a Handler on the calling thread's looper.
     */
    private val activityThread: Any by lazy {
        activityThreadClass.getDeclaredMethod("currentActivityThread").invoke(null) ?: run {
            val thread = activityThreadClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            activityThreadClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
            thread
        }
    }
    val systemContext: Context by lazy {
        activityThreadClass.getDeclaredMethod("getSystemContext").invoke(activityThread) as Context
    }
    @Volatile private var prepared = false

    /** Creates the ActivityThread (on the main thread: the service's constructor) and the workarounds; once. */
    @Synchronized
    fun prepare() {
        if (prepared) return
        activityThread
        systemContext
        prepared = true
        attempt("configuration controller") {
            val controllerClass = Class.forName("android.app.ConfigurationController")
            val internalClass = Class.forName("android.app.ActivityThreadInternal")
            val controller = controllerClass.getDeclaredConstructor(internalClass).apply { isAccessible = true }
                .newInstance(activityThread)
            field("mConfigurationController").set(activityThread, controller)
        }
        attempt("bound application") {
            val bindDataClass = Class.forName("android.app.ActivityThread\$AppBindData")
            val bindData = bindDataClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val appInfo = ApplicationInfo().apply { packageName = ShellContext.PACKAGE }
            bindDataClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(bindData, appInfo)
            field("mBoundApplication").set(activityThread, bindData)
        }
        attempt("initial application") {
            val app = Instrumentation.newApplication(Application::class.java, ShellContext.instance)
            field("mInitialApplication").set(activityThread, app)
        }
    }

    private fun field(name: String) = activityThreadClass.getDeclaredField(name).apply { isAccessible = true }

    private inline fun attempt(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            Log.w("HebrewLiveCall", "shell workaround '$what' failed", e)
        }
    }
}

/** The system context presented as com.android.shell, uid 2000, for AudioRecord's permission checks. */
internal class ShellContext private constructor() : ContextWrapper(ShellEnv.systemContext) {
    override fun getPackageName(): String = PACKAGE
    override fun getOpPackageName(): String = PACKAGE
    override fun getAttributionSource(): AttributionSource =
        AttributionSource.Builder(Process.SHELL_UID).setPackageName(PACKAGE).build()
    override fun getDeviceId(): Int = Context.DEVICE_ID_DEFAULT
    override fun getApplicationContext(): Context = this

    companion object {
        const val PACKAGE = "com.android.shell"
        val instance: ShellContext by lazy { ShellContext() }
    }
}
