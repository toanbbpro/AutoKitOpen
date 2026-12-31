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

    /** 1st-order DC-blocking high-pass filter (fc ~12.7 Hz at 16 kHz when r = 0.995). */
    class DcBlocker(private val r: Double = 0.995) {
        private var prevX = 0.0
        private var prevY = 0.0

        fun reset() {
            prevX = 0.0
            prevY = 0.0
        }

        fun process(samples: ShortArray, count: Int = samples.size) {
            var px = prevX
            var py = prevY
            for (i in 0 until count) {
                val x = samples[i].toDouble()
                val y = x - px + r * py
                px = x
                py = y
                samples[i] = y.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            prevX = px
            prevY = py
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
