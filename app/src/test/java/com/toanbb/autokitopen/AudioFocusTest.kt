package com.toanbb.autokitopen

import android.media.AudioManager
import com.toanbb.autokitopen.audio.duckFactorFor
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
}
