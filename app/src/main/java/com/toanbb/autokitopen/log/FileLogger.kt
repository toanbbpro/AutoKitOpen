package com.toanbb.autokitopen.log

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Environment
import android.util.Log
import com.toanbb.autokitopen.audio.AudioSettings
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

object FileLogger {
    private const val TAG = "AutoKitOpen"
    private const val MAX_FILES = 10
    private val lineDateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileDateFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    private val queue = LinkedBlockingQueue<String>(4096)
    private val initialized = AtomicBoolean(false)
    private var writerThread: Thread? = null
    @Volatile
    private var logFile: File? = null

    fun init(context: Context, settings: AudioSettings) {
        if (!initialized.compareAndSet(false, true)) return
        val dir = resolveLogDir(context)
        val file = try {
            dir.mkdirs()
            pruneOldLogs(dir)
            val f = File(dir, "autokit_${fileDateFmt.format(Date())}.log")
            f.createNewFile()
            f
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create log file in $dir", t)
            val fallback = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
            fallback.mkdirs()
            pruneOldLogs(fallback)
            File(fallback, "autokit_${fileDateFmt.format(Date())}.log")
        }
        logFile = file

        writerThread = Thread({
            var bw: BufferedWriter? = null
            try {
                bw = BufferedWriter(FileWriter(file, true), 8192)
                var count = 0
                while (true) {
                    val line = queue.take()
                    bw.write(line)
                    bw.newLine()
                    count++
                    if (queue.isEmpty() || count >= 16) {
                        bw.flush()
                        count = 0
                    }
                }
            } catch (_: InterruptedException) {
                // exit
            } catch (t: Throwable) {
                Log.e(TAG, "Log writer error", t)
            } finally {
                try {
                    bw?.flush()
                    bw?.close()
                } catch (_: Throwable) {
                }
            }
        }, "LogWriter").apply {
            isDaemon = true
            start()
        }

        writeHeader(context, settings)
    }

    private fun resolveLogDir(context: Context): File {
        return try {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val dir = File(dl, "AutoKitOpen")
            if (!dir.exists()) dir.mkdirs()
            if (dir.exists() && dir.canWrite()) {
                val probe = File(dir, ".probe")
                probe.writeText("ok")
                probe.delete()
                dir
            } else {
                File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
            }
        } catch (_: Throwable) {
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
        }
    }

    private fun pruneOldLogs(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("autokit_") && f.name.endsWith(".log") }
            ?: return
        if (files.size < MAX_FILES) return
        files.sortBy { it.lastModified() }
        val toDelete = files.size - MAX_FILES + 1
        for (i in 0 until toDelete) {
            files[i].delete()
        }
    }

    private fun writeHeader(context: Context, settings: AudioSettings) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "?"
        val outFrames = am?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "?"
        val aecAvail = try { AcousticEchoCanceler.isAvailable() } catch (_: Throwable) { false }
        val nsAvail = try { NoiseSuppressor.isAvailable() } catch (_: Throwable) { false }

        i("Logger", "=== AutoKit Open Session Started ===")
        i("Logger", "Log file: ${currentLogPath()}")
        i("Logger", "Device: ${Build.MANUFACTURER} ${Build.MODEL} (hw=${Build.HARDWARE})")
        i("Logger", "Android SDK: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE}), ABIs: ${Build.SUPPORTED_ABIS.joinToString(",")}")
        i("Logger", "Audio HAL: sampleRate=$outRate framesPerBuf=$outFrames aecAvail=$aecAvail nsAvail=$nsAvail")
        i("Logger", "Settings: ${settings.summary()}")
    }

    fun currentLogPath(): String = logFile?.absolutePath ?: "(chưa khởi tạo)"

    fun d(tag: String, msg: String) = log("D", tag, msg)
    fun i(tag: String, msg: String) = log("I", tag, msg)
    fun w(tag: String, msg: String) = log("W", tag, msg)
    fun e(tag: String, msg: String, tr: Throwable? = null) {
        val full = if (tr != null) "$msg | ${Log.getStackTraceString(tr)}" else msg
        log("E", tag, full)
    }

    private fun log(level: String, tag: String, msg: String) {
        val fullTag = "$TAG/$tag"
        when (level) {
            "D" -> Log.d(fullTag, msg)
            "I" -> Log.i(fullTag, msg)
            "W" -> Log.w(fullTag, msg)
            else -> Log.e(fullTag, msg)
        }
        val ts = synchronized(lineDateFmt) { lineDateFmt.format(Date()) }
        val thread = Thread.currentThread().name
        val line = "$ts $level [$thread] $tag: $msg"
        queue.offer(line)
    }
}
