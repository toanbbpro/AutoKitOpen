package com.toanbb.autokitopen.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

object Protocol {
    const val MAGIC: Int = 0x55AA55AA.toInt()
    const val HEADER_SIZE: Int = 16

    const val USB_VENDOR_ID: Int = 0x1314
    val USB_PRODUCT_IDS: IntArray = intArrayOf(0x1520, 0x1521)

    // Message types
    const val MSG_OPEN = 0x01
    const val MSG_PLUGGED = 0x02
    const val MSG_PHASE = 0x03
    const val MSG_UNPLUGGED = 0x04
    const val MSG_TOUCH = 0x05
    const val MSG_VIDEO_DATA = 0x06
    const val MSG_AUDIO_DATA = 0x07
    const val MSG_COMMAND = 0x08
    const val MSG_LOGO_TYPE = 0x09
    const val MSG_BT_ADDRESS = 0x0A
    const val MSG_BT_PIN = 0x0C
    const val MSG_BT_DEVICE_NAME = 0x0D
    const val MSG_WIFI_DEVICE_NAME = 0x0E
    const val MSG_DISCONNECT_PHONE = 0x0F
    const val MSG_AUTO_CONNECT_BY_BT_ADDR = 0x11
    const val MSG_BT_PAIRED_LIST = 0x12
    const val MSG_MANUFACTURER_INFO = 0x14
    const val MSG_CLOSE_DONGLE = 0x15
    const val MSG_MULTI_TOUCH = 0x17
    const val MSG_HICAR_LINK = 0x18
    const val MSG_BOX_SETTINGS = 0x19
    const val MSG_FORGET_BT_ADDR = 0x22
    const val MSG_BT_CONNECT_START = 0x23
    const val MSG_BT_CONNECTED = 0x24
    const val MSG_BT_DISCONNECT = 0x25
    const val MSG_BT_LISTEN = 0x26
    const val MSG_MEDIA_DATA = 0x2A
    const val MSG_SEND_FILE = 0x99
    const val MSG_HEARTBEAT = 0xAA
    const val MSG_SOFTWARE_VERSION = 0xCC

    // Commands (MSG_COMMAND payload u32)
    const val CMD_INVALID = 0
    const val CMD_START_RECORD_AUDIO = 1
    const val CMD_STOP_RECORD_AUDIO = 2
    const val CMD_REQUEST_HOST_UI = 3
    const val CMD_SIRI = 5
    const val CMD_MIC = 7
    const val CMD_FRAME = 12
    const val CMD_BOX_MIC = 15
    const val CMD_ENABLE_NIGHT_MODE = 16
    const val CMD_DISABLE_NIGHT_MODE = 17
    const val CMD_AUDIO_TRANSFER_ON = 22
    const val CMD_AUDIO_TRANSFER_OFF = 23
    const val CMD_WIFI_24G = 24
    const val CMD_WIFI_5G = 25
    const val CMD_HOME = 200
    const val CMD_PLAY_OR_PAUSE = 203
    const val CMD_NEXT = 204
    const val CMD_PREV = 205
    const val CMD_ACCEPT_PHONE = 300
    const val CMD_REJECT_PHONE = 301
    const val CMD_WIFI_ENABLE = 1000
    const val CMD_AUTO_CONNECT_ENABLE = 1001
    const val CMD_WIFI_CONNECT = 1002
    const val CMD_SCANNING_DEVICE = 1003
    const val CMD_DEVICE_FOUND = 1004
    const val CMD_DEVICE_NOT_FOUND = 1005
    const val CMD_CONNECT_DEVICE_FAILED = 1006
    const val CMD_BT_CONNECTED = 1007
    const val CMD_BT_DISCONNECTED = 1008
    const val CMD_WIFI_CONNECTED = 1009
    const val CMD_WIFI_DISCONNECTED = 1010
    const val CMD_BT_PAIR_START = 1011
    const val CMD_WIFI_PAIR = 1012

    // Touch actions
    const val TOUCH_DOWN = 14
    const val TOUCH_MOVE = 15
    const val TOUCH_UP = 16

