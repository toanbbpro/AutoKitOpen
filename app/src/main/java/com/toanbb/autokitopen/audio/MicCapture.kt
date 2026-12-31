package com.toanbb.autokitopen.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import com.toanbb.autokitopen.log.FileLogger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MicCapture(
    private val context: Context,
    private val settings: AudioSettings,
    private val gate: MicGate,
    private val onMicFrame: (pcm16kBytes: ByteArray) -> Unit
) {
    companion object {
        private const val TAG = "MicCapture"
        private const val TARGET_RATE = 16000
        private val SAMPLE_RATE_CANDIDATES = intArrayOf(16000, 48000, 44100)
        private const val SILENCE_THRESHOLD_MS = 2000L
        private const val BACKOFF_MIN_MS = 300L
        private const val BACKOFF_MAX_MS = 2000L
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val running = AtomicBoolean(false)
    private val sessionActive = AtomicBoolean(false)
    private val currentRmsDb = AtomicInteger((-96 * 10))
    private val packetsSentTotal = AtomicInteger(0)

    private var workerThread: Thread? = null
    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private val dcBlocker = Resampler.DcBlocker()
    private var activeRate = TARGET_RATE
    private var activeSource = settings.micSource
    private var fallbackSources: List<Int> = emptyList()
    private var fallbackIdx = 0

    fun isRunning(): Boolean = running.get()

    fun getCurrentLevelPercent(): Int {
        val db = currentRmsDb.get() / 10.0f
        // Map -60 dBFS..0 dBFS -> 0..100
        return (((db + 60.0f) / 60.0f) * 100.0f).toInt().coerceIn(0, 100)
    }

    fun getCurrentDb(): Float = currentRmsDb.get() / 10.0f

    fun startSession() {
        sessionActive.set(true)
        rebuildSourceList()
        if (running.compareAndSet(false, true)) {
            startWorker()
        }
    }

    fun stopSession() {
        sessionActive.set(false)
        if (running.compareAndSet(true, false)) {
            workerThread?.interrupt()
            try {
                workerThread?.join(600L)
            } catch (_: InterruptedException) {
            }
            workerThread = null
        }
        releaseRecorder()
        currentRmsDb.set(-960)
    }

    fun restart() {
        val wasActive = sessionActive.get()
        stopSession()
        if (wasActive) {
            startSession()
        }
    }

    private fun rebuildSourceList() {
        val ordered = LinkedHashSet<Int>()
        ordered.add(settings.micSource)
        ordered.addAll(AudioSettings.MIC_SOURCES.toList())
        fallbackSources = ordered.toList()
        fallbackIdx = 0
        activeSource = fallbackSources.first()
    }

    private fun startWorker() {
        workerThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Throwable) {
            }
            FileLogger.i(TAG, "Mic worker started (keepWarm=${settings.keepMicWarm}, source=${AudioSettings.micSourceName(activeSource)})")
            dcBlocker.reset()

            var backoffMs = BACKOFF_MIN_MS
            var lastOpenState = false
            var zeroSinceMs = -1L
            var silenceRecoveries = 0
            var lastStatsMs = System.currentTimeMillis()
            var packetsInSec = 0
            var lastDb = -96.0f
            var readBuf = ShortArray(320)
            var pending16k = ShortArray(0)

            while (running.get()) {
                val now = System.currentTimeMillis()
                val gateOpen = gate.isOpen(now)

                if (gateOpen != lastOpenState) {
                    lastOpenState = gateOpen
                    FileLogger.i(TAG, "Mic gate -> ${if (gateOpen) "OPEN" else "CLOSED"} (${gate.stateSummary()})")
                    zeroSinceMs = -1L
                    if (gateOpen) {
                        unmuteMic()
                    }
                }

                val wantRecorderOpen = settings.keepMicWarm || gateOpen
                if (!wantRecorderOpen) {
                    if (recorder != null) {
                        releaseRecorder()
                        pending16k = ShortArray(0)
                    }
                    currentRmsDb.set(-960)
                    try {
                        Thread.sleep(25L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                if (recorder == null) {
                    unmuteMic()
                    if (!initRecorder(activeSource)) {
                        FileLogger.w(TAG, "AudioRecord init failed; retry in ${backoffMs}ms")
                        try {
                            Thread.sleep(backoffMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                        backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                        if (settings.autoFallbackSource && fallbackSources.size > 1) {
                            advanceFallbackSource()
                        }
                        continue
                    }
                    backoffMs = BACKOFF_MIN_MS
                    val frameSamplesSrc = (activeRate * settings.micFrameMs) / 1000
                    readBuf = ShortArray(frameSamplesSrc)
                    pending16k = ShortArray(0)
                    zeroSinceMs = -1L
                }

                val rec = recorder ?: continue
                val n = try {
                    rec.read(readBuf, 0, readBuf.size)
                } catch (t: Throwable) {
                    FileLogger.e(TAG, "AudioRecord.read exception", t)
                    -1
                }

                if (n < 0) {
                    FileLogger.w(TAG, "AudioRecord.read error=$n; recreating in ${backoffMs}ms")
                    releaseRecorder()
                    try {
                        Thread.sleep(backoffMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                    backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                    continue
                }
                if (n == 0) {
                    try {
                        Thread.sleep(10L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                // Silence detection while gate is open
                val allZero = Resampler.isAllZero(readBuf, n)
                if (gateOpen && allZero) {
                    if (zeroSinceMs < 0L) zeroSinceMs = now
                    if (now - zeroSinceMs >= SILENCE_THRESHOLD_MS) {
                        silenceRecoveries++
                        FileLogger.w(
                            TAG,
                            "MIC SILENT for ${now - zeroSinceMs}ms (source=${AudioSettings.micSourceName(activeSource)}, recovery #$silenceRecoveries)"
                        )
                        releaseRecorder()
                        zeroSinceMs = -1L
                        if (silenceRecoveries >= 2 && settings.autoFallbackSource && fallbackSources.size > 1) {
                            advanceFallbackSource()
                            silenceRecoveries = 0
                        }
                        continue
                    }
                } else if (!allZero) {
                    zeroSinceMs = -1L
                    silenceRecoveries = 0
                }

                // Resample to 16kHz mono and remove DC offset before gain/metering
                val samples16k = Resampler.resampleTo16k(readBuf, n, activeRate)
                dcBlocker.process(samples16k, samples16k.size)
                val gain = settings.micGain
                if (gain != 1.0f) {
                    Resampler.applyGain(samples16k, gain, samples16k.size)
                }
                lastDb = Resampler.rmsDbfs(samples16k, samples16k.size)
                currentRmsDb.set((lastDb * 10.0f).toInt())

                if (gateOpen) {
                    val targetChunk = (TARGET_RATE * settings.micFrameMs) / 1000 // 320 (20ms) or 640 (40ms)
                    val combined = if (pending16k.isEmpty()) {
                        samples16k
                    } else {
                        ShortArray(pending16k.size + samples16k.size).also {
                            System.arraycopy(pending16k, 0, it, 0, pending16k.size)
                            System.arraycopy(samples16k, 0, it, pending16k.size, samples16k.size)
                        }
                    }
                    var offset = 0
                    while (offset + targetChunk <= combined.size) {
                        val bytes = Resampler.shortsToLittleEndianBytes(combined, offset, targetChunk)
                        onMicFrame(bytes)
                        packetsInSec++
                        packetsSentTotal.incrementAndGet()
                        offset += targetChunk
                    }
                    pending16k = if (offset < combined.size) {
                        combined.copyOfRange(offset, combined.size)
                    } else {
                        ShortArray(0)
                    }

                    if (now - lastStatsMs >= 1000L) {
                        FileLogger.i(
                            TAG,
                            "Mic active: rms=${String.format(java.util.Locale.US, "%.1f", lastDb)} dBFS, sent=${packetsInSec}/s (total=${packetsSentTotal.get()}), src=${AudioSettings.micSourceName(activeSource)}, rate=$activeRate"
                        )
                        packetsInSec = 0
                        lastStatsMs = now
                    }
                } else {
                    pending16k = ShortArray(0)
                }
            }

            releaseRecorder()
            FileLogger.i(TAG, "Mic worker stopped")
        }, "MicCapture").apply {
            isDaemon = true
            start()
        }
    }

    private fun advanceFallbackSource() {
        fallbackIdx = (fallbackIdx + 1) % fallbackSources.size
        val next = fallbackSources[fallbackIdx]
        FileLogger.w(TAG, "Fallback micSource: ${AudioSettings.micSourceName(activeSource)} -> ${AudioSettings.micSourceName(next)}")
        activeSource = next
    }

    private fun unmuteMic() {
        try {
            val wasMuted = audioManager.isMicrophoneMute
            if (wasMuted) {
                audioManager.isMicrophoneMute = false
            }
            val nowMuted = audioManager.isMicrophoneMute
            FileLogger.i(TAG, "Mic mute check: wasMuted=$wasMuted nowMuted=$nowMuted mode=${audioManager.mode}")
        } catch (t: Throwable) {
            FileLogger.w(TAG, "Failed to unmute mic: ${t.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun initRecorder(source: Int): Boolean {
        for (rate in SAMPLE_RATE_CANDIDATES) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                FileLogger.w(TAG, "getMinBufferSize($rate) invalid: $minBuf")
                continue
            }
            val frameBytes = (rate * settings.micFrameMs / 1000) * 2
            val bufSize = maxOf(minBuf * 2, frameBytes * 4)
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(
                    source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    FileLogger.w(TAG, "AudioRecord init FAILED: src=${AudioSettings.micSourceName(source)} rate=$rate state=${rec.state}")
                    rec.release()
                    continue
                }
                if (settings.aecNs) {
                    attachEffects(rec.audioSessionId)
                }
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    FileLogger.w(TAG, "AudioRecord startRecording failed: src=${AudioSettings.micSourceName(source)} rate=$rate recState=${rec.recordingState}")
                    releaseEffects()
                    rec.release()
                    continue
                }
                recorder = rec
                activeRate = rate
                FileLogger.i(
                    TAG,
                    "AudioRecord init OK: src=${AudioSettings.micSourceName(source)} rate=$rate buf=$bufSize session=${rec.audioSessionId} aec=${aec != null} ns=${ns != null}"
                )
                return true
            } catch (t: Throwable) {
                FileLogger.e(TAG, "AudioRecord init exception src=${AudioSettings.micSourceName(source)} rate=$rate", t)
                releaseEffects()
                try {
                    rec?.release()
                } catch (_: Throwable) {
                }
            }
        }
        return false
    }

    private fun attachEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        } catch (t: Throwable) {
            FileLogger.w(TAG, "AEC attach failed: ${t.message}")
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (t: Throwable) {
            FileLogger.w(TAG, "NS attach failed: ${t.message}")
        }
    }

    private fun releaseEffects() {
        try { aec?.release() } catch (_: Throwable) {}
        try { ns?.release() } catch (_: Throwable) {}
        aec = null
        ns = null
    }

    private fun releaseRecorder() {
        releaseEffects()
        dcBlocker.reset()
        val r = recorder
        recorder = null
        if (r != null) {
            try { r.stop() } catch (_: Throwable) {}
            try { r.release() } catch (_: Throwable) {}
            FileLogger.i(TAG, "AudioRecord released")
        }
    }
}
