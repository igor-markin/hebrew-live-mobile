package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.IOException
import java.io.OutputStream

/**
 * The call-audio service of the app's own shell process ([com.markin.hebrewlive.shell.ShellMain]), started as the
 * shell user over Wireless debugging, the same way scrcpy and call recorders get call audio without root. An ordinary app is silenced by Android
 * during a phone call; the shell user is not. The audio goes to the app through a pipe.
 */
class CallAudioService() : ICallAudio.Stub() {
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
    private var second: Slot? = null
    private var mine: Slot? = null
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

    override fun startSecond(source: Int): ParcelFileDescriptor? = withShellIdentity {
        synchronized(this) {
            second?.stop()
            second = null
            ShellEnv.prepare()
            val (slot, fd) = begin(source, "второй ") ?: return@withShellIdentity null
            second = slot
            fd
        }
    }

    override fun stopSecond() = withShellIdentity {
        synchronized(this) {
            second?.stop()
            second = null
        }
    }

    override fun startMine(source: Int): ParcelFileDescriptor? = withShellIdentity {
        synchronized(this) {
            mine?.stop()
            mine = null
            ShellEnv.prepare()
            val (slot, fd) = begin(source, "мой ") ?: return@withShellIdentity null
            mine = slot
            fd
        }
    }

