package com.toanbb.autokitopen.log

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
    private const val MAX_COPY_BYTES = 2 * 1024 * 1024
    private val lineDateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileDateFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    private val queue = LinkedBlockingQueue<String>(4096)
    private val initialized = AtomicBoolean(false)
    private val upgrading = AtomicBoolean(false)
    private val upgradePending = AtomicBoolean(false)
    private var writerThread: Thread? = null
    @Volatile
    private var logFile: File? = null
    @Volatile
    private var currentFileName: String = ""

    fun init(context: Context, settings: AudioSettings) {
        if (!initialized.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val fileName = "autokit_${fileDateFmt.format(Date())}.log"
        currentFileName = fileName

        writerThread = Thread({
            val dir = resolveLogDir(appCtx)
            val file = try {
                dir.mkdirs()
                pruneOldLogs(dir)
                val f = File(dir, fileName)
                f.createNewFile()
                f
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to create log file in $dir", t)
                val fallback = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "logs")
                fallback.mkdirs()
                pruneOldLogs(fallback)
                File(fallback, fileName)
            }
            var activeFile = file
            logFile = file
            var bw: BufferedWriter? = null
            try {
                bw = BufferedWriter(FileWriter(activeFile, true), 8192)
                var count = 0
                while (true) {
                    if (upgradePending.compareAndSet(true, false)) {
                        val pubDir = resolvePublicLogDir()
                        if (pubDir != null && !activeFile.absolutePath.contains("/Download/AutoKitOpen/")) {
                            val name = if (currentFileName.isNotEmpty()) currentFileName else "autokit_${fileDateFmt.format(Date())}.log"
                            val pendingSwitch = File(pubDir, name)
                            try {
                                pruneOldLogs(pubDir)
                                if (!pendingSwitch.exists()) pendingSwitch.createNewFile()
                                bw?.flush()
                                bw?.close()
                                val oldFile = activeFile
                                val oldContent = try {
                                    if (oldFile.exists() && oldFile.length() in 1 until MAX_COPY_BYTES) {
                                        oldFile.readBytes()
                                    } else null
                                } catch (_: Throwable) {
                                    null
                                }
                                activeFile = pendingSwitch
                                logFile = pendingSwitch
                                if (oldContent != null) {
                                    activeFile.writeBytes(oldContent)
                                }
                                bw = BufferedWriter(FileWriter(activeFile, true), 8192)
                                val ts = synchronized(lineDateFmt) { lineDateFmt.format(Date()) }
                                bw.write("$ts I [LogWriter] Logger: Log moved from ${oldFile.absolutePath} to ${activeFile.absolutePath}")
                                bw.newLine()
                                bw.flush()
                                Log.i("$TAG/Logger", "Log moved from ${oldFile.absolutePath} to ${activeFile.absolutePath}")
                            } catch (t: Throwable) {
                                Log.e(TAG, "Failed switching log file to $pendingSwitch", t)
                                activeFile = activeFile.takeIf { it.exists() } ?: file
                                logFile = activeFile
                                bw = BufferedWriter(FileWriter(activeFile, true), 8192)
                            }
                            count = 0
                        }
                        upgrading.set(false)
                    }

                    val line = queue.take()
                    bw?.write(line)
                    bw?.newLine()
                    count++
                    if (queue.isEmpty() || count >= 16 || upgradePending.get()) {
                        bw?.flush()
                        count = 0
                    }
                }
            } catch (_: InterruptedException) {
                // exit
            } catch (t: Throwable) {
                Log.e(TAG, "Log writer error", t)
            } finally {
                upgrading.set(false)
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

        writeHeader(appCtx, settings)
    }

    fun tryUpgradeToPublic(context: Context) {
        if (!initialized.get()) return
        val cur = logFile
        if (cur != null && cur.absolutePath.contains("/Download/AutoKitOpen/")) return
        if (!upgrading.compareAndSet(false, true)) return
        upgradePending.set(true)
        // Wake writer thread without touching disk on the caller thread
        val ts = synchronized(lineDateFmt) { lineDateFmt.format(Date()) }
        queue.offer("$ts I [${Thread.currentThread().name}] Logger: Checking public Download log path")
    }

    private fun resolveLogDir(context: Context): File {
        resolvePublicLogDir()?.let { return it }
        return File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    }

    private fun resolvePublicLogDir(): File? {
        val candidates = mutableListOf<File>()
        try {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            candidates.add(File(dl, "AutoKitOpen"))
        } catch (_: Throwable) {
        }
        try {
            @Suppress("DEPRECATION")
            val ext = Environment.getExternalStorageDirectory()
            candidates.add(File(ext, "Download/AutoKitOpen"))
        } catch (_: Throwable) {
        }

        for (dir in candidates) {
            try {
                if (!dir.exists()) dir.mkdirs()
                if (dir.exists() && dir.canWrite()) {
                    val probe = File(dir, ".probe")
                    probe.writeText("ok")
                    probe.delete()
                    return dir
                }
            } catch (_: Throwable) {
            }
        }
        return null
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
        val writePerm = if (Build.VERSION.SDK_INT >= 23) {
            val g = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            if (g == PackageManager.PERMISSION_GRANTED) "GRANTED" else "DENIED($g)"
        } else {
            "INSTALL_TIME"
        }

        i("Logger", "=== AutoKit Open Session Started ===")
        i("Logger", "Log file: ${currentLogPath()}")
        i("Logger", "WRITE_EXTERNAL_STORAGE: $writePerm")
        i("Logger", "Device: ${Build.MANUFACTURER} ${Build.MODEL} (hw=${Build.HARDWARE})")
        i("Logger", "Android SDK: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE}), ABIs: ${Build.SUPPORTED_ABIS.joinToString(",")}")
        i("Logger", "Audio HAL: sampleRate=$outRate framesPerBuf=$outFrames aecAvail=$aecAvail nsAvail=$nsAvail")
        i("Logger", "Settings: ${settings.summary()}")
    }

    fun currentLogPath(): String? = logFile?.absolutePath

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
