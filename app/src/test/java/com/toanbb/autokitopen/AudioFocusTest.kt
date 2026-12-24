package com.toanbb.autokitopen

import android.media.AudioManager
import com.toanbb.autokitopen.audio.duckFactorFor
import com.toanbb.autokitopen.audio.trackGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFocusTest {
    @Test
    fun mapsAudioFocusChangesToDuckFactor() {
        assertEquals(1f, duckFactorFor(AudioManager.AUDIOFOCUS_GAIN))
        assertEquals(0f, duckFactorFor(AudioManager.AUDIOFOCUS_LOSS))
        assertEquals(0f, duckFactorFor(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(0.3f, duckFactorFor(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertNull(duckFactorFor(999))
    }

    @Test
    fun computesPerChannelTrackGain() {
        assertEquals(0.15f, trackGain(false, mediaPct = 50, voicePct = 100, duck = 0.3f), 0.0001f)
        assertEquals(0.5f, trackGain(true, mediaPct = 80, voicePct = 50, duck = 0f), 0.0001f)
        assertEquals(1f, trackGain(false, mediaPct = 100, voicePct = 100, duck = 1f), 0.0001f)
    }
}
