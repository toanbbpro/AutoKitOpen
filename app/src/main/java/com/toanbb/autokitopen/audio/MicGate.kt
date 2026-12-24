package com.toanbb.autokitopen.audio

class MicGate(
    private var stopDebounceMs: Long = 1500L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    @Volatile
    private var callActive = false
    @Volatile
    private var siriActive = false
    @Volatile
    private var recordCmdActive = false

    @Volatile
    private var pendingCloseAtMs: Long = -1L

    @Synchronized
    fun setStopDebounceMs(ms: Long) {
        stopDebounceMs = ms.coerceAtLeast(0L)
    }

    @Synchronized
    fun setCallActive(active: Boolean, nowMs: Long = clock()): Boolean {
        callActive = active
        return updatePendingClose(nowMs)
    }

    @Synchronized
    fun setSiriActive(active: Boolean, nowMs: Long = clock()): Boolean {
        siriActive = active
        return updatePendingClose(nowMs)
    }

    @Synchronized
    fun setRecordCmdActive(active: Boolean, nowMs: Long = clock()): Boolean {
        recordCmdActive = active
        return updatePendingClose(nowMs)
    }

    private fun wantMic(): Boolean = callActive || siriActive || recordCmdActive

    private fun updatePendingClose(nowMs: Long): Boolean {
        return if (wantMic()) {
            pendingCloseAtMs = -1L
            true
        } else {
            if (pendingCloseAtMs < 0L) {
                pendingCloseAtMs = nowMs + stopDebounceMs
            }
            nowMs < pendingCloseAtMs
        }
    }

    @Synchronized
    fun isOpen(nowMs: Long = clock()): Boolean {
        if (wantMic()) {
            pendingCloseAtMs = -1L
            return true
        }
        if (pendingCloseAtMs < 0L) return false
        if (nowMs < pendingCloseAtMs) return true
        pendingCloseAtMs = -1L
        return false
    }

    @Synchronized
    fun isCallActive(): Boolean = callActive

    @Synchronized
    fun isSiriActive(): Boolean = siriActive

    @Synchronized
    fun isRecordCmdActive(): Boolean = recordCmdActive

    @Synchronized
    fun stateSummary(): String = "call=$callActive siri=$siriActive rec=$recordCmdActive pendingClose=${pendingCloseAtMs >= 0}"

    @Synchronized
    fun reset() {
        callActive = false
        siriActive = false
        recordCmdActive = false
        pendingCloseAtMs = -1L
    }
}
