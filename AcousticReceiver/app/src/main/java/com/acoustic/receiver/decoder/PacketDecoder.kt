package com.acoustic.receiver.decoder

import java.nio.charset.StandardCharsets
import java.math.BigInteger
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Decodes acoustic packet bitstreams into structured messages.
 * Validates header structure, payload boundaries, and CRC-16 checksums.
 */
class PacketDecoder {

    data class PacketHeader(
        val version: Int,
        val type: Int,
        val payloadLength: Int
    )

    sealed class DecodeResult {
        data class Success(
            val message: String,
            val header: PacketHeader,
            val payloadBytes: ByteArray,
            val totalBits: Int,
            val calculatedCrc: Int,
            val receivedCrc: Int,
            val timestamp: Long = System.currentTimeMillis()
        ) : DecodeResult() {
            val formattedTime: String
                get() = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(timestamp))

            /**
             * Returns the 6-character demo nonce (or custom session nonce) if present in this packet.
             */
            val decodedNonce: String?
                get() {
                    val trimmed = message.trim()
                    return if ((trimmed.length == ProtocolConfig.NONCE_LENGTH_CHARS || trimmed.length in 6..128) &&
                        trimmed.matches(Regex("^[A-Za-z0-9_-]+$"))
                    ) {
                        trimmed
                    } else null
                }

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (javaClass != other?.javaClass) return false
                other as Success
                return message == other.message &&
                        header == other.header &&
                        totalBits == other.totalBits &&
                        calculatedCrc == other.calculatedCrc
            }

