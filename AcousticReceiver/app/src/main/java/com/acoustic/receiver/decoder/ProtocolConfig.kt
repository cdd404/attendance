package com.acoustic.receiver.decoder

/**
 * Protocol specification constants for acoustic communication between laptop transmitter and Android receiver.
 * Must strictly match the Python transmitter's protocol.
 */
object ProtocolConfig {
    /** 16-bit alternating preamble used for frequency synchronization: "1010101010101010" */
    const val PREAMBLE = "1010101010101010"

    /** 8-bit synchronization word indicating start of packet header: 0xD3 = "11010011" */
    const val SYNC_WORD = "11010011"

    /** Version byte value expected in header */
    const val PROTOCOL_VERSION: Byte = 1

    /** Header size in bytes: Version (1) + Type (1) + Length (2) */
    const val HEADER_SIZE_BYTES = 4

    /** Header size in bits */
    const val HEADER_SIZE_BITS = HEADER_SIZE_BYTES * 8 // 32 bits

    /** CRC size in bytes (CRC-16 = 2 bytes) */
    const val CRC_SIZE_BYTES = 2

    /** CRC size in bits */
    const val CRC_SIZE_BITS = CRC_SIZE_BYTES * 8 // 16 bits

    /** Maximum supported payload size in bytes */
    const val MAX_PAYLOAD_BYTES = 256

    /** Minimal session nonce length in characters (6-character demo nonce) */
    const val NONCE_LENGTH_CHARS = 6

    /** Compact attendance data: UUID(16) + nonce(32) + expiry uint64(8). */
    const val ATTENDANCE_PAYLOAD_BYTES = 56

    /** CRC-16 CCITT configuration */
    const val CRC_POLY = 0x1021
    const val CRC_INIT = 0xFFFF
    const val CRC_FINAL_XOR = 0x0000

    // Message Types
    const val TYPE_TEXT: Byte = 1
    const val TYPE_ATTENDANCE: Byte = 2
}
