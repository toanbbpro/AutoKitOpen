package com.toanbb.autokitopen.video

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.toanbb.autokitopen.log.FileLogger
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class H264Decoder(
    private val onRequestKeyframe: () -> Unit
) {
    companion object {
        private const val TAG = "H264Decoder"
        private const val MIME_AVC = "video/avc"
        private const val MAX_QUEUE_FRAMES = 30
    }

    private data class VideoFrame(val width: Int, val height: Int, val data: ByteArray)

    private val queue = LinkedBlockingQueue<VideoFrame>()
    private val running = AtomicBoolean(false)
    private val droppedFrames = AtomicInteger(0)

    @Volatile
    private var surface: Surface? = null
    private var decoderThread: Thread? = null

    fun setSurface(newSurface: Surface?) {
        val old = surface
        surface = newSurface
        if (newSurface != null && newSurface != old) {
            FileLogger.i(TAG, "Surface attached")
            queue.clear()
            ensureRunning()
            onRequestKeyframe()
        } else if (newSurface == null) {
            FileLogger.i(TAG, "Surface detached")
            queue.clear()
        }
    }

    fun feed(width: Int, height: Int, data: ByteArray) {
        if (surface == null || data.isEmpty()) return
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
    }

    private fun ensureRunning() {
        if (!running.compareAndSet(false, true)) return
        decoderThread = Thread({
            var codec: MediaCodec? = null
            var configuredSurface: Surface? = null
            var configuredW = 0
            var configuredH = 0
            val bufferInfo = MediaCodec.BufferInfo()
            var renderedCount = 0
            var lastStatsMs = System.currentTimeMillis()
            var lastDropped = droppedFrames.get()
            var ptsUs = 0L

            while (running.get()) {
                try {
                    val frame = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    val targetSurface = surface
                    if (targetSurface == null || !targetSurface.isValid) {
                        releaseCodec(codec)
                        codec = null
                        configuredSurface = null
                        continue
                    }

                    val needReconfig = codec == null ||
                        configuredSurface != targetSurface ||
                        (frame.width > 0 && frame.height > 0 && (frame.width != configuredW || frame.height != configuredH))

                    if (needReconfig) {
                        releaseCodec(codec)
                        val w = if (frame.width > 0) frame.width else 800
                        val h = if (frame.height > 0) frame.height else 480
                        codec = createCodec(targetSurface, w, h)
                        configuredSurface = targetSurface
                        configuredW = w
                        configuredH = h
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
                                activeCodec.queueInputBuffer(inIdx, 0, frame.data.size, ptsUs, 0)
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
                        outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, 0L)
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastStatsMs >= 5000L) {
                        val fps = renderedCount * 1000.0 / (now - lastStatsMs)
                        val totalDrop = droppedFrames.get()
                        FileLogger.i(TAG, "Video: ${String.format(java.util.Locale.US, "%.1f", fps)} fps, dropped+${totalDrop - lastDropped} (total=$totalDrop), ${configuredW}x${configuredH}")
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
                    configuredSurface = null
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
