package com.toanbb.autokitopen.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.audio.AudioPlayer
import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.resolveAutoConnectMac
import com.toanbb.autokitopen.audio.MicCapture
import com.toanbb.autokitopen.audio.MicGate
import com.toanbb.autokitopen.log.FileLogger
import com.toanbb.autokitopen.ui.MainActivity
import com.toanbb.autokitopen.update.UpdateManager
import com.toanbb.autokitopen.usb.Protocol
import com.toanbb.autokitopen.usb.UsbDongle
import com.toanbb.autokitopen.video.H264Decoder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AutoKitService : Service(), UsbDongle.Listener {
    companion object {
        private const val TAG = "AutoKitService"
        private const val TAG_KEYS = "Keys"
        private const val CHANNEL_ID = "autokit_open_channel"
        private const val NOTIF_ID = 1001
        private const val UPDATE_NOTIF_ID = 1002
        private const val ACTION_HY_MEDIA_BUTTON = "hy.intent.action.MEDIA_BUTTON"
    }

    enum class State(val labelRes: Int) {
        SEARCHING(R.string.state_searching),
        PERMISSION(R.string.state_permission),
        DONGLE_CONNECTED(R.string.state_dongle_connected),
        PHONE_PLUGGED(R.string.state_phone_plugged),
        STREAMING(R.string.state_streaming)
    }

    interface UiCallback {
        fun onStateChanged(state: State, detail: String)
        fun onPairedDevicesChanged(devices: List<Protocol.PairedDevice>, btName: String?)
        fun onVideoSizeChanged(width: Int, height: Int)
    }

    inner class LocalBinder : Binder() {
        fun getService(): AutoKitService = this@AutoKitService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaReceiverRegistered = AtomicBoolean(false)
    private val wifiReceiverRegistered = AtomicBoolean(false)

    lateinit var settings: AudioSettings
        private set
    private lateinit var micGate: MicGate
    private lateinit var audioPlayer: AudioPlayer
    private lateinit var micCapture: MicCapture
    private lateinit var h264Decoder: H264Decoder
    private lateinit var usbDongle: UsbDongle

    private var mediaSession: MediaSession? = null
    private var uiCallback: UiCallback? = null
    @Volatile
    private var currentState: State = State.SEARCHING
    @Volatile
    private var currentDetail: String = ""
    private var viewWidth = 800
    private var viewHeight = 480
    @Volatile
    private var videoW = 0
    @Volatile
    private var videoH = 0
    private var phonePlugged = false
    private var autoConnectAttempted = false
    private var activeBtMac: String = ""
    private var activeBtName: String = ""
    @Volatile
    private var pairedDevices: List<Protocol.PairedDevice> = emptyList()
    @Volatile
    private var dongleBtName: String? = null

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

    private val mediaButtonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val extrasDesc = try {
                val b = intent.extras
                if (b == null || b.isEmpty) {
                    "(none)"
                } else {
                    b.keySet().joinToString(", ") { k ->
                        @Suppress("DEPRECATION")
                        "$k=${b.get(k)}"
                    }
                }
            } catch (t: Throwable) {
                "(err: ${t.message})"
            }
            FileLogger.i(TAG_KEYS, "Broadcast ${intent.action} extras=[$extrasDesc]")
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            if (event != null) {
                handleMappedKeyEvent(event, source = "broadcast:${intent.action}")
            }
        }
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (UpdateManager.isOnWifi(context)) {
                triggerUpdateCheck()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        currentDetail = getString(State.SEARCHING.labelRes)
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
        registerMediaButtonReceiver()
        registerWifiReceiver()

        startAsForeground()
        mainHandler.postDelayed(statsRunnable, 5000L)
        triggerUpdateCheck()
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
        releaseMediaSession()
        unregisterMediaButtonReceiver()
        unregisterWifiReceiver()
        micCapture.stopSession()
        audioPlayer.stopSession()
        h264Decoder.stop()
        usbDongle.unregister()
        try {
            @Suppress("DEPRECATION")
            stopForeground(true)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    fun setUiCallback(callback: UiCallback?) {
        uiCallback = callback
        callback?.onStateChanged(currentState, currentDetail)
        callback?.onPairedDevicesChanged(pairedDevices, dongleBtName)
        if (videoW > 0 && videoH > 0) {
            callback?.onVideoSizeChanged(videoW, videoH)
        }
    }

    fun getPairedDevices(): List<Protocol.PairedDevice> = pairedDevices

    fun connectToDevice(mac: String, name: String) {
        if (!usbDongle.isConnected()) return
        FileLogger.i(TAG, "Manual connect requested: $name ($mac)")
        autoConnectAttempted = true
        settings.lastConnectedMac = mac
        if (name.isNotBlank()) settings.lastConnectedName = name
        usbDongle.send(Protocol.buildConnectBtAddress(mac))
        updateState(State.DONGLE_CONNECTED, getString(R.string.state_connecting_to, name))
    }

    fun forgetDevice(mac: String) {
        if (!usbDongle.isConnected()) return
        FileLogger.i(TAG, "Forget paired device: $mac")
        usbDongle.send(Protocol.buildForgetBtAddress(mac))
        if (settings.preferredDeviceMac.equals(mac, ignoreCase = true)) {
            settings.preferredDeviceMac = ""
            settings.preferredDeviceName = ""
            if (settings.autoConnectMode == AudioSettings.AUTO_CONNECT_PINNED) {
                settings.autoConnectMode = AudioSettings.AUTO_CONNECT_LAST
            }
        }
        if (settings.lastConnectedMac.equals(mac, ignoreCase = true)) {
            settings.lastConnectedMac = ""
            settings.lastConnectedName = ""
        }
        pairedDevices = pairedDevices.filterNot { it.mac.equals(mac, ignoreCase = true) }
        notifyPairedDevices()
    }

    private fun notifyPairedDevices() {
        val list = pairedDevices
        val bt = dongleBtName
        mainHandler.post {
            uiCallback?.onPairedDevicesChanged(list, bt)
        }
    }

    fun currentState(): State = currentState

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

    fun sendCommand(cmd: Int) {
        if (!usbDongle.isConnected()) return
        FileLogger.i(TAG_KEYS, "TX Command: ${Protocol.commandName(cmd)} ($cmd)")
        usbDongle.send(Protocol.buildCommand(cmd))
    }

    fun isDongleConnected(): Boolean = usbDongle.isConnected()

    fun isCallActive(): Boolean = micGate.isCallActive()

    fun handleMappedKeyEvent(event: KeyEvent, source: String): Boolean {
        val codeName = KeyEvent.keyCodeToString(event.keyCode)
        val actName = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> "ACT(${event.action})"
        }
        FileLogger.i(TAG_KEYS, "[$source] key=$codeName(${event.keyCode}) scan=${event.scanCode} action=$actName callActive=${isCallActive()}")

        if (!usbDongle.isConnected()) return false

        val cmd: Int? = when (event.keyCode) {
            KeyEvent.KEYCODE_CALL -> Protocol.CMD_ACCEPT_PHONE
            KeyEvent.KEYCODE_ENDCALL -> Protocol.CMD_REJECT_PHONE
            KeyEvent.KEYCODE_HEADSETHOOK -> if (isCallActive()) Protocol.CMD_ACCEPT_PHONE else Protocol.CMD_PLAY_OR_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Protocol.CMD_PLAY_OR_PAUSE
            KeyEvent.KEYCODE_MEDIA_NEXT -> Protocol.CMD_NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Protocol.CMD_PREV
            KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> Protocol.CMD_SIRI
            else -> null
        }
        if (cmd == null) return false
        if (event.action == KeyEvent.ACTION_UP) {
            sendCommand(cmd)
        }
        return true
    }

    fun triggerScan() {
        usbDongle.scanAndConnect()
    }

    fun isMicCaptureActive(): Boolean = micCapture.isRunning()

    fun reclaimAudioFocus() {
        if (phonePlugged) audioPlayer.reclaimFocus()
    }

    fun getMicLevelPercent(): Int = micCapture.getCurrentLevelPercent()

    fun getMicLevelDb(): Float = micCapture.getCurrentDb()

    fun perfSummary(): String = h264Decoder.statsSummary()

    fun applyAudioSettings() {
        FileLogger.i(TAG, "Applying new settings: ${settings.summary()}")
        micGate.setStopDebounceMs(settings.stopDebounceMs.toLong())
        audioPlayer.applyVolumes()
        audioPlayer.restartTracks()
        micCapture.restart()
        if (usbDongle.isConnected()) {
            val useCarMic = settings.micType == AudioSettings.MIC_CAR
            usbDongle.send(Protocol.buildCommand(if (useCarMic) Protocol.CMD_MIC else Protocol.CMD_BOX_MIC))
        }
        sendNightMode()
    }

    private fun sendNightMode() {
        if (!usbDongle.isConnected()) return
        val cmd = if (settings.isNightActive()) Protocol.CMD_ENABLE_NIGHT_MODE else Protocol.CMD_DISABLE_NIGHT_MODE
        usbDongle.send(Protocol.buildCommand(cmd))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (settings.nightMode == AudioSettings.NIGHT_SYSTEM) {
            sendNightMode()
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerMediaButtonReceiver() {
        if (!mediaReceiverRegistered.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(ACTION_HY_MEDIA_BUTTON)
            addAction(Intent.ACTION_MEDIA_BUTTON)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mediaButtonReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(mediaButtonReceiver, filter)
        }
        FileLogger.i(TAG_KEYS, "Registered media button receiver (hy + android)")
    }

    private fun unregisterMediaButtonReceiver() {
        if (mediaReceiverRegistered.compareAndSet(true, false)) {
            try {
                unregisterReceiver(mediaButtonReceiver)
            } catch (_: Throwable) {
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerWifiReceiver() {
        if (!wifiReceiverRegistered.compareAndSet(false, true)) return
        val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wifiReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(wifiReceiver, filter)
        }
    }

    private fun unregisterWifiReceiver() {
        if (wifiReceiverRegistered.compareAndSet(true, false)) {
            try {
                unregisterReceiver(wifiReceiver)
            } catch (_: Throwable) {
            }
        }
    }

    private fun triggerUpdateCheck() {
        UpdateManager.checkAsync(
            this,
            force = false,
            onDownloaded = { version, file, _ ->
                mainHandler.post { postUpdateNotification(version, file) }
            }
        )
    }

    private fun postUpdateNotification(version: String, file: File) {
        try {
            val installIntent = UpdateManager.installIntent(this, file)
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE else 0
            val pi = PendingIntent.getActivity(this, 1002, installIntent, flags)
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val notif = builder
                .setSmallIcon(R.drawable.ic_stat_autokit)
                .setContentTitle(getString(R.string.notif_update_title, version))
                .setContentText(getString(R.string.notif_update_text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(UPDATE_NOTIF_ID, notif)
        } catch (t: Throwable) {
            FileLogger.w(UpdateManager.TAG, "Failed posting update notification: ${t.message}")
        }
    }

    private fun startMediaSession() {
        releaseMediaSession()
        try {
            val ms = MediaSession(this, "AutoKitOpen")
            @Suppress("DEPRECATION")
            ms.setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            ms.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    if (event != null && handleMappedKeyEvent(event, source = "MediaSession")) {
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            val state = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                .build()
            ms.setPlaybackState(state)
            ms.isActive = true
            mediaSession = ms
            FileLogger.i(TAG_KEYS, "MediaSession started")
        } catch (t: Throwable) {
            FileLogger.w(TAG_KEYS, "MediaSession start failed: ${t.message}")
        }
    }

    private fun releaseMediaSession() {
        val ms = mediaSession ?: return
        mediaSession = null
        try {
            ms.isActive = false
            ms.release()
            FileLogger.i(TAG_KEYS, "MediaSession released")
        } catch (_: Throwable) {
        }
    }

    // UsbDongle.Listener
    override fun onSearching() {
        updateState(State.SEARCHING, getString(State.SEARCHING.labelRes))
    }

    override fun onPermissionPending() {
        updateState(State.PERMISSION, getString(State.PERMISSION.labelRes))
    }

    override fun onDongleConnected(deviceName: String) {
        autoConnectAttempted = false
        updateState(State.DONGLE_CONNECTED, getString(R.string.state_dongle_connected_detail, deviceName))
    }

    override fun onSessionStopped(reason: String) {
        phonePlugged = false
        autoConnectAttempted = false
        activeBtMac = ""
        activeBtName = ""
        pairedDevices = emptyList()
        dongleBtName = null
        notifyPairedDevices()
        releaseMediaSession()
        micGate.reset()
        micCapture.stopSession()
        audioPlayer.stopSession()
        h264Decoder.stop()
        updateState(State.SEARCHING, getString(R.string.state_disconnected, reason))
    }

    override fun onMessage(header: Protocol.Header, payload: ByteArray) {
        when (header.type) {
            Protocol.MSG_VIDEO_DATA -> {
                videoCount.incrementAndGet()
                val vh = Protocol.parseVideoHeader(payload) ?: return
                if (vh.width > 0 && vh.height > 0 && (vh.width != videoW || vh.height != videoH)) {
                    videoW = vh.width
                    videoH = vh.height
                    val w = vh.width
                    val h = vh.height
                    mainHandler.post { uiCallback?.onVideoSizeChanged(w, h) }
                }
                if (payload.size > 20) {
                    val nal = payload.copyOfRange(20, payload.size)
                    h264Decoder.feed(vh.width, vh.height, nal)
                    if (currentState != State.STREAMING) {
                        updateState(State.STREAMING, getString(R.string.state_streaming_detail, vh.width, vh.height))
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
                autoConnectAttempted = true
                if (activeBtMac.isNotBlank()) {
                    settings.lastConnectedMac = activeBtMac
                    if (activeBtName.isNotBlank()) settings.lastConnectedName = activeBtName
                }
                h264Decoder.resetSession()
                micGate.setStopDebounceMs(settings.stopDebounceMs.toLong())
                audioPlayer.startSession()
                micCapture.startSession()
                mainHandler.post { startMediaSession() }
                updateState(State.PHONE_PLUGGED, getString(R.string.state_phone_plugged_detail, name))
            }
            Protocol.MSG_UNPLUGGED -> {
                FileLogger.i(TAG, "MSG_UNPLUGGED")
                phonePlugged = false
                h264Decoder.resetSession()
                mainHandler.post { releaseMediaSession() }
                micGate.reset()
                micCapture.stopSession()
                audioPlayer.stopSession()
                updateState(State.DONGLE_CONNECTED, getString(State.DONGLE_CONNECTED.labelRes))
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
            Protocol.MSG_BT_DEVICE_NAME -> {
                val text = String(payload, StandardCharsets.UTF_8).trim('\u0000', ' ', '\n', '\r')
                FileLogger.i(TAG, "BluetoothDeviceName: $text")
                if (text.isNotEmpty()) {
                    dongleBtName = text
                    notifyPairedDevices()
                }
            }
            Protocol.MSG_BT_PAIRED_LIST -> {
                val text = String(payload, StandardCharsets.UTF_8).trim('\u0000', ' ', '\n', '\r')
                val parsed = Protocol.parsePairedList(payload)
                FileLogger.i(TAG, "BluetoothPairedList (${parsed.size} devices): $text")
                pairedDevices = parsed
                notifyPairedDevices()
                maybeAutoConnect(parsed)
            }
            Protocol.MSG_BOX_SETTINGS -> {
                val text = String(payload, StandardCharsets.UTF_8).trim('\u0000', ' ', '\n', '\r')
                FileLogger.i(TAG, "BoxSettings: $text")
                try {
                    val obj = org.json.JSONObject(text)
                    val mac = obj.optString("btMacAddr", "").trim()
                    val name = obj.optString("btName", "").trim()
                    if (mac.isNotEmpty()) {
                        activeBtMac = mac
                        if (name.isNotEmpty()) activeBtName = name
                        settings.lastConnectedMac = mac
                        if (name.isNotEmpty()) settings.lastConnectedName = name
                    }
                } catch (_: Throwable) {
                }
            }
            Protocol.MSG_SOFTWARE_VERSION,
            Protocol.MSG_BT_ADDRESS,
            Protocol.MSG_BT_PIN,
            Protocol.MSG_WIFI_DEVICE_NAME -> {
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

    private fun maybeAutoConnect(devices: List<Protocol.PairedDevice>) {
        if (phonePlugged || autoConnectAttempted || devices.isEmpty()) return
        val mode = settings.autoConnectMode
        val targetMac = resolveAutoConnectMac(
            mode = mode,
            preferredMac = settings.preferredDeviceMac,
            lastMac = settings.lastConnectedMac,
            pairedMacs = devices.map { it.mac }
        ) ?: return
        val dev = devices.firstOrNull { it.mac.equals(targetMac, ignoreCase = true) }
        val targetName = dev?.name ?: targetMac
        autoConnectAttempted = true
        mainHandler.postDelayed({
            if (!phonePlugged && usbDongle.isConnected()) {
                FileLogger.i(TAG, "Auto-connecting (mode=$mode) to $targetName ($targetMac)")
                usbDongle.send(Protocol.buildConnectBtAddress(targetMac))
                updateState(State.DONGLE_CONNECTED, getString(R.string.state_connecting_to, targetName))
            }
        }, 500L)
    }

    private fun handleAudioCommand(pkt: Protocol.AudioPacket.Command) {
        val name = Protocol.audioCommandName(pkt.command)
        FileLogger.i(TAG, "AudioCommand: $name (${pkt.command}) decode=${pkt.decodeType} audioType=${pkt.audioType} vol=${pkt.volume}")
        when (pkt.command) {
            Protocol.AUDIO_CMD_PHONECALL_START -> {
                micGate.setCallActive(true)
                audioPlayer.onPhoneCallStart()
                if (settings.raiseOnCall) {
                    mainHandler.post {
                        try {
                            startActivity(
                                Intent(this, MainActivity::class.java).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                )
                            )
                            FileLogger.i(TAG, "Brought MainActivity to front for phone call")
                        } catch (t: Throwable) {
                            FileLogger.w(TAG, "raiseOnCall failed: ${t.message}")
                        }
                    }
                }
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
            Protocol.AUDIO_CMD_MEDIA_START -> {
                audioPlayer.reclaimFocus()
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
            .setSmallIcon(R.drawable.ic_stat_autokit)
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
