package com.acoustic.receiver.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class CRC16Test {

    @Test
    fun testKnownCRC() {
        val data = "HELLO".toByteArray(StandardCharsets.UTF_8)
        val crc = CRC16.compute(data)
        assertTrue("CRC must be positive 16-bit integer", crc in 0..0xFFFF)
        assertTrue(CRC16.validate(data, expectedCrc = crc))
    }

    @Test
    fun testCcittFalseStandardCheckValue() {
        val data = "123456789".toByteArray(StandardCharsets.US_ASCII)
        assertEquals("Python transmitter-compatible CRC-16/CCITT-FALSE check value", 0x29B1, CRC16.compute(data))
    }

    @Test
    fun testEmptyData() {
        val data = ByteArray(0)
        val crc = CRC16.compute(data)
        assertEquals("Empty data with init 0xFFFF and no final XOR gives 0xFFFF", 0xFFFF, crc)
    }

    @Test
    fun testSingleByte() {
        val data = byteArrayOf(0x41) // 'A'
        val crc = CRC16.compute(data)
        assertTrue(crc in 0..0xFFFF)
        assertTrue(CRC16.validate(data, expectedCrc = crc))
    }

    @Test
    fun testDataMismatch() {
        val data = "HELLO".toByteArray(StandardCharsets.UTF_8)
        val crc = CRC16.compute(data)

        val corruptedData = "JELLO".toByteArray(StandardCharsets.UTF_8)
        assertFalse("Corrupted data must fail CRC validation", CRC16.validate(corruptedData, expectedCrc = crc))
    }
}
