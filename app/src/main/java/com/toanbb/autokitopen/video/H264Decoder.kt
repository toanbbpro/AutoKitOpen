package com.toanbb.autokitopen.video

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Surface
import com.toanbb.autokitopen.log.FileLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal fun selectSoftwareAvcCodecName(codecNames: List<String>): String? {
    val exact = codecNames.firstOrNull { it.equals("OMX.google.h264.decoder", ignoreCase = true) }
    if (exact != null) return exact
    val googleOrC2 = codecNames.firstOrNull {
        val n = it.lowercase(java.util.Locale.ROOT)
        n.startsWith("omx.google.") || n.startsWith("c2.android.")
    }
    if (googleOrC2 != null) return googleOrC2
    return codecNames.firstOrNull {
        val n = it.lowercase(java.util.Locale.ROOT)
        !n.contains("allwinner") && (n.contains("soft") || n.contains("sw"))
    }
}

class H264Decoder(
    private val onRequestKeyframe: () -> Unit
) {
    companion object {
        private const val TAG = "H264Decoder"
        private const val MIME_AVC = "video/avc"
        private const val MAX_QUEUE_FRAMES = 30
        private const val KEYFRAME_RETRY_MS = 1000L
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

    private data class VideoFrame(
        val width: Int,
        val height: Int,
        val data: ByteArray,
        val isConfig: Boolean = false,
        val isIdr: Boolean = false,
        val isPreview: Boolean = false
    )

    private val queue = LinkedBlockingQueue<VideoFrame>()
    private val detachSentinel = VideoFrame(0, 0, ByteArray(0))
    private val running = AtomicBoolean(false)
    private val droppedFrames = AtomicInteger(0)
    private val surfaceChangedFlag = AtomicBoolean(false)
    private val resetCodecFlag = AtomicBoolean(false)
    private val awaitingKeyframe = AtomicBoolean(true)
    private val resumeRequestedAtMs = AtomicLong(-1L)
    private val lastKeyframeRequestMs = AtomicLong(0L)

    @Volatile
    private var preferSoftware: Boolean = false
    @Volatile
    private var detachLatch: CountDownLatch? = null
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

    private fun requestKeyframeThrottled(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = lastKeyframeRequestMs.get()
        if (force || now - prev >= KEYFRAME_RETRY_MS) {
            if (lastKeyframeRequestMs.compareAndSet(prev, now) || force) {
                if (force) lastKeyframeRequestMs.set(now)
                onRequestKeyframe()
            }
        }
    }

    fun resetSession() {
        queue.clear()
        cachedCsd = null
        cachedIdr = null
        awaitingKeyframe.set(true)
        resetCodecFlag.set(true)
        lastKeyframeRequestMs.set(0L)
        FileLogger.i(TAG, "Decoder session reset")
    }

    fun setPreferSoftware(enabled: Boolean) {
        if (preferSoftware == enabled) return
        preferSoftware = enabled
        resetCodecFlag.set(true)
        awaitingKeyframe.set(true)
        requestKeyframeThrottled(force = true)
    }

    fun setSurface(newSurface: Surface?) {
        val old = surface
        if (newSurface === old) return
        surface = newSurface
        surfaceChangedFlag.set(true)
        if (newSurface != null) {
            FileLogger.i(TAG, "Surface attached (cachedCsd=${cachedCsd != null}, cachedIdr=${cachedIdr != null})")
            resumeRequestedAtMs.set(System.currentTimeMillis())
            queue.clear()
            // Stay in awaitingKeyframe=true so no live P-frames are decoded on top of stale cachedIdr
            awaitingKeyframe.set(true)
            val w = lastWidth
            val h = lastHeight
            cachedCsd?.let { queue.offer(VideoFrame(w, h, it, isConfig = true, isPreview = true)) }
            cachedIdr?.let { queue.offer(VideoFrame(w, h, it, isConfig = false, isIdr = true, isPreview = true)) }
            ensureRunning()
            requestKeyframeThrottled(force = true)
        } else {
            FileLogger.i(TAG, "Surface detached -> releasing codec immediately")
            queue.clear()
            awaitingKeyframe.set(true)
            if (running.get() && Thread.currentThread() !== decoderThread) {
                val latch = CountDownLatch(1)
                detachLatch = latch
                queue.offer(detachSentinel)
                try {
                    latch.await(1200L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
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

        if (hasCsd && !hasIdr) {
            queue.offer(VideoFrame(width, height, data, isConfig = true))
            return
        }

        if (awaitingKeyframe.get()) {
            if (!hasIdr) {
                requestKeyframeThrottled()
                return
            }
            awaitingKeyframe.set(false)
            if (!hasCsd) {
                cachedCsd?.let { queue.offer(VideoFrame(width, height, it, isConfig = true)) }
            }
            queue.offer(VideoFrame(width, height, data, isIdr = true))
            return
        }

        if (queue.size >= MAX_QUEUE_FRAMES) {
            if (hasIdr) {
                val dropped = queue.size
                queue.clear()
                droppedFrames.addAndGet(dropped)
                if (!hasCsd) {
                    cachedCsd?.let { queue.offer(VideoFrame(width, height, it, isConfig = true)) }
                }
                queue.offer(VideoFrame(width, height, data, isIdr = true))
                return
            }
            val dropped = queue.size + 1
            queue.clear()
            droppedFrames.addAndGet(dropped)
            awaitingKeyframe.set(true)
            FileLogger.w(TAG, "Video queue overflow ($dropped frames dropped) -> awaiting IDR & requesting CMD_FRAME")
            requestKeyframeThrottled()
            return
        }

        queue.offer(VideoFrame(width, height, data, isIdr = hasIdr))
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
        awaitingKeyframe.set(true)
        resetCodecFlag.set(false)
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

            fun drainOutputs(c: MediaCodec, boundSurface: Surface?) {
                var outIdx = c.dequeueOutputBuffer(bufferInfo, 0L)
                while (outIdx >= 0) {
                    val canRender = (boundSurface != null && surface === boundSurface && boundSurface.isValid)
                    if (!canRender) {
                        c.releaseOutputBuffer(outIdx, false)
                        break
                    }
                    c.releaseOutputBuffer(outIdx, true)
                    renderedCount++
                    val reqMs = resumeRequestedAtMs.getAndSet(-1L)
                    if (reqMs > 0L) {
                        FileLogger.i(TAG, "Resume render latency=${System.currentTimeMillis() - reqMs}ms")
                    }
                    outIdx = c.dequeueOutputBuffer(bufferInfo, 0L)
                }
            }

            try {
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
                            detachLatch?.countDown()
                            detachLatch = null
                            surfaceChangedFlag.set(false)
                            resetCodecFlag.set(false)
                            continue
                        }

                        if (frame === detachSentinel) {
                            continue
                        }

                        if (resetCodecFlag.getAndSet(false)) {
                            releaseCodec(codec)
                            codec = null
                            activeSurface = null
                        }

                        if (surfaceChangedFlag.getAndSet(false) && activeSurface !== targetSurface) {
                            releaseCodec(codec)
                            codec = null
                            activeSurface = null
                        }

                        if (frame == null) {
                            codec?.let { drainOutputs(it, activeSurface) }
                            continue
                        }

                        val sizeChanged = frame.width > 0 && frame.height > 0 &&
                            (frame.width != configuredW || frame.height != configuredH)

                        if (codec == null || activeSurface !== targetSurface || sizeChanged) {
                            if (!frame.isConfig && !frame.isIdr) {
                                awaitingKeyframe.set(true)
                                requestKeyframeThrottled()
                                continue
                            }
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
                                awaitingKeyframe.set(true)
                                requestKeyframeThrottled()
                                Thread.sleep(200L)
                                continue
                            }
                        }

                        val activeCodec = codec ?: continue
                        drainOutputs(activeCodec, activeSurface)
                        var inIdx = activeCodec.dequeueInputBuffer(10_000L)
                        var retries = 0
                        while (inIdx < 0 && retries < 4 && running.get()) {
                            drainOutputs(activeCodec, activeSurface)
                            inIdx = activeCodec.dequeueInputBuffer(15_000L)
                            retries++
                        }

                        if (inIdx >= 0) {
                            val inBuf = activeCodec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                if (frame.data.size > inBuf.capacity()) {
                                    FileLogger.w(TAG, "Frame too big (${frame.data.size} > ${inBuf.capacity()}), dropping & requesting IDR")
                                    activeCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                                    droppedFrames.incrementAndGet()
                                    if (!frame.isPreview) {
                                        awaitingKeyframe.set(true)
                                        queue.clear()
                                        requestKeyframeThrottled()
                                    }
                                } else {
                                    inBuf.put(frame.data)
                                    val flags = if (frame.isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                                    activeCodec.queueInputBuffer(inIdx, 0, frame.data.size, ptsUs, flags)
                                    ptsUs += 33_333L
                                }
                            }
                        } else {
                            droppedFrames.incrementAndGet()
                            if (!frame.isPreview) {
                                FileLogger.w(TAG, "Input buffer timeout -> dropping frame, awaiting IDR & requesting CMD_FRAME")
                                awaitingKeyframe.set(true)
                                queue.clear()
                                requestKeyframeThrottled()
                            }
                        }

                        drainOutputs(activeCodec, activeSurface)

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
                        awaitingKeyframe.set(true)
                        queue.clear()
                        requestKeyframeThrottled(force = true)
                    }
                }
            } finally {
                releaseCodec(codec)
                detachLatch?.countDown()
                detachLatch = null
            }
        }, "H264Decoder").apply {
            isDaemon = true
            start()
        }
    }

    private fun createCodec(targetSurface: Surface, width: Int, height: Int): MediaCodec? {
        return try {
            val format = MediaFormat.createVideoFormat(MIME_AVC, width, height)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(width * height, 512 * 1024))
            val c = if (preferSoftware) {
                val names = try {
                    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                        .filter { info ->
                            !info.isEncoder && info.supportedTypes.any { it.equals(MIME_AVC, ignoreCase = true) }
                        }
                        .map { it.name }
                } catch (_: Throwable) {
                    emptyList()
                }
                val swName = selectSoftwareAvcCodecName(names)
                if (swName != null) {
                    try {
                        MediaCodec.createByCodecName(swName)
                    } catch (t: Throwable) {
                        FileLogger.w(TAG, "Software codec $swName failed, falling back to default: ${t.message}")
                        MediaCodec.createDecoderByType(MIME_AVC)
                    }
                } else {
                    FileLogger.w(TAG, "No software AVC codec found in $names; falling back to default")
                    MediaCodec.createDecoderByType(MIME_AVC)
                }
            } else {
                MediaCodec.createDecoderByType(MIME_AVC)
            }
            c.configure(format, targetSurface, null, 0)
            c.start()
            FileLogger.i(TAG, "MediaCodec started: ${width}x${height} (${c.name}, preferSw=$preferSoftware)")
            c
        } catch (t: Throwable) {
            FileLogger.e(TAG, "Failed creating MediaCodec ${width}x${height} (preferSw=$preferSoftware)", t)
            null
        }
    }

    private fun releaseCodec(codec: MediaCodec?) {
        if (codec == null) return
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
    }
}
