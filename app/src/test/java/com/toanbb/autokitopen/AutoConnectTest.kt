package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.resolveAutoConnectMac
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoConnectTest {
    private val paired = listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02")

    @Test
    fun offModeReturnsNull() {
        assertNull(
            resolveAutoConnectMac(
                mode = AudioSettings.AUTO_CONNECT_OFF,
                preferredMac = "AA:BB:CC:DD:EE:01",
                lastMac = "AA:BB:CC:DD:EE:02",
                pairedMacs = paired
            )
        )
    }

    @Test
    fun pinnedModeMatchesCaseInsensitively() {
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            resolveAutoConnectMac(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "aa:bb:cc:dd:ee:01",
                lastMac = "AA:BB:CC:DD:EE:02",
                pairedMacs = paired
            )
        )
    }

    @Test
    fun pinnedModeReturnsNullWhenNotInPairedList() {
        assertNull(
            resolveAutoConnectMac(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "11:22:33:44:55:66",
                lastMac = "AA:BB:CC:DD:EE:02",
                pairedMacs = paired
            )
        )
    }

    @Test
    fun lastModeUsesLastConnectedDevice() {
        assertEquals(
            "AA:BB:CC:DD:EE:02",
            resolveAutoConnectMac(
                mode = AudioSettings.AUTO_CONNECT_LAST,
                preferredMac = "AA:BB:CC:DD:EE:01",
                lastMac = "aa:bb:cc:dd:ee:02",
                pairedMacs = paired
            )
        )
    }

    @Test
    fun lastModeFallsBackToSinglePairedDevice() {
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            resolveAutoConnectMac(
                mode = AudioSettings.AUTO_CONNECT_LAST,
                preferredMac = "",
                lastMac = "",
                pairedMacs = listOf("AA:BB:CC:DD:EE:01")
            )
        )
    }
}
