package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.Resampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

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

    @Test
    fun dcBlockerRemovesConstantOffset() {
        val samples = ShortArray(4000) { 1000 }
        val rawDb = Resampler.rmsDbfs(samples)
        assertTrue("Expected raw DC around -30 dBFS, got $rawDb", rawDb > -32f && rawDb < -28f)

        val blocker = Resampler.DcBlocker()
        blocker.process(samples)
        val tail = samples.copyOfRange(samples.size - 320, samples.size)
        val filteredDb = Resampler.rmsDbfs(tail)
        assertTrue("Expected filtered DC tail below -70 dBFS, got $filteredDb", filteredDb < -70f)
    }

    @Test
    fun dcBlockerPreservesVoiceSignalAndResets() {
        val freq = 1000.0
        val rate = 16000.0
        val pure = ShortArray(4000) { i -> (6000.0 * sin(2.0 * PI * freq * i / rate)).toInt().toShort() }
        val withDc = ShortArray(4000) { i -> (pure[i].toInt() + 2000).toShort() }

        val blocker = Resampler.DcBlocker()
        blocker.process(withDc)

        val pureTail = pure.copyOfRange(pure.size - 320, pure.size)
        val outTail = withDc.copyOfRange(withDc.size - 320, withDc.size)
        val mean = outTail.map { it.toDouble() }.average()
        assertTrue("Expected DC mean near 0, got $mean", abs(mean) < 50.0)

        val pureDb = Resampler.rmsDbfs(pureTail)
        val outDb = Resampler.rmsDbfs(outTail)
        assertTrue("Expected AC RMS within 1 dB (pure=$pureDb out=$outDb)", abs(pureDb - outDb) < 1.0f)

        blocker.reset()
        val afterReset = shortArrayOf(1000)
        blocker.process(afterReset)
        assertEquals(1000.toShort(), afterReset[0])
    }
}
