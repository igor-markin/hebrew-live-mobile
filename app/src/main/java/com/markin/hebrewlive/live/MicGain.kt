package com.markin.hebrewlive.live

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * A fixed gain with a peak limiter for the microphone, before the recognizer (0.35.0).
 *
 * The meetup of 14.12 was recorded by the phone at -42.5 LUFS (speech is usually near -20). On that recording, +20 dB
 * with a limiter took the recognizer from 31.8 % to 30.6 % WER and 101 to 105 of 135 terms right, at almost no cost
 * (asr-candidates.md, 15.12). Noise suppressors (RNNoise, DeepFilterNet3) made it worse: they cut the quiet consonants
 * and word endings the recognizer needs, so there is none here.
 *
 * The limiter has an instant attack and an exponential release: a sample that the gain would push past [ceiling] gets
 * just enough less gain to stay under it, and the gain then comes back to [gainDb] with time constant [releaseS].
 * Nothing is clipped. One instance per audio stream: it keeps the gain between chunks.
 */
class MicGain(gainDb: Double = 20.0, private val ceiling: Float = 0.97f, releaseS: Double = 0.05, rate: Int = 16000) {
    private val gain = 10.0.pow(gainDb / 20).toFloat()
    private val release = (1 - exp(-1.0 / (releaseS * rate))).toFloat()
    private var current = gain

    /** Applies the gain to `samples` (-1..1) in place. */
    fun process(samples: FloatArray, n: Int = samples.size) {
        for (i in 0 until n) {
            val x = samples[i]
            val a = abs(x)
            val most = if (a * gain <= ceiling) gain else ceiling / a
            val next = current + (gain - current) * release
            current = if (next < most) next else most
            samples[i] = x * current
        }
    }
}