    // Phone types
    const val PHONE_ANDROID_MIRROR = 1
    const val PHONE_CARPLAY = 3
    const val PHONE_IPHONE_MIRROR = 4
    const val PHONE_ANDROID_AUTO = 5
    const val PHONE_HICAR = 6

    // SendFile paths (do NOT write /etc/box_name)
    const val FILE_DPI = "/tmp/screen_dpi"
    const val FILE_NIGHT_MODE = "/tmp/night_mode"
    const val FILE_HAND_DRIVE_MODE = "/tmp/hand_drive_mode"
    const val FILE_CHARGE_MODE = "/tmp/charge_mode"
    const val FILE_ANDROID_WORK_MODE = "/etc/android_work_mode"

    // AudioCommand values (1-byte payload after 12-byte audio header)
    const val AUDIO_CMD_OUTPUT_START = 1
    const val AUDIO_CMD_OUTPUT_STOP = 2
    const val AUDIO_CMD_INPUT_CONFIG = 3
    const val AUDIO_CMD_PHONECALL_START = 4
    const val AUDIO_CMD_PHONECALL_STOP = 5
    const val AUDIO_CMD_NAVI_START = 6
    const val AUDIO_CMD_NAVI_STOP = 7
    const val AUDIO_CMD_SIRI_START = 8
    const val AUDIO_CMD_SIRI_STOP = 9
    const val AUDIO_CMD_MEDIA_START = 10
    const val AUDIO_CMD_MEDIA_STOP = 11
    const val AUDIO_CMD_ALERT_START = 12
    const val AUDIO_CMD_ALERT_STOP = 13
    const val AUDIO_CMD_INCOMING_CALL = 14

    data class Header(val length: Int, val type: Int)

    data class AudioFormat(val sampleRate: Int, val channels: Int)

    data class VideoHeader(
        val width: Int,
        val height: Int,
        val flags: Int,
        val length: Int,
        val unknown: Int
    )

    data class PluggedInfo(val phoneType: Int, val wifi: Int?)

    data class PairedDevice(val mac: String, val name: String)

    sealed class AudioPacket {
        abstract val decodeType: Int
        abstract val volume: Float
        abstract val audioType: Int

        data class Command(
            override val decodeType: Int,
            override val volume: Float,
            override val audioType: Int,
            val command: Int
        ) : AudioPacket()

        data class Volume(
            override val decodeType: Int,
            override val volume: Float,
            override val audioType: Int,
            val duration: Float
        ) : AudioPacket()

        data class Pcm(
            override val decodeType: Int,
            override val volume: Float,
            override val audioType: Int,
            val data: ByteArray
        ) : AudioPacket() {
            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is Pcm) return false
                return decodeType == other.decodeType &&
                    volume == other.volume &&
                    audioType == other.audioType &&
                    data.contentEquals(other.data)
            }

