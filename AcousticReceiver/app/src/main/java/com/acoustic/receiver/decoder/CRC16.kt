package com.acoustic.receiver.decoder

/**
 * Standard CRC-16-CCITT calculation.
 * Polynomial: 0x1021 (x^16 + x^12 + x^5 + 1)
 * Initial Value: 0xFFFF
 * Final XOR: 0x0000
 * Direct (non-reflected) implementation.
 */
object CRC16 {

    private val TABLE = IntArray(256) { i ->
        var crc = i shl 8
        for (j in 0 until 8) {
            crc = if ((crc and 0x8000) != 0) {
                ((crc shl 1) xor ProtocolConfig.CRC_POLY) and 0xFFFF
            } else {
                (crc shl 1) and 0xFFFF
            }
        }
        crc
    }

    /**
     * Computes the 16-bit CRC over [data] from [offset] for [length] bytes.
     * Returns an integer in range [0, 65535].
     */
    fun compute(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size,
        init: Int = ProtocolConfig.CRC_INIT,
        finalXor: Int = ProtocolConfig.CRC_FINAL_XOR
    ): Int {
        var crc = init and 0xFFFF
        val end = offset + length
        for (i in offset until end) {
            val byteVal = data[i].toInt() and 0xFF
            val tableIndex = ((crc ushr 8) xor byteVal) and 0xFF
            crc = (TABLE[tableIndex] xor ((crc shl 8) and 0xFFFF)) and 0xFFFF
        }
        return (crc xor finalXor) and 0xFFFF
    }

    /**
     * Validates that the calculated CRC of [data] matches [expectedCrc].
     */
    fun validate(data: ByteArray, offset: Int = 0, length: Int = data.size, expectedCrc: Int): Boolean {
        return compute(data, offset, length) == (expectedCrc and 0xFFFF)
    }
}
