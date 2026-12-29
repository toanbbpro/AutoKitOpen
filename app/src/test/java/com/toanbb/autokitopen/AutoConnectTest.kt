package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.InitialWirelessAction
import com.toanbb.autokitopen.audio.resolveInitialWirelessAction
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoConnectTest {
    private val paired = listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02")

    @Test
    fun offModeEntersWifiPair() {
        assertEquals(
            InitialWirelessAction.WifiPair,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_OFF,
                preferredMac = "AA:BB:CC:DD:EE:01",
                pairedMacs = paired,
                pairedListReceived = true
            )
        )
    }

    @Test
    fun lastModeUsesNativeWifiConnect() {
        assertEquals(
            InitialWirelessAction.WifiConnect,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_LAST,
                preferredMac = "AA:BB:CC:DD:EE:01",
                pairedMacs = emptyList(),
                pairedListReceived = false
            )
        )
        assertEquals(
            InitialWirelessAction.WifiConnect,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_LAST,
                preferredMac = "AA:BB:CC:DD:EE:01",
                pairedMacs = paired,
                pairedListReceived = true
            )
        )
    }

    @Test
    fun pinnedModeConnectsMatchingPairedDeviceCaseInsensitively() {
        assertEquals(
            InitialWirelessAction.ConnectMac("AA:BB:CC:DD:EE:01"),
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "aa:bb:cc:dd:ee:01",
                pairedMacs = paired,
                pairedListReceived = true
            )
        )
    }

    @Test
    fun pinnedModeWaitsBeforePairedListArrives() {
        assertEquals(
            InitialWirelessAction.WaitForPairedList,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "AA:BB:CC:DD:EE:01",
                pairedMacs = emptyList(),
                pairedListReceived = false
            )
        )
    }

    @Test
    fun pinnedModeFallsBackToWifiPairWhenDeviceNotInPairedList() {
        assertEquals(
            InitialWirelessAction.WifiPair,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "11:22:33:44:55:66",
                pairedMacs = paired,
                pairedListReceived = true
            )
        )
    }

    @Test
    fun pinnedModeWithBlankPreferredMacUsesWifiConnect() {
        assertEquals(
            InitialWirelessAction.WifiConnect,
            resolveInitialWirelessAction(
                mode = AudioSettings.AUTO_CONNECT_PINNED,
                preferredMac = "",
                pairedMacs = paired,
                pairedListReceived = true
            )
        )
    }
}