            override fun hashCode(): Int {
                return message.hashCode()
            }
        }

        data class Failure(
            val reason: String,
            val bitsReceived: Int = 0,
            val timestamp: Long = System.currentTimeMillis(),
            val header: PacketHeader? = null
        ) : DecodeResult()
    }

    var onDecodeResult: ((DecodeResult) -> Unit)? = null
    var onHeaderParsed: ((PacketHeader, ByteArray) -> Unit)? = null

    private val bitBuffer = mutableListOf<Int>()
    private var parsedHeader: PacketHeader? = null
    private var expectedTotalBits: Int = 0

    @Synchronized
    fun reset() {
        bitBuffer.clear()
        parsedHeader = null
        expectedTotalBits = 0
    }

    /**
     * Ingests a single bit (0 or 1) received after synchronization.
     */
    @Synchronized
    fun receiveBit(bit: Int) {
        bitBuffer.add(bit and 1)

        // Try to parse header once 32 bits have arrived
        if (parsedHeader == null && bitBuffer.size >= ProtocolConfig.HEADER_SIZE_BITS) {
            val headerBytes = bitsToBytes(bitBuffer.subList(0, ProtocolConfig.HEADER_SIZE_BITS))
            val version = headerBytes[0].toInt() and 0xFF
            val type = headerBytes[1].toInt() and 0xFF
            val length = ((headerBytes[2].toInt() and 0xFF) shl 8) or (headerBytes[3].toInt() and 0xFF)
            val header = PacketHeader(version, type, length)
            onHeaderParsed?.invoke(header, headerBytes.copyOf())

            if (version != ProtocolConfig.PROTOCOL_VERSION.toInt()) {
                val failure = DecodeResult.Failure("Unsupported protocol version: $version", bitBuffer.size, header = header)
                onDecodeResult?.invoke(failure)
                reset()
                return
            }

            if (length < 0 || length > ProtocolConfig.MAX_PAYLOAD_BYTES) {
                val failure = DecodeResult.Failure("Payload length out of bounds: $length bytes", bitBuffer.size, header = header)
                onDecodeResult?.invoke(failure)
                reset()
                return
            }

            parsedHeader = header
            expectedTotalBits = ProtocolConfig.HEADER_SIZE_BITS + (length * 8) + ProtocolConfig.CRC_SIZE_BITS
        }

        // Check if all expected packet bits have arrived
        if (expectedTotalBits > 0 && bitBuffer.size >= expectedTotalBits) {
            processCompletePacket()
        }
    }

    private fun processCompletePacket() {
        val header = parsedHeader ?: return
        val totalBits = expectedTotalBits

        val allBytes = bitsToBytes(bitBuffer.subList(0, totalBits))

        // Total bytes = header (4) + payload (length) + CRC (2)
        val expectedBytes = ProtocolConfig.HEADER_SIZE_BYTES + header.payloadLength + ProtocolConfig.CRC_SIZE_BYTES
        if (allBytes.size < expectedBytes) {
            val failure = DecodeResult.Failure("Insufficient bytes extracted: ${allBytes.size} < $expectedBytes", totalBits)
            onDecodeResult?.invoke(failure)
            reset()
            return
        }

        val headerAndPayloadLength = ProtocolConfig.HEADER_SIZE_BYTES + header.payloadLength
        val payloadBytes = ByteArray(header.payloadLength)
        System.arraycopy(allBytes, ProtocolConfig.HEADER_SIZE_BYTES, payloadBytes, 0, header.payloadLength)

        // Extract received CRC (big-endian uint16)
        val crcHigh = allBytes[headerAndPayloadLength].toInt() and 0xFF
        val crcLow = allBytes[headerAndPayloadLength + 1].toInt() and 0xFF
        val receivedCrc = (crcHigh shl 8) or crcLow

        // Calculate expected CRC over (Header + Payload)
        val calculatedCrc = CRC16.compute(allBytes, 0, headerAndPayloadLength)

        if (calculatedCrc != receivedCrc) {
            val failure = DecodeResult.Failure(
                "CRC mismatch! Received: 0x${receivedCrc.toString(16).uppercase().padStart(4, '0')}, " +
                        "Calculated: 0x${calculatedCrc.toString(16).uppercase().padStart(4, '0')}",
                totalBits,
                header = header
            )
            onDecodeResult?.invoke(failure)
        } else {
            // CRC validation passed. Attendance uses a compact binary payload;
            // expose the same JSON fields expected by the rest of the app.
            val message = decodeMessage(header, payloadBytes)
            val success = DecodeResult.Success(
                message = message,
                header = header,
                payloadBytes = payloadBytes,
                totalBits = totalBits,
                calculatedCrc = calculatedCrc,
                receivedCrc = receivedCrc
            )
            onDecodeResult?.invoke(success)
        }

        reset()
    }

    private fun decodeMessage(header: PacketHeader, payload: ByteArray): String {
        if (header.type != ProtocolConfig.TYPE_ATTENDANCE.toInt() ||
            payload.size != ProtocolConfig.ATTENDANCE_PAYLOAD_BYTES
        ) {
            return String(payload, StandardCharsets.UTF_8)
        }

        val uuidBuffer = ByteBuffer.wrap(payload, 0, 16)
        val sessionId = UUID(uuidBuffer.long, uuidBuffer.long).toString()
        val nonceBytes = payload.copyOfRange(16, 48)
        val nonce = encodeUrlSafeBase64(nonceBytes)
        val expiry = BigInteger(1, payload.copyOfRange(48, 56))

        return "{\"session_id\":\"$sessionId\",\"nonce\":\"$nonce\",\"expires_at_ms\":$expiry}"
    }

    private fun encodeUrlSafeBase64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val output = StringBuilder((bytes.size * 4 + 2) / 3)
        var index = 0
        while (index + 3 <= bytes.size) {
            val value = ((bytes[index].toInt() and 0xFF) shl 16) or
                ((bytes[index + 1].toInt() and 0xFF) shl 8) or
                (bytes[index + 2].toInt() and 0xFF)
            output.append(alphabet[(value ushr 18) and 0x3F])
            output.append(alphabet[(value ushr 12) and 0x3F])
            output.append(alphabet[(value ushr 6) and 0x3F])
            output.append(alphabet[value and 0x3F])
            index += 3
        }
        val remaining = bytes.size - index
        if (remaining == 1) {
            val value = (bytes[index].toInt() and 0xFF) shl 16
            output.append(alphabet[(value ushr 18) and 0x3F])
            output.append(alphabet[(value ushr 12) and 0x3F])
        } else if (remaining == 2) {
            val value = ((bytes[index].toInt() and 0xFF) shl 16) or
                ((bytes[index + 1].toInt() and 0xFF) shl 8)
            output.append(alphabet[(value ushr 18) and 0x3F])
            output.append(alphabet[(value ushr 12) and 0x3F])
            output.append(alphabet[(value ushr 6) and 0x3F])
        }
        return output.toString()
    }

    companion object {
        /**
         * Converts a list of bits (MSB first) into a ByteArray.
         */
        fun bitsToBytes(bits: List<Int>): ByteArray {
            val byteCount = bits.size / 8
            val bytes = ByteArray(byteCount)
            for (i in 0 until byteCount) {
                var byteVal = 0
                for (b in 0 until 8) {
                    byteVal = (byteVal shl 1) or (bits[i * 8 + b] and 1)
                }
                bytes[i] = byteVal.toByte()
            }
            return bytes
        }

        /**
         * Converts a ByteArray into a list of bits (MSB first).
         */
        fun bytesToBits(bytes: ByteArray): List<Int> {
            val bits = ArrayList<Int>(bytes.size * 8)
            for (b in bytes) {
                val byteVal = b.toInt() and 0xFF
                for (bitIdx in 7 downTo 0) {
                    bits.add((byteVal ushr bitIdx) and 1)
                }
            }
            return bits
        }
    }
}
