package com.toanbb.autokitopen

import com.toanbb.autokitopen.usb.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProtocolTest {

    @Test
    fun headerRoundTripAndTypeCheck() {
        val pkt = Protocol.encode(Protocol.MSG_COMMAND, byteArrayOf(1, 2, 3, 4))
        assertEquals(20, pkt.size)
        val hdr = Protocol.parseHeader(pkt)
        assertNotNull(hdr)
        assertEquals(4, hdr!!.length)
        assertEquals(Protocol.MSG_COMMAND, hdr.type)

        // Corrupt typeCheck
        val bad = pkt.copyOf()
        bad[12] = (bad[12].toInt() xor 0xFF).toByte()
        assertNull(Protocol.parseHeader(bad))

        // Corrupt magic
        val badMagic = pkt.copyOf()
        badMagic[0] = 0x00
        assertNull(Protocol.parseHeader(badMagic))
    }

    @Test
    fun openMessageByteLayout() {
        val pkt = Protocol.buildOpen(width = 1024, height = 600, fps = 30, format = 5, packetMax = 49152, iBoxVersion = 2, phoneWorkMode = 2)
        val hdr = Protocol.parseHeader(pkt)!!
        assertEquals(Protocol.MSG_OPEN, hdr.type)
        assertEquals(28, hdr.length)
        val buf = ByteBuffer.wrap(pkt, 16, 28).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1024, buf.int)
        assertEquals(600, buf.int)
        assertEquals(30, buf.int)
        assertEquals(5, buf.int)
        assertEquals(49152, buf.int)
        assertEquals(2, buf.int)
        assertEquals(2, buf.int)
    }

    @Test
    fun sendFileNumberByteLayout() {
        val pkt = Protocol.buildSendNumber(160, Protocol.FILE_DPI)
        val hdr = Protocol.parseHeader(pkt)!!
        assertEquals(Protocol.MSG_SEND_FILE, hdr.type)
        val buf = ByteBuffer.wrap(pkt, 16, hdr.length).order(ByteOrder.LITTLE_ENDIAN)
        val nameLen = buf.int
        val nameBytes = ByteArray(nameLen)
        buf.get(nameBytes)
        assertEquals(Protocol.FILE_DPI + "\u0000", String(nameBytes, Charsets.US_ASCII))
        val contentLen = buf.int
        assertEquals(4, contentLen)
        assertEquals(160, buf.int)
    }

    @Test
    fun micAudioPayloadHeader() {
        val pcm = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val pkt = Protocol.buildMicAudio(pcm)
        val hdr = Protocol.parseHeader(pkt)!!
        assertEquals(Protocol.MSG_AUDIO_DATA, hdr.type)
        assertEquals(16, hdr.length)
        val expectedPrefix = byteArrayOf(
            0x05, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x03, 0x00, 0x00, 0x00
        )
        assertArrayEquals(expectedPrefix, pkt.copyOfRange(16, 28))
        assertArrayEquals(pcm, pkt.copyOfRange(28, 32))
    }

    @Test
    fun parseAudioVariants() {
        // Command (13 bytes payload)
        val cmdPayload = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(5).putFloat(1.0f).putInt(2).put(Protocol.AUDIO_CMD_PHONECALL_START.toByte()).array()
        val cmd = Protocol.parseAudio(cmdPayload)
        assertTrue(cmd is Protocol.AudioPacket.Command)
        assertEquals(Protocol.AUDIO_CMD_PHONECALL_START, (cmd as Protocol.AudioPacket.Command).command)

        // Volume (16 bytes payload)
        val volPayload = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4).putFloat(0.5f).putInt(1).putFloat(0.25f).array()
        val vol = Protocol.parseAudio(volPayload)
        assertTrue(vol is Protocol.AudioPacket.Volume)
        assertEquals(0.25f, (vol as Protocol.AudioPacket.Volume).duration, 0.0001f)

        // PCM (>16 bytes)
        val pcmBytes = ByteArray(640) { it.toByte() }
        val pcmPayload = ByteBuffer.allocate(12 + pcmBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(5).putFloat(1.0f).putInt(2).put(pcmBytes).array()
        val pcm = Protocol.parseAudio(pcmPayload)
        assertTrue(pcm is Protocol.AudioPacket.Pcm)
        assertArrayEquals(pcmBytes, (pcm as Protocol.AudioPacket.Pcm).data)

        // Incoming call (14)
        val incomingPayload = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(5).putFloat(1.0f).putInt(2).put(Protocol.AUDIO_CMD_INCOMING_CALL.toByte()).array()
        val incoming = Protocol.parseAudio(incomingPayload)
        assertTrue(incoming is Protocol.AudioPacket.Command)
        assertEquals(14, (incoming as Protocol.AudioPacket.Command).command)
        assertEquals("AudioIncomingCall", Protocol.audioCommandName(Protocol.AUDIO_CMD_INCOMING_CALL))
    }

    @Test
    fun mediaAndCallCommandsEncodeCorrectly() {
        val playPause = Protocol.buildCommand(Protocol.CMD_PLAY_OR_PAUSE)
        val hdr = Protocol.parseHeader(playPause)!!
        assertEquals(Protocol.MSG_COMMAND, hdr.type)
        assertEquals(4, hdr.length)
        assertEquals(203, Protocol.parseCommand(playPause.copyOfRange(16, 20)))

        assertEquals(204, Protocol.parseCommand(Protocol.buildCommand(Protocol.CMD_NEXT).copyOfRange(16, 20)))
        assertEquals(205, Protocol.parseCommand(Protocol.buildCommand(Protocol.CMD_PREV).copyOfRange(16, 20)))
        assertEquals("playOrPause", Protocol.commandName(Protocol.CMD_PLAY_OR_PAUSE))
        assertEquals("next", Protocol.commandName(Protocol.CMD_NEXT))
        assertEquals("prev", Protocol.commandName(Protocol.CMD_PREV))
    }

    @Test
    fun parsePairedListAndConnectPacket() {
        val raw = "AA:BB:CC:DD:EE:FFiPhone 15 Pro\n11:22:33:44:55:66 Galaxy S24\n\u0000".toByteArray(Charsets.UTF_8)
        val list = Protocol.parsePairedList(raw)
        assertEquals(2, list.size)
        assertEquals("AA:BB:CC:DD:EE:FF", list[0].mac)
        assertEquals("iPhone 15 Pro", list[0].name)
        assertEquals("11:22:33:44:55:66", list[1].mac)
        assertEquals("Galaxy S24", list[1].name)

        val conn = Protocol.buildConnectBtAddress("AA:BB:CC:DD:EE:FF")
        val hdr = Protocol.parseHeader(conn)!!
        assertEquals(Protocol.MSG_AUTO_CONNECT_BY_BT_ADDR, hdr.type)
        assertEquals(17, hdr.length)
        assertEquals("AA:BB:CC:DD:EE:FF", String(conn.copyOfRange(16, 33), Charsets.US_ASCII))

        val forget = Protocol.buildForgetBtAddress("11:22:33:44:55:66")
        assertEquals(Protocol.MSG_FORGET_BT_ADDR, Protocol.parseHeader(forget)!!.type)
    }

    @Test
    fun boxSettingsEncodesMediaDelay() {
        val pkt = Protocol.buildBoxSettings(1024, 600, mediaDelay = 500, syncTimeEpochSec = 1L)
        val hdr = Protocol.parseHeader(pkt)!!
        assertEquals(Protocol.MSG_BOX_SETTINGS, hdr.type)
        val json = String(pkt.copyOfRange(16, 16 + hdr.length), Charsets.US_ASCII)
        assertTrue(json.contains("\"mediaDelay\":500"))
    }

    @Test
    fun bluetoothStateMessageNames() {
        assertEquals(0x23, Protocol.MSG_BT_CONNECT_START)
        assertEquals(0x24, Protocol.MSG_BT_CONNECTED)
        assertEquals(0x25, Protocol.MSG_BT_DISCONNECT)
        assertEquals(0x26, Protocol.MSG_BT_LISTEN)
        assertEquals("BluetoothConnectStart", Protocol.messageTypeName(Protocol.MSG_BT_CONNECT_START))
        assertEquals("BluetoothConnected", Protocol.messageTypeName(Protocol.MSG_BT_CONNECTED))
        assertEquals("BluetoothDisconnect", Protocol.messageTypeName(Protocol.MSG_BT_DISCONNECT))
        assertEquals("BluetoothListen", Protocol.messageTypeName(Protocol.MSG_BT_LISTEN))
    }
}
