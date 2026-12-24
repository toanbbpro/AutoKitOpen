package com.toanbb.autokitopen.video

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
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
    }

    private data class VideoFrame(val width: Int, val height: Int, val data: ByteArray)

    private val queue = LinkedBlockingQueue<VideoFrame>()
    private val running = AtomicBoolean(false)
    private val droppedFrames = AtomicInteger(0)
    private val pendingSurfaceSwap = AtomicBoolean(false)
    private val resumeRequestedAtMs = AtomicLong(-1L)

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var swapUnsupported = Build.VERSION.SDK_INT < 23

    private var dummyTexture: SurfaceTexture? = null
    private var dummySurface: Surface? = null
    private var decoderThread: Thread? = null

    fun setSurface(newSurface: Surface?) {
        val old = surface
        if (newSurface === old) return
        surface = newSurface
        if (newSurface != null) {
            FileLogger.i(TAG, "Surface attached (fastSwap=${!swapUnsupported})")
            resumeRequestedAtMs.set(System.currentTimeMillis())
            pendingSurfaceSwap.set(true)
            ensureRunning()
            onRequestKeyframe()
        } else {
            FileLogger.i(TAG, "Surface detached (fastSwap=${!swapUnsupported})")
            pendingSurfaceSwap.set(true)
            if (swapUnsupported) {
                queue.clear()
            }
        }
    }

    fun feed(width: Int, height: Int, data: ByteArray) {
        if (data.isEmpty()) return
        if (swapUnsupported && surface == null) return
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
        releaseDummySurface()
    }

    private fun getOrCreateDummySurface(w: Int, h: Int): Surface? {
        dummySurface?.let { if (it.isValid) return it }
        releaseDummySurface()
        return try {
            val st = SurfaceTexture(0)
            st.setDefaultBufferSize(if (w > 0) w else 800, if (h > 0) h else 480)
            val s = Surface(st)
            dummyTexture = st
            dummySurface = s
            s
        } catch (t: Throwable) {
            FileLogger.w(TAG, "Failed creating dummy surface: ${t.message}")
            null
        }
    }

    private fun releaseDummySurface() {
        try { dummySurface?.release() } catch (_: Throwable) {}
        try { dummyTexture?.release() } catch (_: Throwable) {}
        dummySurface = null
        dummyTexture = null
    }

    private fun ensureRunning() {
        if (!running.compareAndSet(false, true)) return
        decoderThread = Thread({
            var codec: MediaCodec? = null
            var activeOutSurface: Surface? = null
            var configuredW = 0
            var configuredH = 0
            val bufferInfo = MediaCodec.BufferInfo()
            var renderedCount = 0
            var lastStatsMs = System.currentTimeMillis()
            var lastDropped = droppedFrames.get()
            var ptsUs = 0L

            while (running.get()) {
                try {
                    val frame = queue.poll(200, TimeUnit.MILLISECONDS)
                    val realSurface = surface
                    val realValid = realSurface != null && realSurface.isValid

                    // Handle pending surface swap even when no frame has arrived yet
                    if (pendingSurfaceSwap.getAndSet(false) && codec != null) {
                        if (!swapUnsupported && Build.VERSION.SDK_INT >= 23) {
                            val swapTarget = if (realValid) realSurface else getOrCreateDummySurface(configuredW, configuredH)
                            if (swapTarget != null && swapTarget !== activeOutSurface) {
                                try {
                                    codec.setOutputSurface(swapTarget)
                                    activeOutSurface = swapTarget
                                    FileLogger.i(TAG, "setOutputSurface -> ${if (realValid) "REAL" else "DUMMY"}")
                                } catch (t: Throwable) {
                                    FileLogger.w(TAG, "setOutputSurface unsupported, fallback recreate: ${t.message}")
                                    swapUnsupported = true
                                    releaseCodec(codec)
                                    codec = null
                                    activeOutSurface = null
                                    onRequestKeyframe()
                                }
                            }
                        } else if (!realValid) {
                            releaseCodec(codec)
                            codec = null
                            activeOutSurface = null
                        } else if (activeOutSurface !== realSurface) {
                            releaseCodec(codec)
                            codec = null
                            activeOutSurface = null
                        }
                    }

                    if (frame == null) continue

                    val sizeChanged = frame.width > 0 && frame.height > 0 &&
                        (frame.width != configuredW || frame.height != configuredH)

                    val needCreate = codec == null || sizeChanged ||
                        (swapUnsupported && realValid && activeOutSurface !== realSurface)

                    if (needCreate) {
                        releaseCodec(codec)
                        codec = null
                        activeOutSurface = null
                        val w = if (frame.width > 0) frame.width else 800
                        val h = if (frame.height > 0) frame.height else 480
                        val initSurface = if (realValid) {
                            realSurface
                        } else if (!swapUnsupported) {
                            getOrCreateDummySurface(w, h)
                        } else {
                            null
                        }
                        if (initSurface == null) {
                            continue
                        }
                        codec = createCodec(initSurface, w, h)
                        activeOutSurface = initSurface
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

                    val shouldRender = realValid && activeOutSurface === realSurface
                    var outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, 0L)
                    while (outIdx >= 0) {
                        activeCodec.releaseOutputBuffer(outIdx, shouldRender)
                        if (shouldRender) {
                            renderedCount++
                            val reqMs = resumeRequestedAtMs.getAndSet(-1L)
                            if (reqMs > 0L) {
                                FileLogger.i(TAG, "Resume render latency=${System.currentTimeMillis() - reqMs}ms")
                            }
                        }
                        outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, 0L)
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastStatsMs >= 5000L) {
                        val fps = renderedCount * 1000.0 / (now - lastStatsMs)
                        val totalDrop = droppedFrames.get()
                        FileLogger.i(
                            TAG,
                            "Video: ${String.format(java.util.Locale.US, "%.1f", fps)} fps, dropped+${totalDrop - lastDropped} (total=$totalDrop), ${configuredW}x${configuredH}, render=$shouldRender"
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
                    activeOutSurface = null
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
