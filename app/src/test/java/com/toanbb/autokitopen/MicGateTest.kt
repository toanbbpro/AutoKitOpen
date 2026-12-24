package com.toanbb.autokitopen

import com.toanbb.autokitopen.audio.MicGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicGateTest {

    @Test
    fun debounceKeepsMicOpenThenCloses() {
        val gate = MicGate(stopDebounceMs = 1500L)
        assertFalse(gate.isOpen(0L))

        gate.setCallActive(true, 1000L)
        assertTrue(gate.isOpen(1000L))

        gate.setCallActive(false, 2000L)
        assertTrue(gate.isOpen(2000L))
        assertTrue(gate.isOpen(3499L))
        assertFalse(gate.isOpen(3500L))
    }

    @Test
    fun reopenDuringDebounceCancelsClose() {
        val gate = MicGate(stopDebounceMs = 1500L)
        gate.setCallActive(true, 0L)
        gate.setCallActive(false, 1000L)
        assertTrue(gate.isOpen(1800L))

        gate.setCallActive(true, 1800L)
        assertTrue(gate.isOpen(5000L))
    }

    @Test
    fun overlappingCallAndSiri() {
        val gate = MicGate(stopDebounceMs = 1000L)
        gate.setCallActive(true, 0L)
        gate.setSiriActive(true, 500L)

        gate.setCallActive(false, 1000L)
        assertTrue(gate.isOpen(5000L)) // siri still active

        gate.setSiriActive(false, 6000L)
        assertTrue(gate.isOpen(6999L))
        assertFalse(gate.isOpen(7000L))
    }

    @Test
    fun resetClearsAllFlags() {
        val gate = MicGate(stopDebounceMs = 1500L)
        gate.setRecordCmdActive(true, 0L)
        assertTrue(gate.isOpen(0L))
        gate.reset()
        assertFalse(gate.isOpen(0L))
    }
}
