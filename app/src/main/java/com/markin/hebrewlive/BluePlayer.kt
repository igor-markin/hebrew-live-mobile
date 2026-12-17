package com.markin.hebrewlive

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The translation read in Russian by BlueTTS on the Mac (17.12, Igor: «установи bluetts… послушаю по факту»): the Mac
 * sends each phrase's speech as PCM 16 kHz ([MacLink] `voice`), played here into the headphones one after another. A
 * phrase that waited behind two others is skipped: the reading stays near the speaker.
 */
class BluePlayer {
    private val run = Executors.newSingleThreadExecutor { Thread(it, "blue-voice") }
    private val waiting = AtomicInteger()

    fun play(pcm: ByteArray, rate: Int) {
        if (pcm.size < 2) return
        waiting.incrementAndGet()
        run.execute {
            try {
                if (waiting.get() > 2) return@execute        // two newer ones wait: this one is old
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size).build()
                try {
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    Thread.sleep(pcm.size / 2 * 1000L / rate + 150)
                } finally { runCatching { track.stop() }; track.release() }
            } catch (e: Throwable) {
                Trace.error("blue_voice", e)
            } finally { waiting.decrementAndGet() }
        }
    }
}
