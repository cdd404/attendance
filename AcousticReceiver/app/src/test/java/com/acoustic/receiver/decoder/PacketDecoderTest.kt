package com.acoustic.receiver.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID

class PacketDecoderTest {

    private lateinit var decoder: PacketDecoder

    @Before
    fun setUp() {
        decoder = PacketDecoder()
    }

    private fun buildPacketBits(message: String, corruptBitIndex: Int = -1): List<Int> {
        val payloadBytes = message.toByteArray(StandardCharsets.UTF_8)
        val headerBytes = byteArrayOf(
            ProtocolConfig.PROTOCOL_VERSION,
            ProtocolConfig.TYPE_TEXT,
            ((payloadBytes.size ushr 8) and 0xFF).toByte(),
            (payloadBytes.size and 0xFF).toByte()
        )

        val headerAndPayload = ByteArray(headerBytes.size + payloadBytes.size)
        System.arraycopy(headerBytes, 0, headerAndPayload, 0, headerBytes.size)
        System.arraycopy(payloadBytes, 0, headerAndPayload, headerBytes.size, payloadBytes.size)

        val crc = CRC16.compute(headerAndPayload)
        val crcBytes = byteArrayOf(
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        )

        val bits = mutableListOf<Int>()
        bits.addAll(PacketDecoder.bytesToBits(headerBytes))
        bits.addAll(PacketDecoder.bytesToBits(payloadBytes))
        bits.addAll(PacketDecoder.bytesToBits(crcBytes))

        if (corruptBitIndex in bits.indices) {
            bits[corruptBitIndex] = bits[corruptBitIndex] xor 1
        }
        return bits
    }

    @Test
    fun testDecodeHello() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        val bits = buildPacketBits("HELLO")
        for (bit in bits) {
            decoder.receiveBit(bit)
        }

        assertNotNull("Result should not be null", result)
        assertTrue("Result should be Success", result is PacketDecoder.DecodeResult.Success)
        val success = result as PacketDecoder.DecodeResult.Success
        assertEquals("HELLO", success.message)
        assertEquals(5, success.header.payloadLength)
        assertEquals(ProtocolConfig.PROTOCOL_VERSION.toInt(), success.header.version)
    }

    @Test
    fun testPythonTransmitterHelloPacketVector() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        // Fixed wire vector from transmitter.py: header + UTF-8 payload + big-endian CRC.
        val packet = byteArrayOf(
            0x01, 0x01, 0x00, 0x05,
            0x48, 0x45, 0x4C, 0x4C, 0x4F,
            0xAF.toByte(), 0x59
        )
        PacketDecoder.bytesToBits(packet).forEach(decoder::receiveBit)

        val success = result as PacketDecoder.DecodeResult.Success
        assertEquals("HELLO", success.message)
        assertEquals(0xAF59, success.receivedCrc)
        assertEquals(success.receivedCrc, success.calculatedCrc)
    }

    @Test
    fun testDecodeAttendanceMessage() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        val message = "ATTENDANCE_PRESENT"
        val bits = buildPacketBits(message)
        for (bit in bits) {
            decoder.receiveBit(bit)
        }

        assertNotNull(result)
        assertTrue(result is PacketDecoder.DecodeResult.Success)
        val success = result as PacketDecoder.DecodeResult.Success
        assertEquals(message, success.message)
    }

    @Test
    fun testDecode10CharAlphanumericNonce() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        val nonce = "K9X2M7P4Q1"
        val payloadBytes = nonce.toByteArray(StandardCharsets.UTF_8)
        val headerBytes = byteArrayOf(
            ProtocolConfig.PROTOCOL_VERSION,
            ProtocolConfig.TYPE_ATTENDANCE,
            0,
            payloadBytes.size.toByte()
        )
        val headerAndPayload = headerBytes + payloadBytes
        val crc = CRC16.compute(headerAndPayload)
        val crcBytes = byteArrayOf(
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        )

        val bits = mutableListOf<Int>()
        bits.addAll(PacketDecoder.bytesToBits(headerBytes))
        bits.addAll(PacketDecoder.bytesToBits(payloadBytes))
        bits.addAll(PacketDecoder.bytesToBits(crcBytes))

        for (bit in bits) {
            decoder.receiveBit(bit)
        }

        assertNotNull(result)
        assertTrue(result is PacketDecoder.DecodeResult.Success)
        val success = result as PacketDecoder.DecodeResult.Success
        assertEquals(nonce, success.message)
        assertEquals(nonce, success.decodedNonce)
        assertEquals(10, success.header.payloadLength)
        assertEquals(ProtocolConfig.TYPE_ATTENDANCE.toInt(), success.header.type)
        assertEquals(success.calculatedCrc, success.receivedCrc)
    }

    @Test
    fun testCompactAttendancePayloadReconstructsOriginalJsonFields() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        val sessionId = "54fd4eb1-f779-4a4a-b2b5-96e956983608"
        val nonceBytes = ByteArray(32) { it.toByte() }
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
        val expiryMs = 1_800_000_120_000L
        val uuid = UUID.fromString(sessionId)
        val payload = ByteBuffer.allocate(ProtocolConfig.ATTENDANCE_PAYLOAD_BYTES)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .put(nonceBytes)
            .putLong(expiryMs)
            .array()

        val header = byteArrayOf(
            ProtocolConfig.PROTOCOL_VERSION,
            ProtocolConfig.TYPE_ATTENDANCE,
            0,
            ProtocolConfig.ATTENDANCE_PAYLOAD_BYTES.toByte()
        )
        val headerAndPayload = header + payload
        val crc = CRC16.compute(headerAndPayload)
        val packet = headerAndPayload + byteArrayOf((crc ushr 8).toByte(), crc.toByte())
        PacketDecoder.bytesToBits(packet).forEach(decoder::receiveBit)

        val success = result as PacketDecoder.DecodeResult.Success
        assertTrue(success.message.contains("\"session_id\":\"$sessionId\""))
        assertTrue(success.message.contains("\"nonce\":\"$nonce\""))
        assertTrue(success.message.contains("\"expires_at_ms\":$expiryMs"))
        assertEquals(56, success.header.payloadLength)
        assertEquals(success.calculatedCrc, success.receivedCrc)
    }

    @Test
    fun testCRCMismatchRejection() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        // Corrupt bit 35 (inside payload)
        val bits = buildPacketBits("HELLO", corruptBitIndex = 35)
        for (bit in bits) {
            decoder.receiveBit(bit)
        }

        assertNotNull(result)
        assertTrue("Corrupted packet must result in Failure", result is PacketDecoder.DecodeResult.Failure)
        val failure = result as PacketDecoder.DecodeResult.Failure
        assertTrue(failure.reason.contains("CRC mismatch"))
        assertEquals(PacketDecoder.PacketHeader(version = 1, type = 1, payloadLength = 5), failure.header)
    }

    @Test
    fun testInvalidVersionRejection() {
        var result: PacketDecoder.DecodeResult? = null
        decoder.onDecodeResult = { result = it }

        // Feed header with invalid version 99
        val headerBytes = byteArrayOf(99, 1, 0, 5)
        val bits = PacketDecoder.bytesToBits(headerBytes)
        for (bit in bits) {
            decoder.receiveBit(bit)
        }

        assertNotNull(result)
        assertTrue(result is PacketDecoder.DecodeResult.Failure)
        val failure = result as PacketDecoder.DecodeResult.Failure
        assertTrue(failure.reason.contains("Unsupported protocol version"))
    }
}