    override fun stopMine() = withShellIdentity {
        synchronized(this) {
            mine?.stop()
            mine = null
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
        out.toString().trim()
    }

    override fun relaunch(apk: String, version: Int): String = withShellIdentity {
        try {
            com.markin.hebrewlive.shell.ShellMain.relaunch(apk, version)
        } catch (e: Throwable) {
            "error: ${describe(e)}"
        }
    }

    // ---- voice into the call (probe 0.21.0) ----------------------------------------------------------------------

    private val audio: AudioManager get() = ShellContext.instance.getSystemService(AudioManager::class.java)

    override fun playToCall(pcm: ParcelFileDescriptor, skip: Int, rate: Int, how: Int): String = withShellIdentity {
        val data = try {
            ParcelFileDescriptor.AutoCloseInputStream(pcm).use { it.skip(skip.toLong()); it.readBytes() }
        } catch (e: Throwable) {
            return@withShellIdentity "read: ${describe(e)}"
        }
        ShellEnv.prepare()
        // Only during a call: outside one the call-assistant track's writes block for good and keep the in-call
        // output busy (Pixel 06.12 11:28: pressed with no call, the track hung on until the process ended).
        val mode = audio.mode
        if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION && mode != MODE_CALL_REDIRECT)
            return@withShellIdentity "нет звонка (mode $mode)"
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val track: AudioTrack = try {
            if (how == 0) {
                AudioManager::class.java.getMethod("getCallUplinkInjectionAudioTrack", AudioFormat::class.java)
                    .invoke(audio, format) as AudioTrack
            } else {
                val attrs = AudioAttributes.Builder().apply {
                    AudioAttributes.Builder::class.java.getMethod("setSystemUsage", Int::class.javaPrimitiveType)
                        .invoke(this, USAGE_CALL_ASSISTANT)
                }.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate))
                    .build()
            }
        } catch (e: Throwable) {
            return@withShellIdentity "track ${if (how == 0) "injection" else "call_assistant"}: ${describe(e)}"
        }
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) return@withShellIdentity "track not initialized"
            track.play()
            var written = 0
            // never longer than the speech and 3 s more: a write that does not move ends the attempt
            val until = System.nanoTime() + (data.size / 2 * 1_000_000_000L / rate) + 3_000_000_000L
            while (written < data.size) {
                val n = track.write(data, written, minOf(8192, data.size - written), AudioTrack.WRITE_NON_BLOCKING)
                if (n < 0) return@withShellIdentity "write: $n after $written bytes"
                written += n
                if (n == 0) {
                    if (System.nanoTime() > until) return@withShellIdentity "write stalled after $written of ${data.size} bytes, mode ${audio.mode}"
                    Thread.sleep(10)
                }
            }
            val routed = track.routedDevice?.let { "${it.type}:${it.productName}" } ?: "?"
            // let the tail play out
            Thread.sleep(300L + (track.bufferSizeInFrames * 1000L / rate))
            track.stop()
            "ok: ${data.size / 2} frames at $rate Hz, routed $routed, mode ${audio.mode}, mic muted ${audio.isMicrophoneMute}"
        } catch (e: Throwable) {
            "play: ${describe(e)}"
        } finally {
            track.release()
        }
    }

    override fun micMute(on: Boolean): String = withShellIdentity {
        try {
            ShellEnv.prepare()
            audio.isMicrophoneMute = on
            "mic muted ${audio.isMicrophoneMute}, mode ${audio.mode}"
        } catch (e: Throwable) {
            "mute: ${describe(e)}"
        }
    }

    @SuppressLint("MissingPermission")
    override fun micLevel(ms: Int): String = withShellIdentity {
        ShellEnv.prepare()
        val rate = LiveEngine.RATE
        val rec = try {
            AudioRecord.Builder().setContext(ShellContext.instance).setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(rate * 2).build()
        } catch (e: Throwable) {
            return@withShellIdentity "record: ${describe(e)}"
        }
        try {
            rec.startRecording()
            val buf = ShortArray(rate * ms / 1000)
            var got = 0
            while (got < buf.size) {
                val n = rec.read(buf, got, buf.size - got)
                if (n <= 0) break
                got += n
            }
            var sum = 0.0
            for (i in 0 until got) sum += buf[i].toDouble() * buf[i]
            val rms = Math.sqrt(sum / maxOf(got, 1)) / 32768.0
            val db = if (rms > 0) 20 * Math.log10(rms) else -120.0
            val silenced = rec.activeRecordingConfiguration?.isClientSilenced
            String.format(java.util.Locale.US, "mic %.1f dBFS over %d ms, silenced %s, muted %s", db, got * 1000 / rate, silenced, audio.isMicrophoneMute)
        } catch (e: Throwable) {
            "level: ${describe(e)}"
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    // ---- call through the app (probe 0.21.1) ------------------------------------------------------------------

    /** The relay of the other side's voice to Igor while the call is redirected; null when not. */
    @Volatile private var relay: Thread? = null
    @Volatile private var relayOn = false
    @Volatile private var relayTo = ""
    @Volatile private var relayLine = ""
    @Volatile private var relayRecord: AudioRecord? = null
    /** The other side's loudness in the redirect (0.24.5), and the track it plays on. */
    @Volatile private var relayGain = 1f
    @Volatile private var relayTrack: AudioTrack? = null

    override fun captureProbe(ms: Int): String = withShellIdentity {
        val out = StringBuilder()
        if (first != null) return@withShellIdentity "занят: идёт запись звонка"
        for ((source, name) in listOf(3 to "VOICE_DOWNLINK", 4 to "VOICE_CALL", 8 to "REMOTE_SUBMIX", 7 to "VOICE_COMMUNICATION", 1 to "MIC")) {
            val opened = open(source)
            if (opened == null) { out.append("$name: не открылся ($info)\n"); continue }
            val (rec, rate) = opened
            try {
                rec.startRecording()
                val buf = ShortArray(rate / 10)
                var energy = 0.0; var n = 0L; var zeros = 0L; var peak = 0
                val until = System.nanoTime() + ms * 1_000_000L
                while (System.nanoTime() < until) {
                    val got = rec.read(buf, 0, buf.size)
                    if (got <= 0) break
                    for (i in 0 until got) { val v = buf[i].toInt(); energy += v.toDouble() * v; if (v == 0) zeros++; peak = maxOf(peak, Math.abs(v)) }
                    n += got
                }
                val silenced = rec.activeRecordingConfiguration?.isClientSilenced
                val db = 10 * Math.log10(energy / maxOf(n, 1) / (32768.0 * 32768.0) + 1e-12)
                out.append("$name: $rate Гц, ${n * 1000 / rate} мс, ${"%.1f".format(java.util.Locale.US, db)} dBFS, пик $peak, нулей ${zeros * 100 / maxOf(n, 1)} %, silenced $silenced\n")
            } catch (e: Throwable) {
                out.append("$name: ${describe(e)}\n")
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }
        runCatching {
            val am = ShellContext.instance.getSystemService(android.media.AudioManager::class.java)
            out.append("mode ${am.mode}\n")
            for (c in am.activePlaybackConfigurations) out.append("play: ${c.audioAttributes}\n")
            for (c in am.activeRecordingConfigurations) out.append("rec: source ${c.clientAudioSource} silenced ${c.isClientSilenced}\n")
        }.onFailure { out.append("AudioManager: ${describe(it)}\n") }
        runCatching {
            val p = ProcessBuilder("/system/bin/dumpsys", "audio").redirectErrorStream(true).start()
            val lines = p.inputStream.bufferedReader().readLines()
            p.waitFor()
            lines.filter { l -> listOf("whatsapp", "telegram", "VOICE_COMMUNICATION", "capture policy", "allowedCapturePolicy", "AudioPlaybackConfiguration").any { l.contains(it, ignoreCase = true) } }
                .take(40).forEach { out.append("dumpsys: ").append(it.trim().take(300)).append('\n') }
        }.onFailure { out.append("dumpsys: ${describe(it)}\n") }
        out.toString().take(12_000)
    }

    override fun inputEvents(ms: Int): String = withShellIdentity {
        try {
            val p = ProcessBuilder("/system/bin/getevent", "-lt").redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (out.length < 16_000 && ("EV_KEY" in line || "EV_SW" in line || line.startsWith("add device") || "name:" in line))
                            synchronized(out) { out.append(line.trim()).append('\n') }
                    }
                }
            }.apply { isDaemon = true; start() }
            Thread.sleep(ms.toLong().coerceIn(100, 120_000))
            p.destroy()
            reader.join(500)
            synchronized(out) { out.toString() }
        } catch (e: Throwable) {
            "error: $e"
        }
    }

    override fun relayVolume(gain: Float): String {
        relayGain = gain.coerceIn(0f, 1f)
        val t = relayTrack
        val r = t?.let { runCatching { it.setVolume(relayGain) }.fold({ c -> "setVolume $c" }, { e -> describe(e) }) } ?: "нет перевода звонка"
        return "громкость собеседника ${"%.2f".format(java.util.Locale.US, relayGain)}: $r"
    }

    /** When the app last said the call goes on (each `redirect(true)`); the watchdog ends the redirect without it. */
    @Volatile private var relayAlive = 0L

    @SuppressLint("MissingPermission")
    override fun redirect(on: Boolean, out: Int): String = withShellIdentity {
        // how long each step takes (0.24.1: turning the translation on took 3.5 s in the call of 06.12 16:13)
        val t0 = System.nanoTime()
        var last = t0
        val steps = StringBuilder()
        fun step(name: String) {
            val now = System.nanoTime()
            steps.append(name).append(' ').append((now - last) / 1_000_000).append(" мс, ")
            last = now
        }
        ShellEnv.prepare()
        step("prepare")
        synchronized(this) {
            step("lock")
            if (!on) {
                stopRelayLocked()
                step("stop")
                // 10.12: ~2 s of the other side's speech are lost while the call goes back from «Сказать»; each step
                // of the way back is timed to find where
                return@withShellIdentity "выкл: mode ${audio.mode}; $relayLine; шаги: ${steps}${stopSteps}всего ${(System.nanoTime() - t0) / 1_000_000} мс"
            }
            if (relay != null) {
                relayAlive = System.nanoTime()
                return@withShellIdentity "уже вкл: mode ${audio.mode}; $relayLine"
            }
            val before = audio.mode
            if (before != AudioManager.MODE_IN_CALL && before != MODE_CALL_REDIRECT) return@withShellIdentity "нет звонка (mode $before)"
            val interceptable = runCatching {
                AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(audio) as Boolean
            }.getOrElse { return@withShellIdentity "interceptable: ${describe(it)}" }
            if (!interceptable) return@withShellIdentity "телефон не даёт звук звонка приложению (isPstnCallAudioInterceptable false)"
            step("interceptable")
            try {
                audio.mode = MODE_CALL_REDIRECT
            } catch (e: Throwable) {
                return@withShellIdentity "setMode: ${describe(e)}"
            }
            step("setMode")
            val rate = LiveEngine.RATE
            val record = try {
                val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
                AudioManager::class.java.getMethod("getCallDownlinkExtractionAudioRecord", AudioFormat::class.java)
                    .invoke(audio, format) as AudioRecord
            } catch (e: Throwable) {
                runCatching { audio.mode = AudioManager.MODE_NORMAL }
                return@withShellIdentity "downlink: ${describe(e)}; mode ${audio.mode}"
            }
            step("downlink")
            // out 0: the earpiece as a voice call; 1: the loudspeaker as media (Pixel 06.12 12:27: with 0 Igor heard
            // nothing though the other side's level was -27 dBFS)
            val track = try {
                val attrs = AudioAttributes.Builder()
                    .setUsage(if (out == 0) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2))
                    .build().also { t ->
                        // 0.22 (Igor 06.12 «может быть в наушниках опыт будет лучше?»): headphones when connected, so
                        // the other side's voice does not reach my microphone; else the loudspeaker
                        if (out == 1) {
                            val all = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                            val dev = HEADPHONES.firstNotNullOfOrNull { type -> all.firstOrNull { it.type == type } }
                                ?: all.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                            dev?.let { t.setPreferredDevice(it) }
                            relayTo = when (dev?.type) {
                                null, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "динамик"
                                else -> "наушники ${dev.productName}"
                            }
                        } else relayTo = "трубка"
                    }
            } catch (e: Throwable) {
                record.release()
                runCatching { audio.mode = AudioManager.MODE_NORMAL }
                return@withShellIdentity "output: ${describe(e)}; mode ${audio.mode}"
            }
            step("track")
            relayOn = true
            relayAlive = System.nanoTime()
            relayRecord = record
            relayLine = "запускается"
            relay = Thread({ relayLoop(record, track, rate) }, "call-redirect").also { it.start() }
            // A blocked read() must not keep the mode when the call ends (Pixel 06.12 12:27: the call ended while
            // redirected and the mode stayed CALL_REDIRECT until the process died): the watchdog does not read. It
            // cannot ask Telecom either (12:53: «SystemFeaturesCache not initialized» in this process), so the app,
            // which follows the call, says every 2 s that it goes on.
            Thread({ watchdog() }, "call-redirect-watch").start()
            step("start")
            // no wait here any more (10.12: a 1.5 s sleep only let the status line say «downlink true», while my
            // microphone, opened after this call returns, missed «раз» of «раз два три»: it began 2.3 s after the press)
            val line = "вкл ($relayTo): mode $before → ${audio.mode}, mic muted ${audio.isMicrophoneMute}, " +
                "громкость звонка ${audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}; $relayLine"
            step("status")
            val timing = "шаги: ${steps}всего ${(System.nanoTime() - t0) / 1_000_000} мс"
            Log.i(TAG, "redirect on: $timing")
            "$line; $timing"
        }
    }

    private fun watchdog() {
        val until = System.nanoTime() + 10 * 60 * 1_000_000_000L
        while (relayOn) {
            Thread.sleep(500)
            if (!relayOn) return
            val why = when {
                System.nanoTime() - relayAlive > ALIVE_NS -> "приложение не подтвердило звонок за 6 с"
                System.nanoTime() > until -> "10 минут"
                else -> null
            } ?: continue
            Log.i(TAG, "redirect watchdog: $why")
            relayLine = "останавливаю: $why"
            synchronized(this) { stopRelayLocked() }
            return
        }
    }

    private fun relayLoop(record: AudioRecord, track: AudioTrack, rate: Int) {
        val buf = ShortArray(rate / 50)
        var frames = 0L
        var sum = 0.0
        var n = 0
        var lastCheck = System.nanoTime()
        var loudest = -120.0
        var why = "выключено"
        try {
            record.startRecording()
            track.play()
            relayTrack = track
            runCatching { track.setVolume(relayGain) }
            relayLine = "downlink ${record.recordingState == AudioRecord.RECORDSTATE_RECORDING}, выход ${track.routedDevice?.let { "${it.type}:${it.productName}" } ?: "?"}"
            while (relayOn) {
                val got = record.read(buf, 0, buf.size)
                if (got < 0) { why = "downlink read $got"; break }
                if (got == 0) { Thread.sleep(5); continue }
                val w = track.write(buf, 0, got)
                if (w < 0) { why = "write $w"; break }
                frames += got
                for (i in 0 until got) sum += buf[i].toDouble() * buf[i]
                n += got
                val now = System.nanoTime()
                if (now - lastCheck > 1_000_000_000L) {
                    lastCheck = now
                    val rms = Math.sqrt(sum / maxOf(n, 1)) / 32768.0
                    val db = if (rms > 0) 20 * Math.log10(rms) else -120.0
                    loudest = maxOf(loudest, db)
                    relayLine = String.format(java.util.Locale.US, "собеседник %.1f dBFS, %.1f с передано, выход %s, track %d",
                        db, frames.toDouble() / rate, track.routedDevice?.let { "${it.type}:${it.productName}" } ?: "?", track.playState)
                    Log.i(TAG, "redirect: $relayLine")
                    sum = 0.0
                    n = 0
                }
            }
        } catch (e: Throwable) {
            why = "relay: ${describe(e)}"
        } finally {
            val t = Timer()
            relayTrack = null
            runCatching { record.stop() }
            t.step("record.stop")
            record.release()
            t.step("record.release")
            runCatching { track.stop() }
            t.step("track.stop")
            track.release()
            t.step("track.release")
            runCatching { audio.mode = AudioManager.MODE_NORMAL }
            t.step("setMode")
            relayEndSteps = t.text
            relayLine = String.format(java.util.Locale.US, "закончено (%s), %d с, собеседник громче всего %.1f dBFS за секунду", why, frames / rate, loudest)
            Log.i(TAG, "redirect ended: $relayLine")
            relayOn = false
            relayRecord = null
            relay = null
        }
    }

    private fun stopRelayLocked() {
        val t = Timer()
        relayEndSteps = "не закончил"   // a relay that outlives the join leaves no old numbers
        relayOn = false
        // wakes a read() that waits for a downlink that no longer comes
        runCatching { relayRecord?.stop() }
        t.step("record.stop")
        relay?.join(1500)
        t.step("join")
        relay = null
        // the mode back to the dialer even if the relay never started or hangs
        runCatching { audio.mode = AudioManager.MODE_NORMAL }
        t.step("setMode")
        stopSteps = "relay: ${relayEndSteps}; ${t.text}"
    }

    /** Milliseconds of each step, «name N мс, ». */
    private class Timer {
        private var last = System.nanoTime()
        private val sb = StringBuilder()
        val text: String get() = sb.toString()
        fun step(name: String) {
            val now = System.nanoTime()
            sb.append(name).append(' ').append((now - last) / 1_000_000).append(" мс, ")
            last = now
        }
    }

    /** The steps of the last way back from the redirect: the relay thread's own, then [stopRelayLocked]'s. */
    @Volatile private var relayEndSteps = ""
    @Volatile private var stopSteps = ""

    override fun destroy() {
        synchronized(this) {
            stopRelayLocked()
            mine?.stop()
            mine = null
        }
        stop()
        System.exit(0)
    }

    private fun stopLocked() {
        first?.stop()
        first = null
        second?.stop()
        second = null
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): Pair<AudioRecord, Int>? {
        for (rate in intArrayOf(LiveEngine.RATE, 48000)) {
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
        val factor = rate / LiveEngine.RATE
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
        /** AudioAttributes.USAGE_CALL_ASSISTANT (SystemApi): audio of a call assistant, played into the call. */
        private const val USAGE_CALL_ASSISTANT = 17
        /** AudioManager.MODE_CALL_REDIRECT (API 33): the call's audio goes through an app, not the phone's mic. */
        private const val MODE_CALL_REDIRECT = 5
        /** Outputs the relay prefers to the loudspeaker, in this order. */
        private val HEADPHONES = listOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        /** The redirect ends when the app has not confirmed the call for this long. */
        private const val ALIVE_NS = 6_000_000_000L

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

    /** Creates the ActivityThread (on the main thread: see ShellMain) and the workarounds; once. */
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
