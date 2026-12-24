package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.Resampler
import org.junit.Assert.assertEquals
import org.junit.Test

class ResamplerTest {

    @Test
    fun downsample48kTo16kLengthAndAverage() {
        val input = ShortArray(960) { i -> (i % 3 * 300).toShort() } // 20ms @ 48kHz
        val out = Resampler.downsample48kTo16k(input)
        assertEquals(320, out.size) // 20ms @ 16kHz
        assertEquals(300.toShort(), out[0]) // (0 + 300 + 600) / 3
    }

    @Test
    fun downsample44kTo16kLength() {
        val input = ShortArray(882) { 100 }
        val out = Resampler.downsample44kTo16k(input)
        assertEquals(320, out.size)
    }

    @Test
    fun applyGainClampsToInt16Range() {
        val samples = shortArrayOf(20000, -20000, 1000, -1000, 0)
        Resampler.applyGain(samples, 2.5f)
        assertEquals(32767.toShort(), samples[0])
        assertEquals((-32768).toShort(), samples[1])
        assertEquals(2500.toShort(), samples[2])
        assertEquals((-2500).toShort(), samples[3])
        assertEquals(0.toShort(), samples[4])
    }
}
