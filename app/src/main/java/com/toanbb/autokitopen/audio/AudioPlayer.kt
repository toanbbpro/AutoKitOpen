package com.toanbb.autokitopen.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import com.toanbb.autokitopen.log.FileLogger
import com.toanbb.autokitopen.usb.Protocol
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal fun duckFactorFor(focusChange: Int): Float? = when (focusChange) {
    AudioManager.AUDIOFOCUS_GAIN -> 1f
    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> 0f
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> 0.3f
    else -> null
}

internal fun trackGain(isVoice: Boolean, mediaPct: Int, voicePct: Int, duck: Float): Float =
    (if (isVoice) voicePct / 100f else mediaPct / 100f * duck).coerceIn(0f, 1f)

class AudioPlayer(
    context: Context,
    private val settings: AudioSettings
) {
    companion object {
        private const val TAG = "AudioPlayer"
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val tracks = ConcurrentHashMap<String, PcmTrack>()
    private val focusGranted = AtomicBoolean(false)
    @Volatile
    private var mediaDuck = 1f
    private var previousAudioMode: Int? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        FileLogger.i(TAG, "AudioFocus changed: $change")
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> focusGranted.set(false)
            AudioManager.AUDIOFOCUS_GAIN -> focusGranted.set(true)
        }
        duckFactorFor(change)?.let {
            mediaDuck = it
            applyGains()
        }
    }

    fun startSession() {
        requestFocus()
    }

    fun stopSession() {
        restoreAudioMode()
        releaseAllTracks()
        mediaDuck = 1f
        abandonFocus()
    }

    fun reclaimFocus() {
        if (!focusGranted.get()) {
            requestFocus()
        }
    }

    fun restartTracks() {
        releaseAllTracks()
    }

    fun onPhoneCallStart() {
        if (settings.audioMode == AudioSettings.MODE_IN_COMMUNICATION) {
            try {
                if (previousAudioMode == null) {
                    previousAudioMode = audioManager.mode
                }
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                FileLogger.i(TAG, "AudioManager.mode -> MODE_IN_COMMUNICATION (prev=$previousAudioMode)")
            } catch (t: Throwable) {
                FileLogger.e(TAG, "Failed to set MODE_IN_COMMUNICATION", t)
            }
        } else {
            FileLogger.i(TAG, "PhoneCallStart: keeping AudioManager.mode=${audioManager.mode} (setting=NORMAL)")
        }
    }

    fun onPhoneCallStop() {
        restoreAudioMode()
    }

    fun playPcm(decodeType: Int, audioType: Int, data: ByteArray) {
        if (data.isEmpty()) return
        val key = "$decodeType-$audioType"
        val track = tracks.getOrPut(key) {
            val fmt = Protocol.decodeFormat(decodeType)
            val isVoice = Protocol.isVoiceDecodeType(decodeType)
            val stream = if (isVoice) {
                settings.resolveAndroidCallStream()
            } else {
                AudioManager.STREAM_MUSIC
            }
            PcmTrack(key, fmt.sampleRate, fmt.channels, stream, isVoice).also {
                it.setGain(trackGain(isVoice, settings.mediaVolume, settings.voiceVolume, mediaDuck))
                it.start()
            }
        }
        track.enqueue(data)
    }

    fun applyVolumes() = applyGains()

    private fun applyGains() {
        val duck = mediaDuck
        val mediaVol = settings.mediaVolume
        val voiceVol = settings.voiceVolume
        for (t in tracks.values) {
            t.setGain(trackGain(t.isVoice, mediaVol, voiceVol, duck))
        }
    }

    private fun restoreAudioMode() {
        val prev = previousAudioMode ?: return
        previousAudioMode = null
        try {
            audioManager.mode = AudioManager.MODE_NORMAL
            FileLogger.i(TAG, "AudioManager.mode restored -> MODE_NORMAL (was $prev)")
        } catch (t: Throwable) {
            FileLogger.e(TAG, "Failed to restore MODE_NORMAL", t)
        }
    }

    @Suppress("DEPRECATION")
    private fun requestFocus() {
        try {
            val res = audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
            val granted = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            focusGranted.set(granted)
            if (granted) {
                mediaDuck = 1f
                applyGains()
            }
            FileLogger.i(TAG, "requestAudioFocus result=$res")
        } catch (t: Throwable) {
            FileLogger.w(TAG, "requestAudioFocus failed: ${t.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        if (!focusGranted.getAndSet(false)) return
        try {
            audioManager.abandonAudioFocus(focusListener)
            FileLogger.i(TAG, "abandonAudioFocus done")
        } catch (_: Throwable) {
        }
    }

    private fun releaseAllTracks() {
        val keys = ArrayList<String>()
        val e = tracks.keys()
        while (e.hasMoreElements()) {
            keys.add(e.nextElement())
        }
        for (k in keys) {
            tracks.remove(k)?.stop()
        }
    }

    private class PcmTrack(
        val key: String,
        val sampleRate: Int,
        val channels: Int,
        val streamType: Int,
        val isVoice: Boolean
    ) {
        private val bytesPerSec = sampleRate * channels * 2
        private val maxQueuedBytes = (bytesPerSec / 2).coerceAtLeast(16000) // ~500 ms cap
        private val queue = LinkedBlockingQueue<ByteArray>()
        private val queuedBytes = AtomicInteger(0)
        private val droppedCount = AtomicInteger(0)
        private val running = AtomicBoolean(false)
        @Volatile
        private var gain = 1f
        private var track: AudioTrack? = null
        private var thread: Thread? = null

        fun setGain(g: Float) {
            gain = g
            try {
                track?.setVolume(g)
            } catch (_: Throwable) {
            }
        }

        fun start() {
            val channelConfig = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(4096)
            val buf200ms = (bytesPerSec / 5).coerceAtLeast(4096)
            val bufSize = maxOf(minBuf * 4, buf200ms)

            try {
                @Suppress("DEPRECATION")
                val at = AudioTrack(
                    streamType,
                    sampleRate,
                    channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                    AudioTrack.MODE_STREAM
                )
                if (at.state != AudioTrack.STATE_INITIALIZED) {
                    FileLogger.e(TAG, "AudioTrack init failed key=$key rate=$sampleRate ch=$channels stream=$streamType")
                    at.release()
                    return
                }
                at.play()
                at.setVolume(gain)
                track = at
                running.set(true)
                FileLogger.i(
                    TAG,
                    "AudioTrack created key=$key rate=$sampleRate ch=$channels stream=${if (streamType == AudioManager.STREAM_VOICE_CALL) "VOICE_CALL" else "MUSIC"} buf=$bufSize"
                )
                thread = Thread({
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    } catch (_: Throwable) {
                    }
                    while (running.get()) {
                        try {
                            val chunk = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                            queuedBytes.addAndGet(-chunk.size)
                            at.write(chunk, 0, chunk.size)
                        } catch (_: InterruptedException) {
                            break
                        } catch (t: Throwable) {
                            FileLogger.e(TAG, "AudioTrack write error key=$key", t)
                        }
                    }
                }, "AudioOut-$key").apply {
                    isDaemon = true
                    start()
                }
            } catch (t: Throwable) {
                FileLogger.e(TAG, "Failed creating AudioTrack key=$key", t)
            }
        }

        fun enqueue(data: ByteArray) {
            if (!running.get()) return
            while (queuedBytes.get() + data.size > maxQueuedBytes) {
                val old = queue.poll() ?: break
                queuedBytes.addAndGet(-old.size)
                val d = droppedCount.incrementAndGet()
                if (d % 20 == 1) {
                    FileLogger.w(TAG, "AudioTrack queue overflow key=$key, dropped=$d")
                }
            }
            if (queue.offer(data)) {
                queuedBytes.addAndGet(data.size)
            }
        }

        fun stop() {
            if (!running.getAndSet(false)) return
            thread?.interrupt()
            try {
                thread?.join(400L)
            } catch (_: InterruptedException) {
            }
            thread = null
            queue.clear()
            queuedBytes.set(0)
            try {
                track?.pause()
                track?.flush()
                track?.release()
            } catch (_: Throwable) {
            }
            track = null
            FileLogger.i(TAG, "AudioTrack released key=$key (dropped=$droppedCount)")
        }
    }
}
