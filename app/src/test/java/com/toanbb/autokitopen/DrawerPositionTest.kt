package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.drawerFractionToTranslationY
import com.toanbb.autokitopen.audio.drawerTranslationYToFraction
import com.toanbb.autokitopen.audio.maxDrawerOffsetY
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerPositionTest {

    @Test
    fun centerFractionMapsToZero() {
        assertEquals(0f, drawerFractionToTranslationY(0.5f, 600, 96, 8f), 0.001f)
        assertEquals(0.5f, drawerTranslationYToFraction(0f, 600, 96, 8f), 0.001f)
    }

    @Test
    fun edgesAndRoundTripClampCorrectly() {
        val maxOff = maxDrawerOffsetY(600, 96, 8f)
        assertEquals(244f, maxOff, 0.001f)
        assertEquals(-maxOff, drawerFractionToTranslationY(0f, 600, 96, 8f), 0.001f)
        assertEquals(maxOff, drawerFractionToTranslationY(1f, 600, 96, 8f), 0.001f)

        val ty = drawerFractionToTranslationY(0.25f, 600, 96, 8f)
        assertEquals(0.25f, drawerTranslationYToFraction(ty, 600, 96, 8f), 0.001f)

        assertEquals(0f, drawerTranslationYToFraction(-999f, 600, 96, 8f), 0.001f)
        assertEquals(1f, drawerTranslationYToFraction(999f, 600, 96, 8f), 0.001f)
    }

    @Test
    fun oversizedDrawerReturnsSafeCenter() {
        assertEquals(0f, maxDrawerOffsetY(80, 96, 8f), 0.001f)
        assertEquals(0f, drawerFractionToTranslationY(0.1f, 80, 96, 8f), 0.001f)
        assertEquals(0.5f, drawerTranslationYToFraction(40f, 80, 96, 8f), 0.001f)
    }
}
