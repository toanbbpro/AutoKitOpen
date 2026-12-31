package com.toanbb.autokitopen.audio

import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

object Resampler {
    fun resampleTo16k(input: ShortArray, count: Int, srcRate: Int): ShortArray = when (srcRate) {
        16000 -> if (count == input.size) input else input.copyOf(count)
        48000 -> downsample48kTo16k(input, count)
        44100 -> downsample44kTo16k(input, count)
        else -> linearResample(input, count, srcRate, 16000)
    }

    /** Box-average 3 samples then decimate (48000 -> 16000). */
    fun downsample48kTo16k(input: ShortArray, count: Int = input.size): ShortArray {
        val outLen = count / 3
        val out = ShortArray(outLen)
        var src = 0
        for (i in 0 until outLen) {
            val sum = input[src].toInt() + input[src + 1].toInt() + input[src + 2].toInt()
            out[i] = (sum / 3).coerceIn(-32768, 32767).toShort()
            src += 3
        }
        return out
    }

    /** Linear interpolation (44100 -> 16000). */
    fun downsample44kTo16k(input: ShortArray, count: Int = input.size): ShortArray =
        linearResample(input, count, 44100, 16000)

    fun linearResample(input: ShortArray, count: Int, srcRate: Int, dstRate: Int): ShortArray {
        if (count <= 0 || srcRate <= 0 || dstRate <= 0) return ShortArray(0)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (count.toDouble() / ratio).toInt()
        if (outLen <= 0) return ShortArray(0)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt()
            val frac = pos - idx
            val s0 = input[idx.coerceIn(0, count - 1)].toDouble()
            val s1 = input[(idx + 1).coerceIn(0, count - 1)].toDouble()
            val v = (s0 + (s1 - s0) * frac).roundToInt()
            out[i] = v.coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /** 2nd-order Butterworth high-pass filter removing DC offset and <220 Hz electrical/cabin hum. */
    class DcBlocker(cutoffHz: Double = 220.0, sampleRate: Double = 16000.0) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1 = 0.0
        private var z2 = 0.0

        init {
            val w0 = 2.0 * Math.PI * cutoffHz / sampleRate
            val cosW0 = kotlin.math.cos(w0)
            val alpha = kotlin.math.sin(w0) / kotlin.math.sqrt(2.0)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosW0) / 2.0) / a0
            b1 = -(1.0 + cosW0) / a0
            b2 = ((1.0 + cosW0) / 2.0) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(samples: ShortArray, count: Int = samples.size) {
            val n = minOf(count, samples.size)
            var s1 = z1
            var s2 = z2
            for (i in 0 until n) {
                val x = samples[i].toDouble()
                val y = b0 * x + s1
                s1 = b1 * x - a1 * y + s2
                s2 = b2 * x - a2 * y
                samples[i] = y.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            z1 = s1
            z2 = s2
        }
    }

    fun applyGain(samples: ShortArray, gain: Float, count: Int = samples.size) {
        if (gain == 1.0f) return
        for (i in 0 until count) {
            val scaled = (samples[i].toFloat() * gain).roundToInt()
            samples[i] = scaled.coerceIn(-32768, 32767).toShort()
        }
    }

    fun rmsDbfs(samples: ShortArray, count: Int = samples.size): Float {
        if (count <= 0) return -96.0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count) / 32768.0
        return if (rms <= 1e-6) -96.0f else (20.0 * log10(rms)).toFloat().coerceIn(-96.0f, 0.0f)
    }

    fun isAllZero(samples: ShortArray, count: Int = samples.size): Boolean {
        for (i in 0 until count) {
            if (samples[i].toInt() != 0) return false
        }
        return true
    }

    fun shortsToLittleEndianBytes(samples: ShortArray, offset: Int = 0, count: Int = samples.size - offset): ByteArray {
        val bytes = ByteArray(count * 2)
        var bi = 0
        for (i in offset until offset + count) {
            val v = samples[i].toInt()
            bytes[bi++] = (v and 0xFF).toByte()
            bytes[bi++] = ((v shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
