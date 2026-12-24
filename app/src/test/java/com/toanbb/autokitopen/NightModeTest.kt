package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.resolveNightMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightModeTest {
    @Test
    fun resolvesAllModesAgainstSystemTheme() {
        assertFalse(resolveNightMode(AudioSettings.NIGHT_OFF, systemNight = false))
        assertFalse(resolveNightMode(AudioSettings.NIGHT_OFF, systemNight = true))

        assertTrue(resolveNightMode(AudioSettings.NIGHT_ON, systemNight = false))
        assertTrue(resolveNightMode(AudioSettings.NIGHT_ON, systemNight = true))

        assertFalse(resolveNightMode(AudioSettings.NIGHT_SYSTEM, systemNight = false))
        assertTrue(resolveNightMode(AudioSettings.NIGHT_SYSTEM, systemNight = true))
    }
}
