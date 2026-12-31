package com.toanbb.autokitopen.usb

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.log.FileLogger
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class UsbDongle(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onSearching()
        fun onPermissionPending()
        fun onDongleConnected(deviceName: String)
        fun onMessage(header: Protocol.Header, payload: ByteArray)
        fun onSessionStopped(reason: String)
    }

    private data class OutPacket(val data: ByteArray, val isMic: Boolean)

    companion object {
        private const val TAG = "UsbDongle"
        private const val ACTION_USB_PERMISSION = "com.toanbb.autokitopen.USB_PERMISSION"
        private const val MAX_BULK_CHUNK = 16384 // Android 6.0 bulkTransfer limit
        private const val MAX_HEADER_ERRORS = 5
        private const val MAX_PAYLOAD_SIZE = 4 * 1024 * 1024
        private const val READ_TIMEOUT_MS = 250
        private const val WRITE_TIMEOUT_MS = 300
        private const val MAX_QUEUED_MIC = 10
        private const val HEARTBEAT_INTERVAL_MS = 2000L
        private const val PERMISSION_COOLDOWN_MS = 10_000L
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val usbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "UsbControl").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    private val receiverRegistered = AtomicBoolean(false)
    private val permissionRequested = AtomicBoolean(false)
    @Volatile
    private var lastPermissionRequestMs = 0L
    private val writeQueue = LinkedBlockingQueue<OutPacket>()
    private val queuedMicCount = AtomicInteger(0)
    private val droppedMicCount = AtomicInteger(0)

    @Volatile
    private var connection: UsbDeviceConnection? = null
    @Volatile
    private var claimedInterface: UsbInterface? = null
    @Volatile
    private var activeDevice: UsbDevice? = null
    @Volatile
    private var epIn: UsbEndpoint? = null
    @Volatile
    private var epOut: UsbEndpoint? = null

    private var readThread: Thread? = null
    private var writeThread: Thread? = null
    private var heartbeatThread: Thread? = null
    private var currentSettings: AudioSettings? = null
    private var sessionWidth = 800
    private var sessionHeight = 480

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val action = intent.action ?: return
            @Suppress("DEPRECATION")
            val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (action) {
                ACTION_USB_PERMISSION -> {
                    permissionRequested.set(false)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    FileLogger.i(TAG, "USB permission result: granted=$granted dev=${device?.deviceName}")
                    if (granted && device != null && isSupportedDevice(device)) {
                        usbExecutor.execute { openDevice(device) }
                    } else if (!granted) {
                        listener.onSearching()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (device != null && isSupportedDevice(device)) {
                        FileLogger.i(TAG, "USB attached: vid=0x${device.vendorId.toString(16)} pid=0x${device.productId.toString(16)}")
                        scanAndConnect()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null && (device.deviceId == activeDevice?.deviceId || isSupportedDevice(device))) {
                        permissionRequested.set(false)
                        FileLogger.w(TAG, "USB detached: ${device.deviceName}")
                        usbExecutor.execute {
                            stopSession(context.getString(R.string.reason_usb_detached))
                            mainHandler.postDelayed({ scanAndConnect() }, 1500L)
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun register() {
        if (!receiverRegistered.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(usbReceiver, filter)
        }
    }

    fun unregister() {
        permissionRequested.set(false)
        stopSession("Service stopped")
        if (receiverRegistered.compareAndSet(true, false)) {
            try {
                context.unregisterReceiver(usbReceiver)
            } catch (_: Throwable) {
            }
        }
    }

    fun configure(settings: AudioSettings, width: Int, height: Int) {
        currentSettings = settings
        sessionWidth = width
        sessionHeight = height
    }

    fun isConnected(): Boolean = running.get()

    fun getDroppedMicCount(): Int = droppedMicCount.get()

    fun scanAndConnect() {
        if (running.get()) return
        usbExecutor.execute {
            if (running.get()) return@execute
            val devices = try {
                usbManager.deviceList.values
            } catch (t: Throwable) {
                FileLogger.w(TAG, "usbManager.deviceList failed: ${t.message}")
                listener.onSearching()
                return@execute
            }
            val target = devices.firstOrNull { isSupportedDevice(it) }
            if (target == null) {
                listener.onSearching()
                return@execute
            }
            FileLogger.i(
                TAG,
                "Found dongle: ${target.deviceName} vid=0x${target.vendorId.toString(16)} pid=0x${target.productId.toString(16)}"
            )
            if (usbManager.hasPermission(target)) {
                openDevice(target)
            } else {
                val now = System.currentTimeMillis()
                if (permissionRequested.get() && now - lastPermissionRequestMs < PERMISSION_COOLDOWN_MS) {
                    return@execute
                }
                permissionRequested.set(true)
                lastPermissionRequestMs = now
                listener.onPermissionPending()
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
                usbManager.requestPermission(target, pi)
                FileLogger.i(TAG, "Requested USB permission for ${target.deviceName}")
            }
        }
    }

    private fun isSupportedDevice(device: UsbDevice): Boolean {
        if (device.vendorId != Protocol.USB_VENDOR_ID) return false
        return Protocol.USB_PRODUCT_IDS.contains(device.productId)
    }

    @Synchronized
    private fun openDevice(device: UsbDevice) {
        if (running.get()) return
        if (device.interfaceCount == 0) {
            FileLogger.e(TAG, "Dongle has 0 interfaces")
            return
        }
        val iface = device.getInterface(0)
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN && inEp == null) {
                    inEp = ep
                } else if (ep.direction == UsbConstants.USB_DIR_OUT && outEp == null) {
                    outEp = ep
                }
            }
        }
        if (inEp == null || outEp == null) {
            FileLogger.e(TAG, "Bulk endpoints not found (in=$inEp out=$outEp)")
            return
        }
        val conn = usbManager.openDevice(device)
        if (conn == null) {
            FileLogger.e(TAG, "usbManager.openDevice returned null")
            listener.onSearching()
            return
        }
        if (!conn.claimInterface(iface, true)) {
            FileLogger.e(TAG, "claimInterface(0, true) failed")
            conn.close()
            listener.onSearching()
            return
        }

        permissionRequested.set(false)
        connection = conn
        claimedInterface = iface
        activeDevice = device
        epIn = inEp
        epOut = outEp
        writeQueue.clear()
        queuedMicCount.set(0)
        droppedMicCount.set(0)
        running.set(true)

        FileLogger.i(
            TAG,
            "Opened dongle ${device.deviceName}, inEp=${inEp.address}(max=${inEp.maxPacketSize}), outEp=${outEp.address}(max=${outEp.maxPacketSize})"
        )

        startWriteThread()
        startReadThread()
        sendInitSequence()
        startHeartbeatThread()
        listener.onDongleConnected(device.deviceName)
    }

    private fun sendInitSequence() {
        val settings = currentSettings
        val (w, h) = settings?.resolveSize(sessionWidth, sessionHeight) ?: (sessionWidth to sessionHeight)
        val fps = settings?.fps ?: 30
        val use5g = (settings?.wifiBand ?: AudioSettings.WIFI_5G) == AudioSettings.WIFI_5G
        val useCarMic = (settings?.micType ?: AudioSettings.MIC_CAR) == AudioSettings.MIC_CAR

        val dpi = settings?.dpi ?: 160
        val night = settings?.isNightActive() ?: false
        val mediaDelay = settings?.mediaDelayMs ?: 300

        FileLogger.i(TAG, "Sending init sequence: ${w}x${h}@${fps} dpi=$dpi night=$night delay=$mediaDelay wifi=${if (use5g) "5G" else "2.4G"} mic=${if (useCarMic) "car" else "box"}")

        send(Protocol.buildSendNumber(dpi, Protocol.FILE_DPI))
        send(Protocol.buildOpen(width = w, height = h, fps = fps, format = 5, packetMax = 49152, iBoxVersion = 2, phoneWorkMode = 2))
        send(Protocol.buildSendBoolean(night, Protocol.FILE_NIGHT_MODE))
        send(Protocol.buildSendNumber(0, Protocol.FILE_HAND_DRIVE_MODE))
        send(Protocol.buildSendBoolean(true, Protocol.FILE_CHARGE_MODE))
        send(Protocol.buildSendBoolean(true, Protocol.FILE_ANDROID_WORK_MODE))
        send(Protocol.buildBoxSettings(width = w, height = h, mediaDelay = mediaDelay))
        send(Protocol.buildCommand(Protocol.CMD_WIFI_ENABLE))
        send(Protocol.buildCommand(if (use5g) Protocol.CMD_WIFI_5G else Protocol.CMD_WIFI_24G))
        send(Protocol.buildCommand(if (useCarMic) Protocol.CMD_MIC else Protocol.CMD_BOX_MIC))
        // Force audio over USB link instead of phone BT bypass
        send(Protocol.buildCommand(Protocol.CMD_AUDIO_TRANSFER_OFF))
    }

    fun send(packet: ByteArray, isMic: Boolean = false) {
        if (!running.get()) return
        if (isMic) {
            while (queuedMicCount.get() >= MAX_QUEUED_MIC) {
                val dropped = removeOldestMic()
                if (!dropped) break
            }
            queuedMicCount.incrementAndGet()
        }
        writeQueue.offer(OutPacket(packet, isMic))
    }

    private fun removeOldestMic(): Boolean {
        val it = writeQueue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (item.isMic) {
                if (writeQueue.remove(item)) {
                    queuedMicCount.decrementAndGet()
                    val d = droppedMicCount.incrementAndGet()
                    if (d % 20 == 1) {
                        FileLogger.w(TAG, "Dropped queued mic packet (total dropped=$d)")
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun startWriteThread() {
        writeThread = Thread({
            while (running.get()) {
                try {
                    val pkt = writeQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    if (pkt.isMic) queuedMicCount.decrementAndGet()
                    val conn = connection ?: break
                    val out = epOut ?: break
                    if (!writeAll(conn, out, pkt.data)) {
                        FileLogger.w(TAG, "bulkTransfer OUT failed (len=${pkt.data.size})")
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (t: Throwable) {
                    FileLogger.e(TAG, "Write thread error", t)
                }
            }
        }, "UsbWrite").apply {
            isDaemon = true
            start()
        }
    }

    private fun writeAll(conn: UsbDeviceConnection, ep: UsbEndpoint, data: ByteArray): Boolean {
        var offset = 0
        while (offset < data.size && running.get()) {
            val chunk = minOf(MAX_BULK_CHUNK, data.size - offset)
            val sent = conn.bulkTransfer(ep, data, offset, chunk, WRITE_TIMEOUT_MS)
            if (sent < 0) return false
            if (sent == 0) return false
            offset += sent
        }
        return true
    }

    private fun startReadThread() {
        readThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Throwable) {
            }
            val headerBuf = ByteArray(Protocol.HEADER_SIZE)
            var badHeaderCount = 0

            while (running.get()) {
                val conn = connection ?: break
                val inEp = epIn ?: break

                val got = conn.bulkTransfer(inEp, headerBuf, 0, Protocol.HEADER_SIZE, READ_TIMEOUT_MS)
                if (got < 0) {
                    if (!isDeviceStillAttached()) {
                        FileLogger.w(TAG, "Device disappeared during header read")
                        usbExecutor.execute { stopSession(context.getString(R.string.reason_usb_lost)) }
                        break
                    }
                    continue
                }
                if (got == 0) continue
                if (got < Protocol.HEADER_SIZE) {
                    var remOffset = got
                    var failed = false
                    while (remOffset < Protocol.HEADER_SIZE && running.get()) {
                        val n = conn.bulkTransfer(inEp, headerBuf, remOffset, Protocol.HEADER_SIZE - remOffset, READ_TIMEOUT_MS)
                        if (n <= 0) {
                            failed = true
                            break
                        }
                        remOffset += n
                    }
                    if (failed) {
                        badHeaderCount++
                        FileLogger.w(TAG, "Short header read ($remOffset/16): ${Protocol.toHex(headerBuf, remOffset)}")
                        if (badHeaderCount >= MAX_HEADER_ERRORS) {
                            restartSession("Header read errors")
                            break
                        }
                        continue
                    }
                }

                val header = Protocol.parseHeader(headerBuf)
                if (header == null) {
                    badHeaderCount++
                    FileLogger.w(TAG, "Invalid header (#$badHeaderCount): ${Protocol.toHex(headerBuf)}")
                    if (badHeaderCount >= MAX_HEADER_ERRORS) {
                        restartSession("Invalid header x$badHeaderCount")
                        break
                    }
                    continue
                }
                if (header.length > MAX_PAYLOAD_SIZE) {
                    badHeaderCount++
                    FileLogger.w(TAG, "Header payload too large: ${header.length} type=0x${header.type.toString(16)}")
                    if (badHeaderCount >= MAX_HEADER_ERRORS) {
                        restartSession("Payload too large")
                        break
                    }
                    continue
                }
                badHeaderCount = 0

                val payload = if (header.length == 0) {
                    ByteArray(0)
                } else {
                    readPayload(conn, inEp, header.length)
                }
                if (payload == null) {
                    if (!running.get()) break
                    FileLogger.w(TAG, "Failed reading payload len=${header.length} type=${Protocol.messageTypeName(header.type)}")
                    if (!isDeviceStillAttached()) {
                        usbExecutor.execute { stopSession(context.getString(R.string.reason_usb_lost)) }
                        break
                    }
                    continue
                }

                try {
                    listener.onMessage(header, payload)
                } catch (t: Throwable) {
                    FileLogger.e(TAG, "onMessage error for ${Protocol.messageTypeName(header.type)}", t)
                }
            }
        }, "UsbRead").apply {
            isDaemon = true
            start()
        }
    }

    private fun readPayload(conn: UsbDeviceConnection, ep: UsbEndpoint, length: Int): ByteArray? {
        val buf = ByteArray(length)
        var offset = 0
        var consecutiveTimeouts = 0
        while (offset < length && running.get()) {
            val chunk = minOf(MAX_BULK_CHUNK, length - offset)
            val n = conn.bulkTransfer(ep, buf, offset, chunk, READ_TIMEOUT_MS)
            if (n > 0) {
                offset += n
                consecutiveTimeouts = 0
            } else if (n < 0) {
                consecutiveTimeouts++
                if (consecutiveTimeouts >= 3 || !isDeviceStillAttached()) {
                    return null
                }
            } else {
                consecutiveTimeouts++
                if (consecutiveTimeouts >= 5) return null
            }
        }
        return if (offset == length) buf else null
    }

    private fun startHeartbeatThread() {
        heartbeatThread = Thread({
            val hb = Protocol.buildHeartBeat()
            while (running.get()) {
                try {
                    Thread.sleep(HEARTBEAT_INTERVAL_MS)
                    if (running.get()) send(hb)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "UsbHeartbeat").apply {
            isDaemon = true
            start()
        }
    }

    private fun isDeviceStillAttached(): Boolean {
        val dev = activeDevice ?: return false
        return usbManager.deviceList.values.any { it.deviceId == dev.deviceId }
    }

    private fun restartSession(reason: String) {
        FileLogger.w(TAG, "Restarting USB session: $reason")
        usbExecutor.execute {
            stopSession(reason)
            mainHandler.postDelayed({ scanAndConnect() }, 1000L)
        }
    }

    @Synchronized
    fun stopSession(reason: String) {
        permissionRequested.set(false)
        if (!running.getAndSet(false) && connection == null) return
        FileLogger.i(TAG, "Stopping USB session: $reason")
        val r = readThread
        val w = writeThread
        val h = heartbeatThread
        heartbeatThread = null
        writeThread = null
        readThread = null
        h?.interrupt()
        w?.interrupt()
        r?.interrupt()
        val cur = Thread.currentThread()
        try {
            if (r != null && cur !== r) r.join(450L)
        } catch (_: InterruptedException) {
            cur.interrupt()
        }
        try {
            if (w != null && cur !== w) w.join(450L)
        } catch (_: InterruptedException) {
            cur.interrupt()
        }
        writeQueue.clear()
        queuedMicCount.set(0)

        try {
            claimedInterface?.let { connection?.releaseInterface(it) }
        } catch (_: Throwable) {
        }
        try {
            connection?.close()
        } catch (_: Throwable) {
        }
        claimedInterface = null
        connection = null
        activeDevice = null
        epIn = null
        epOut = null
        listener.onSessionStopped(reason)
    }
}
