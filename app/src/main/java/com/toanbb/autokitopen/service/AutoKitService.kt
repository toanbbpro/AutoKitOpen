package com.toanbb.autokitopen.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.audio.AudioPlayer
import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.MicCapture
import com.toanbb.autokitopen.audio.MicGate
import com.toanbb.autokitopen.log.FileLogger
import com.toanbb.autokitopen.ui.MainActivity
import com.toanbb.autokitopen.usb.Protocol
import com.toanbb.autokitopen.usb.UsbDongle
import com.toanbb.autokitopen.video.H264Decoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class AutoKitService : Service(), UsbDongle.Listener {
    companion object {
        private const val TAG = "AutoKitService"
        private const val CHANNEL_ID = "autokit_open_channel"
        private const val NOTIF_ID = 1001
    }

    enum class State(val label: String) {
        SEARCHING("Đang tìm USB dongle Carlinkit..."),
        PERMISSION("Đang chờ cấp quyền USB..."),
        DONGLE_CONNECTED("Đã kết nối dongle, đang chờ điện thoại..."),
        PHONE_PLUGGED("Đã kết nối điện thoại"),
        STREAMING("Đang truyền hình")
    }

    interface UiCallback {
        fun onStateChanged(state: State, detail: String)
    }

    inner class LocalBinder : Binder() {
        fun getService(): AutoKitService = this@AutoKitService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())

    lateinit var settings: AudioSettings
        private set
    private lateinit var micGate: MicGate
    private lateinit var audioPlayer: AudioPlayer
    private lateinit var micCapture: MicCapture
    private lateinit var h264Decoder: H264Decoder
    private lateinit var usbDongle: UsbDongle

    private var uiCallback: UiCallback? = null
    @Volatile
    private var currentState: State = State.SEARCHING
    @Volatile
    private var currentDetail: String = State.SEARCHING.label
    private var viewWidth = 800
    private var viewHeight = 480
    private var phonePlugged = false

    private val videoCount = AtomicInteger(0)
    private val audioPcmCount = AtomicInteger(0)
    private val statsRunnable = object : Runnable {
        override fun run() {
            val v = videoCount.getAndSet(0)
            val a = audioPcmCount.getAndSet(0)
            if (v > 0 || a > 0 || usbDongle.isConnected()) {
                FileLogger.i(TAG, "Stats 5s: video=$v pkts, audioPcm=$a pkts, droppedMic=${usbDongle.getDroppedMicCount()}, gate=${micGate.stateSummary()}")
            }
            mainHandler.postDelayed(this, 5000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = AudioSettings(this)
        FileLogger.init(this, settings)
        FileLogger.i(TAG, "Service onCreate")

        micGate = MicGate(settings.stopDebounceMs.toLong())
        audioPlayer = AudioPlayer(this, settings)
        micCapture = MicCapture(this, settings, micGate) { pcmBytes ->
            usbDongle.send(Protocol.buildMicAudio(pcmBytes), isMic = true)
        }
        h264Decoder = H264Decoder {
            if (usbDongle.isConnected()) {
                FileLogger.i(TAG, "Requesting keyframe (CMD_FRAME)")
                usbDongle.send(Protocol.buildCommand(Protocol.CMD_FRAME))
            }
        }
        usbDongle = UsbDongle(this, this)
        usbDongle.configure(settings, viewWidth, viewHeight)
        usbDongle.register()

        startAsForeground()
        mainHandler.postDelayed(statsRunnable, 5000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        usbDongle.configure(settings, viewWidth, viewHeight)
        usbDongle.scanAndConnect()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        FileLogger.i(TAG, "Service onDestroy")
        mainHandler.removeCallbacks(statsRunnable)
        micCapture.stopSession()
        audioPlayer.stopSession()
        h264Decoder.stop()
        usbDongle.unregister()
        super.onDestroy()
    }

    fun setUiCallback(callback: UiCallback?) {
        uiCallback = callback
        callback?.onStateChanged(currentState, currentDetail)
    }

    fun setViewSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        viewWidth = width
        viewHeight = height
        usbDongle.configure(settings, width, height)
    }

    fun setSurface(surface: Surface?) {
        h264Decoder.setSurface(surface)
    }

    fun sendTouch(action: Int, xNorm: Int, yNorm: Int) {
        if (!usbDongle.isConnected()) return
        usbDongle.send(Protocol.buildTouch(action, xNorm, yNorm))
    }

    fun triggerScan() {
        usbDongle.scanAndConnect()
    }

    fun isMicCaptureActive(): Boolean = micCapture.isRunning()

    fun getMicLevelPercent(): Int = micCapture.getCurrentLevelPercent()

    fun getMicLevelDb(): Float = micCapture.getCurrentDb()

    fun applyAudioSettings() {
        FileLogger.i(TAG, "Applying new settings: ${settings.summary()}")
        micGate.setStopDebounceMs(settings.stopDebounceMs.toLong())
        audioPlayer.restartTracks()
        micCapture.restart()
        if (usbDongle.isConnected()) {
            val useCarMic = settings.micType == AudioSettings.MIC_CAR
            usbDongle.send(Protocol.buildCommand(if (useCarMic) Protocol.CMD_MIC else Protocol.CMD_BOX_MIC))
        }
    }

    // UsbDongle.Listener
    override fun onSearching() {
        updateState(State.SEARCHING, State.SEARCHING.label)
    }

    override fun onPermissionPending() {
        updateState(State.PERMISSION, State.PERMISSION.label)
    }

    override fun onDongleConnected(deviceName: String) {
        updateState(State.DONGLE_CONNECTED, "Đã kết nối dongle ($deviceName)\nĐang chờ điện thoại...")
    }

    override fun onSessionStopped(reason: String) {
        phonePlugged = false
        micGate.reset()
        micCapture.stopSession()
        audioPlayer.stopSession()
        h264Decoder.stop()
        updateState(State.SEARCHING, "Đã ngắt kết nối: $reason\nĐang tìm USB dongle...")
    }

    override fun onMessage(header: Protocol.Header, payload: ByteArray) {
        when (header.type) {
            Protocol.MSG_VIDEO_DATA -> {
                videoCount.incrementAndGet()
                val vh = Protocol.parseVideoHeader(payload) ?: return
                if (payload.size > 20) {
                    val nal = payload.copyOfRange(20, payload.size)
                    h264Decoder.feed(vh.width, vh.height, nal)
                    if (currentState != State.STREAMING) {
                        updateState(State.STREAMING, "Đang truyền hình (${vh.width}x${vh.height})")
                    }
                }
            }
            Protocol.MSG_AUDIO_DATA -> {
                val pkt = Protocol.parseAudio(payload) ?: return
                when (pkt) {
                    is Protocol.AudioPacket.Command -> handleAudioCommand(pkt)
                    is Protocol.AudioPacket.Volume -> {
                        FileLogger.i(TAG, "AudioVolume: decode=${pkt.decodeType} type=${pkt.audioType} vol=${pkt.volume} dur=${pkt.duration}")
                    }
                    is Protocol.AudioPacket.Pcm -> {
                        audioPcmCount.incrementAndGet()
                        audioPlayer.playPcm(pkt.decodeType, pkt.audioType, pkt.data)
                    }
                }
            }
            Protocol.MSG_PLUGGED -> {
                val info = Protocol.parsePlugged(payload)
                val name = info?.let { Protocol.phoneTypeName(it.phoneType) } ?: "Unknown"
                FileLogger.i(TAG, "MSG_PLUGGED: type=$name wifi=${info?.wifi}")
                phonePlugged = true
                micGate.setStopDebounceMs(settings.stopDebounceMs.toLong())
                audioPlayer.startSession()
                micCapture.startSession()
                updateState(State.PHONE_PLUGGED, "Đã kết nối: $name\nĐang chờ hình ảnh...")
            }
            Protocol.MSG_UNPLUGGED -> {
                FileLogger.i(TAG, "MSG_UNPLUGGED")
                phonePlugged = false
                micGate.reset()
                micCapture.stopSession()
                audioPlayer.stopSession()
                updateState(State.DONGLE_CONNECTED, State.DONGLE_CONNECTED.label)
            }
            Protocol.MSG_COMMAND -> {
                val cmd = Protocol.parseCommand(payload) ?: return
                FileLogger.i(TAG, "MSG_COMMAND: ${Protocol.commandName(cmd)} ($cmd)")
                when (cmd) {
                    Protocol.CMD_START_RECORD_AUDIO -> micGate.setRecordCmdActive(true)
                    Protocol.CMD_STOP_RECORD_AUDIO -> micGate.setRecordCmdActive(false)
                }
            }
            Protocol.MSG_OPEN -> {
                FileLogger.i(TAG, "MSG_OPEN ack (${payload.size} bytes)")
            }
            Protocol.MSG_PHASE -> {
                val phase = Protocol.parseCommand(payload)
                FileLogger.i(TAG, "MSG_PHASE: $phase")
            }
            Protocol.MSG_SOFTWARE_VERSION,
            Protocol.MSG_BT_ADDRESS,
            Protocol.MSG_BT_PIN,
            Protocol.MSG_BT_DEVICE_NAME,
            Protocol.MSG_WIFI_DEVICE_NAME,
            Protocol.MSG_BT_PAIRED_LIST,
            Protocol.MSG_BOX_SETTINGS -> {
                val text = String(payload, StandardCharsets.UTF_8).trim('\u0000', ' ', '\n', '\r')
                FileLogger.i(TAG, "${Protocol.messageTypeName(header.type)}: $text")
            }
            Protocol.MSG_MEDIA_DATA -> {
                FileLogger.d(TAG, "MSG_MEDIA_DATA len=${payload.size}")
            }
            else -> {
                FileLogger.i(TAG, "RX ${Protocol.messageTypeName(header.type)} (0x${header.type.toString(16)}) len=${payload.size}")
            }
        }
    }

    private fun handleAudioCommand(pkt: Protocol.AudioPacket.Command) {
        val name = Protocol.audioCommandName(pkt.command)
        FileLogger.i(TAG, "AudioCommand: $name (${pkt.command}) decode=${pkt.decodeType} audioType=${pkt.audioType} vol=${pkt.volume}")
        when (pkt.command) {
            Protocol.AUDIO_CMD_PHONECALL_START -> {
                micGate.setCallActive(true)
                audioPlayer.onPhoneCallStart()
            }
            Protocol.AUDIO_CMD_PHONECALL_STOP -> {
                micGate.setCallActive(false)
                audioPlayer.onPhoneCallStop()
            }
            Protocol.AUDIO_CMD_SIRI_START -> {
                micGate.setSiriActive(true)
            }
            Protocol.AUDIO_CMD_SIRI_STOP -> {
                micGate.setSiriActive(false)
            }
        }
    }

    private fun updateState(state: State, detail: String) {
        currentState = state
        currentDetail = detail
        mainHandler.post {
            uiCallback?.onStateChanged(state, detail)
            updateNotification(detail.replace('\n', ' '))
        }
    }

    private fun startAsForeground() {
        createNotificationChannel()
        val notif = buildNotification(currentDetail)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE else 0
        val pi = PendingIntent.getActivity(this, 0, intent, flags)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }
}
