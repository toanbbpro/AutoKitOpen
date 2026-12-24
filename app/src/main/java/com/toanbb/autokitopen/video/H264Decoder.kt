package com.toanbb.autokitopen.video

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.toanbb.autokitopen.log.FileLogger
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class H264Decoder(
    private val onRequestKeyframe: () -> Unit
) {
    companion object {
        private const val TAG = "H264Decoder"
        private const val MIME_AVC = "video/avc"
        private const val MAX_QUEUE_FRAMES = 30
        private const val NAL_IDR = 5
        private const val NAL_SPS = 7
        private const val NAL_PPS = 8

        internal fun findNalTypes(data: ByteArray): Int {
            var mask = 0
            var i = 0
            val len = data.size
            while (i + 3 < len) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                    val startLen = when {
                        data[i + 2].toInt() == 1 -> 3
                        i + 4 < len && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1 -> 4
                        else -> 0
                    }
                    if (startLen > 0) {
                        val nalIdx = i + startLen
                        if (nalIdx < len) {
                            val nalType = data[nalIdx].toInt() and 0x1F
                            if (nalType in 0..31) {
                                mask = mask or (1 shl nalType)
                            }
                        }
                        i = nalIdx + 1
                        continue
                    }
                }
                i++
            }
            return mask
        }
    }

    private data class VideoFrame(val width: Int, val height: Int, val data: ByteArray, val isConfig: Boolean = false)

    private val queue = LinkedBlockingQueue<VideoFrame>()
    private val running = AtomicBoolean(false)
    private val droppedFrames = AtomicInteger(0)
    private val surfaceChangedFlag = AtomicBoolean(false)
    private val resumeRequestedAtMs = AtomicLong(-1L)

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var lastWidth = 0
    @Volatile
    private var lastHeight = 0
    @Volatile
    private var cachedCsd: ByteArray? = null
    @Volatile
    private var cachedIdr: ByteArray? = null
    @Volatile
    private var statsFps = 0.0
    @Volatile
    private var statsDroppedTotal = 0
    @Volatile
    private var statsW = 0
    @Volatile
    private var statsH = 0

    fun statsSummary(): String =
        String.format(java.util.Locale.US, "%dx%d • %.1f fps • drop %d", statsW, statsH, statsFps, statsDroppedTotal)

    private var decoderThread: Thread? = null

    fun setSurface(newSurface: Surface?) {
        val old = surface
        if (newSurface === old) return
        surface = newSurface
        surfaceChangedFlag.set(true)
        if (newSurface != null) {
            FileLogger.i(TAG, "Surface attached (cachedCsd=${cachedCsd != null}, cachedIdr=${cachedIdr != null})")
            resumeRequestedAtMs.set(System.currentTimeMillis())
            queue.clear()
            // Prime immediately with cached SPS/PPS + last IDR so screen paints fast
            val w = lastWidth
            val h = lastHeight
            cachedCsd?.let { queue.offer(VideoFrame(w, h, it, isConfig = true)) }
            cachedIdr?.let { queue.offer(VideoFrame(w, h, it, isConfig = false)) }
            ensureRunning()
            onRequestKeyframe()
        } else {
            FileLogger.i(TAG, "Surface detached -> releasing codec immediately")
            queue.clear()
        }
    }

    fun feed(width: Int, height: Int, data: ByteArray) {
        if (data.isEmpty()) return
        if (width > 0 && height > 0) {
            lastWidth = width
            lastHeight = height
        }
        val nalMask = findNalTypes(data)
        val hasIdr = (nalMask and (1 shl NAL_IDR)) != 0
        val hasCsd = (nalMask and ((1 shl NAL_SPS) or (1 shl NAL_PPS))) != 0
        if (hasIdr) {
            cachedIdr = data
            if (hasCsd) {
                cachedCsd = null
            }
        } else if (hasCsd) {
            cachedCsd = data
        }

        if (surface == null) return
        ensureRunning()
        if (queue.size >= MAX_QUEUE_FRAMES) {
            queue.poll()
            droppedFrames.incrementAndGet()
        }
        queue.offer(VideoFrame(width, height, data))
    }

    fun stop() {
        running.set(false)
        decoderThread?.interrupt()
        try {
            decoderThread?.join(500L)
        } catch (_: InterruptedException) {
        }
        decoderThread = null
        queue.clear()
        cachedCsd = null
        cachedIdr = null
    }

    private fun ensureRunning() {
        if (!running.compareAndSet(false, true)) return
        decoderThread = Thread({
            var codec: MediaCodec? = null
            var activeSurface: Surface? = null
            var configuredW = 0
            var configuredH = 0
            val bufferInfo = MediaCodec.BufferInfo()
            var renderedCount = 0
            var lastStatsMs = System.currentTimeMillis()
            var lastDropped = droppedFrames.get()
            var ptsUs = 0L

            while (running.get()) {
                try {
                    val frame = queue.poll(50, TimeUnit.MILLISECONDS)
                    val targetSurface = surface
                    val targetValid = targetSurface != null && targetSurface.isValid

                    if (!targetValid) {
                        if (codec != null) {
                            releaseCodec(codec)
                            codec = null
                            activeSurface = null
                            FileLogger.i(TAG, "MediaCodec released while backgrounded")
                        }
                        surfaceChangedFlag.set(false)
                        continue
                    }

                    if (surfaceChangedFlag.getAndSet(false) && activeSurface !== targetSurface) {
                        releaseCodec(codec)
                        codec = null
                        activeSurface = null
                    }

                    if (frame == null) continue

                    val sizeChanged = frame.width > 0 && frame.height > 0 &&
                        (frame.width != configuredW || frame.height != configuredH)

                    if (codec == null || activeSurface !== targetSurface || sizeChanged) {
                        releaseCodec(codec)
                        codec = null
                        activeSurface = null
                        val w = if (frame.width > 0) frame.width else (if (lastWidth > 0) lastWidth else 800)
                        val h = if (frame.height > 0) frame.height else (if (lastHeight > 0) lastHeight else 480)
                        codec = createCodec(targetSurface, w, h)
                        activeSurface = targetSurface
                        configuredW = w
                        configuredH = h
                        statsW = w
                        statsH = h
                        if (codec == null) {
                            onRequestKeyframe()
                            Thread.sleep(200L)
                            continue
                        }
                    }

                    val activeCodec = codec ?: continue
                    val inIdx = activeCodec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = activeCodec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            if (frame.data.size > inBuf.capacity()) {
                                FileLogger.w(TAG, "Frame too big (${frame.data.size} > ${inBuf.capacity()}), dropping")
                                activeCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                                droppedFrames.incrementAndGet()
                            } else {
                                inBuf.put(frame.data)
                                val flags = if (frame.isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                                activeCodec.queueInputBuffer(inIdx, 0, frame.data.size, ptsUs, flags)
                                ptsUs += 33_333L
                            }
                        }
                    } else {
                        droppedFrames.incrementAndGet()
                    }

                    var outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, 0L)
                    while (outIdx >= 0) {
                        activeCodec.releaseOutputBuffer(outIdx, true)
                        renderedCount++
                        val reqMs = resumeRequestedAtMs.getAndSet(-1L)
                        if (reqMs > 0L) {
                            FileLogger.i(TAG, "Resume render latency=${System.currentTimeMillis() - reqMs}ms")
                        }
                        outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, 0L)
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastStatsMs >= 5000L) {
                        val fps = renderedCount * 1000.0 / (now - lastStatsMs)
                        val totalDrop = droppedFrames.get()
                        statsFps = fps
                        statsDroppedTotal = totalDrop
                        statsW = configuredW
                        statsH = configuredH
                        FileLogger.i(
                            TAG,
                            "Video: ${String.format(java.util.Locale.US, "%.1f", fps)} fps, dropped+${totalDrop - lastDropped} (total=$totalDrop), ${configuredW}x${configuredH}"
                        )
                        renderedCount = 0
                        lastDropped = totalDrop
                        lastStatsMs = now
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (t: Throwable) {
                    FileLogger.e(TAG, "Decoder error, recreating", t)
                    releaseCodec(codec)
                    codec = null
                    activeSurface = null
                    onRequestKeyframe()
                }
            }

            releaseCodec(codec)
        }, "H264Decoder").apply {
            isDaemon = true
            start()
        }
    }

    private fun createCodec(targetSurface: Surface, width: Int, height: Int): MediaCodec? {
        return try {
            val format = MediaFormat.createVideoFormat(MIME_AVC, width, height)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(width * height, 512 * 1024))
            val c = MediaCodec.createDecoderByType(MIME_AVC)
            c.configure(format, targetSurface, null, 0)
            c.start()
            FileLogger.i(TAG, "MediaCodec started: ${width}x${height} (${c.name})")
            c
        } catch (t: Throwable) {
            FileLogger.e(TAG, "Failed creating MediaCodec ${width}x${height}", t)
            null
        }
    }

    private fun releaseCodec(codec: MediaCodec?) {
        if (codec == null) return
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
    }
}