            override fun hashCode(): Int {
                var result = decodeType
                result = 31 * result + volume.hashCode()
                result = 31 * result + audioType
                result = 31 * result + data.contentHashCode()
                return result
            }
        }
    }

    fun decodeFormat(decodeType: Int): AudioFormat = when (decodeType) {
        1, 2 -> AudioFormat(44100, 2)
        3 -> AudioFormat(8000, 1)
        4 -> AudioFormat(48000, 2)
        5 -> AudioFormat(16000, 1)
        6 -> AudioFormat(24000, 1)
        7 -> AudioFormat(16000, 2)
        else -> AudioFormat(48000, 2)
    }

    fun isVoiceDecodeType(decodeType: Int): Boolean =
        decodeType == 3 || decodeType == 5 || decodeType == 6 || decodeType == 7

    fun commandName(cmd: Int): String = when (cmd) {
        CMD_INVALID -> "invalid"
        CMD_START_RECORD_AUDIO -> "startRecordAudio"
        CMD_STOP_RECORD_AUDIO -> "stopRecordAudio"
        CMD_REQUEST_HOST_UI -> "requestHostUI"
        CMD_SIRI -> "siri"
        CMD_MIC -> "mic"
        CMD_FRAME -> "frame"
        CMD_BOX_MIC -> "boxMic"
        CMD_ENABLE_NIGHT_MODE -> "enableNightMode"
        CMD_DISABLE_NIGHT_MODE -> "disableNightMode"
        CMD_AUDIO_TRANSFER_ON -> "audioTransferOn"
        CMD_AUDIO_TRANSFER_OFF -> "audioTransferOff"
        CMD_WIFI_24G -> "wifi24g"
        CMD_WIFI_5G -> "wifi5g"
        CMD_HOME -> "home"
        CMD_PLAY_OR_PAUSE -> "playOrPause"
        CMD_NEXT -> "next"
        CMD_PREV -> "prev"
        CMD_ACCEPT_PHONE -> "acceptPhone"
        CMD_REJECT_PHONE -> "rejectPhone"
        CMD_WIFI_ENABLE -> "wifiEnable"
        CMD_AUTO_CONNECT_ENABLE -> "autoConnectEnable"
        CMD_WIFI_CONNECT -> "wifiConnect"
        CMD_SCANNING_DEVICE -> "scanningDevice"
        CMD_DEVICE_FOUND -> "deviceFound"
        CMD_DEVICE_NOT_FOUND -> "deviceNotFound"
        CMD_CONNECT_DEVICE_FAILED -> "connectDeviceFailed"
        CMD_BT_CONNECTED -> "btConnected"
        CMD_BT_DISCONNECTED -> "btDisconnected"
        CMD_WIFI_CONNECTED -> "wifiConnected"
        CMD_WIFI_DISCONNECTED -> "wifiDisconnected"
        CMD_BT_PAIR_START -> "btPairStart"
        CMD_WIFI_PAIR -> "wifiPair"
        else -> "cmd($cmd)"
    }

    fun audioCommandName(cmd: Int): String = when (cmd) {
        AUDIO_CMD_OUTPUT_START -> "AudioOutputStart"
        AUDIO_CMD_OUTPUT_STOP -> "AudioOutputStop"
        AUDIO_CMD_INPUT_CONFIG -> "AudioInputConfig"
        AUDIO_CMD_PHONECALL_START -> "AudioPhonecallStart"
        AUDIO_CMD_PHONECALL_STOP -> "AudioPhonecallStop"
        AUDIO_CMD_NAVI_START -> "AudioNaviStart"
        AUDIO_CMD_NAVI_STOP -> "AudioNaviStop"
        AUDIO_CMD_SIRI_START -> "AudioSiriStart"
        AUDIO_CMD_SIRI_STOP -> "AudioSiriStop"
        AUDIO_CMD_MEDIA_START -> "AudioMediaStart"
        AUDIO_CMD_MEDIA_STOP -> "AudioMediaStop"
        AUDIO_CMD_ALERT_START -> "AudioAlertStart"
        AUDIO_CMD_ALERT_STOP -> "AudioAlertStop"
        AUDIO_CMD_INCOMING_CALL -> "AudioIncomingCall"
        else -> "AudioCmd($cmd)"
    }

    fun phoneTypeName(phoneType: Int): String = when (phoneType) {
        PHONE_ANDROID_MIRROR -> "AndroidMirror"
        PHONE_CARPLAY -> "CarPlay"
        PHONE_IPHONE_MIRROR -> "iPhoneMirror"
        PHONE_ANDROID_AUTO -> "AndroidAuto"
        PHONE_HICAR -> "HiCar"
        else -> "Unknown($phoneType)"
    }

    fun messageTypeName(type: Int): String = when (type) {
        MSG_OPEN -> "Open"
        MSG_PLUGGED -> "Plugged"
        MSG_PHASE -> "Phase"
        MSG_UNPLUGGED -> "Unplugged"
        MSG_TOUCH -> "Touch"
        MSG_VIDEO_DATA -> "VideoData"
        MSG_AUDIO_DATA -> "AudioData"
        MSG_COMMAND -> "Command"
        MSG_LOGO_TYPE -> "LogoType"
        MSG_BT_ADDRESS -> "BluetoothAddress"
        MSG_BT_PIN -> "BluetoothPIN"
        MSG_BT_DEVICE_NAME -> "BluetoothDeviceName"
        MSG_WIFI_DEVICE_NAME -> "WifiDeviceName"
        MSG_DISCONNECT_PHONE -> "DisconnectPhone"
        MSG_AUTO_CONNECT_BY_BT_ADDR -> "AutoConnectByBtAddr"
        MSG_BT_PAIRED_LIST -> "BluetoothPairedList"
        MSG_MANUFACTURER_INFO -> "ManufacturerInfo"
        MSG_CLOSE_DONGLE -> "CloseDongle"
        MSG_MULTI_TOUCH -> "MultiTouch"
        MSG_HICAR_LINK -> "HiCarLink"
        MSG_BOX_SETTINGS -> "BoxSettings"
        MSG_FORGET_BT_ADDR -> "ForgetBtAddr"
        MSG_BT_CONNECT_START -> "BluetoothConnectStart"
        MSG_BT_CONNECTED -> "BluetoothConnected"
        MSG_BT_DISCONNECT -> "BluetoothDisconnect"
        MSG_BT_LISTEN -> "BluetoothListen"
        MSG_MEDIA_DATA -> "MediaData"
        MSG_SEND_FILE -> "SendFile"
        MSG_HEARTBEAT -> "HeartBeat"
        MSG_SOFTWARE_VERSION -> "SoftwareVersion"
        else -> "Msg(0x${type.toString(16)})"
    }

    fun encode(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC)
        buf.putInt(payload.size)
        buf.putInt(type)
        buf.putInt(type xor -1)
        if (payload.isNotEmpty()) {
            buf.put(payload)
        }
        return buf.array()
    }

    fun parseHeader(data: ByteArray): Header? {
        if (data.size < HEADER_SIZE) return null
        val buf = ByteBuffer.wrap(data, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        if (magic != MAGIC) return null
        val length = buf.int
        val type = buf.int
        val check = buf.int
        if (check != (type xor -1)) return null
        if (length < 0) return null
        return Header(length, type)
    }

    fun buildOpen(
        width: Int,
        height: Int,
        fps: Int = 30,
        format: Int = 5,
        packetMax: Int = 49152,
        iBoxVersion: Int = 2,
        phoneWorkMode: Int = 2
    ): ByteArray {
        val payload = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(width)
            .putInt(height)
            .putInt(fps)
            .putInt(format)
            .putInt(packetMax)
            .putInt(iBoxVersion)
            .putInt(phoneWorkMode)
            .array()
        return encode(MSG_OPEN, payload)
    }

    fun buildSendFile(fileName: String, content: ByteArray): ByteArray {
        val nameBytes = (fileName + "\u0000").toByteArray(StandardCharsets.US_ASCII)
        val payload = ByteBuffer.allocate(4 + nameBytes.size + 4 + content.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(nameBytes.size)
            .put(nameBytes)
            .putInt(content.size)
            .put(content)
            .array()
        return encode(MSG_SEND_FILE, payload)
    }

    fun buildSendNumber(value: Int, fileName: String): ByteArray {
        val content = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        return buildSendFile(fileName, content)
    }

    fun buildSendBoolean(value: Boolean, fileName: String): ByteArray =
        buildSendNumber(if (value) 1 else 0, fileName)

    fun buildSendString(value: String, fileName: String): ByteArray =
        buildSendFile(fileName, value.toByteArray(StandardCharsets.US_ASCII))

    fun buildBoxSettings(
        width: Int,
        height: Int,
        mediaDelay: Int = 300,
        syncTimeEpochSec: Long = System.currentTimeMillis() / 1000L
    ): ByteArray {
        val json = """{"mediaDelay":$mediaDelay,"syncTime":$syncTimeEpochSec,"androidAutoSizeW":$width,"androidAutoSizeH":$height}"""
        return encode(MSG_BOX_SETTINGS, json.toByteArray(StandardCharsets.US_ASCII))
    }

    fun buildCommand(command: Int): ByteArray {
        val payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(command).array()
        return encode(MSG_COMMAND, payload)
    }

    fun buildTouch(action: Int, xNorm: Int, yNorm: Int, flags: Int = 0): ByteArray {
        val clampedX = xNorm.coerceIn(0, 10000)
        val clampedY = yNorm.coerceIn(0, 10000)
        val payload = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(action)
            .putInt(clampedX)
            .putInt(clampedY)
            .putInt(flags)
            .array()
        return encode(MSG_TOUCH, payload)
    }

    fun buildHeartBeat(): ByteArray = encode(MSG_HEARTBEAT)

    fun buildConnectBtAddress(mac: String): ByteArray =
        encode(MSG_AUTO_CONNECT_BY_BT_ADDR, mac.trim().toByteArray(StandardCharsets.US_ASCII))

    fun buildForgetBtAddress(mac: String): ByteArray =
        encode(MSG_FORGET_BT_ADDR, mac.trim().toByteArray(StandardCharsets.US_ASCII))

    private val MAC_LINE_REGEX = Regex("^([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})\\s*(.*)$")

    fun parsePairedList(payload: ByteArray): List<PairedDevice> {
        if (payload.size < 17) return emptyList()
        val raw = String(payload, StandardCharsets.UTF_8).replace("\u0000", "")
        val result = ArrayList<PairedDevice>()
        val seen = HashSet<String>()
        for (rawLine in raw.split('\n', '\r')) {
            val line = rawLine.trim()
            if (line.length < 17) continue
            val m = MAC_LINE_REGEX.matchEntire(line) ?: continue
            val mac = m.groupValues[1].uppercase()
            if (!seen.add(mac)) continue
            val name = m.groupValues[2].trim().ifEmpty { mac }
            result.add(PairedDevice(mac, name))
        }
        return result
    }

    fun buildMicAudio(pcmBytes: ByteArray, offset: Int = 0, length: Int = pcmBytes.size): ByteArray {
        val payload = ByteBuffer.allocate(12 + length).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(5)       // decodeType: 16kHz mono s16le
            .putFloat(0.0f)  // volume
            .putInt(3)       // audioType: mic
            .put(pcmBytes, offset, length)
            .array()
        return encode(MSG_AUDIO_DATA, payload)
    }

    fun parsePlugged(payload: ByteArray): PluggedInfo? {
        if (payload.size < 4) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val phoneType = buf.int
        val wifi = if (payload.size >= 8) buf.int else null
        return PluggedInfo(phoneType, wifi)
    }

    fun parseCommand(payload: ByteArray): Int? {
        if (payload.size < 4) return null
        return ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).int
    }

    fun parseVideoHeader(payload: ByteArray): VideoHeader? {
        if (payload.size < 20) return null
        val buf = ByteBuffer.wrap(payload, 0, 20).order(ByteOrder.LITTLE_ENDIAN)
        return VideoHeader(
            width = buf.int,
            height = buf.int,
            flags = buf.int,
            length = buf.int,
            unknown = buf.int
        )
    }

    fun parseAudio(payload: ByteArray): AudioPacket? {
        if (payload.size < 12) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val decodeType = buf.int
        val volume = buf.float
        val audioType = buf.int
        val remaining = payload.size - 12
        return when (remaining) {
            1 -> AudioPacket.Command(decodeType, volume, audioType, payload[12].toInt())
            4 -> AudioPacket.Volume(decodeType, volume, audioType, buf.float)
            0 -> AudioPacket.Pcm(decodeType, volume, audioType, ByteArray(0))
            else -> AudioPacket.Pcm(
                decodeType,
                volume,
                audioType,
                payload.copyOfRange(12, payload.size)
            )
        }
    }

    fun toHex(bytes: ByteArray, maxLen: Int = bytes.size): String {
        val len = minOf(bytes.size, maxLen)
        val sb = StringBuilder(len * 3)
        for (i in 0 until len) {
            if (i > 0) sb.append(' ')
            sb.append(String.format("%02x", bytes[i].toInt() and 0xFF))
        }
        return sb.toString()
    }
}
