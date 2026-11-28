
package com.acoustic.receiver

import com.acoustic.receiver.audio.AudioConfig
import com.acoustic.receiver.decoder.CRC16
import com.acoustic.receiver.decoder.PacketDecoder
import com.acoustic.receiver.decoder.ProtocolConfig
import com.acoustic.receiver.dsp.BitSynchronizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

/**
 * End-to-end integration test verifying the complete acoustic receiving pipeline:
 * Modulated Audio Signal -> BitSynchronizer -> GoertzelDetector -> PacketDecoder -> Decoded Message & CRC.
 */
class IntegrationTest {

    private val attendanceSessionId = "54fd4eb1-f779-4a4a-b2b5-96e956983608"
    private val attendanceNonceBytes = ByteArray(32) { it.toByte() }
    private val attendanceNonce = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(attendanceNonceBytes)
    private val attendanceExpiryMs = 1_800_000_120_000L

    @Test
    fun compactAttendanceDecodesAt10msWithSampleOffset() {
        val config = AudioConfig(bitDurationMs = 10.0)
        val results = receiveAttendanceStream(
            config = config,
            repeats = 1,
            phaseOffsetSamples = 137
        )
        val success = results.filterIsInstance<PacketDecoder.DecodeResult.Success>().single()
        assertTrue(success.message.contains("\"session_id\":\"$attendanceSessionId\""))
        assertTrue(success.message.contains("\"nonce\":\"$attendanceNonce\""))
        assertTrue(success.message.contains("\"expires_at_ms\":$attendanceExpiryMs"))
        assertEquals(56, success.header.payloadLength)
        assertEquals(success.calculatedCrc, success.receivedCrc)
    }

    @Test
    fun repeatedCompactAttendanceDecodesAt8msAndBothCopiesMatch() {
        val results = receiveAttendanceStream(
            config = AudioConfig(bitDurationMs = 8.0),
            repeats = 2,
            phaseOffsetSamples = 173
        )
        val successes = results.filterIsInstance<PacketDecoder.DecodeResult.Success>()
        assertEquals(2, successes.size)
        assertEquals(successes[0].message, successes[1].message)
        assertTrue(successes[0].message.contains("\"session_id\":\"$attendanceSessionId\""))
        assertTrue(successes[0].message.contains("\"nonce\":\"$attendanceNonce\""))
        assertTrue(successes[0].message.contains("\"expires_at_ms\":$attendanceExpiryMs"))
        assertTrue(successes.all { it.calculatedCrc == it.receivedCrc })
    }

    @Test
    fun crcFailureOnFirstCopyDoesNotPreventSecondCopyFromDecoding() {
        val results = receiveAttendanceStream(
            config = AudioConfig(bitDurationMs = 8.0),
            repeats = 2,
            phaseOffsetSamples = 91,
            corruptFirstCrc = true
        )
        assertTrue(results.first() is PacketDecoder.DecodeResult.Failure)
        val success = results.filterIsInstance<PacketDecoder.DecodeResult.Success>().single()
        assertTrue(success.message.contains("\"session_id\":\"$attendanceSessionId\""))
        assertEquals(success.calculatedCrc, success.receivedCrc)
    }

    @Test
    fun joiningHalfwayThroughFirstCopyWaitsForNextPreamble() {
        val config = AudioConfig(bitDurationMs = 8.0)
        val completeStream = generateAttendanceStream(config, repeats = 2, phaseOffsetSamples = 71)
        val frameBits = ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length +
            (ProtocolConfig.HEADER_SIZE_BYTES + ProtocolConfig.ATTENDANCE_PAYLOAD_BYTES +
                ProtocolConfig.CRC_SIZE_BYTES) * 8
        val firstFrameStart = (config.sampleRate * 0.15).toInt() + 71
        val joinAt = firstFrameStart + frameBits * config.samplesPerBit / 2
        val results = decodeStream(completeStream.copyOfRange(joinAt, completeStream.size), config)
        val success = results.filterIsInstance<PacketDecoder.DecodeResult.Success>().single()
        assertTrue(success.message.contains("\"session_id\":\"$attendanceSessionId\""))
    }

    private fun receiveAttendanceStream(
        config: AudioConfig,
        repeats: Int,
        phaseOffsetSamples: Int,
        corruptFirstCrc: Boolean = false
    ): List<PacketDecoder.DecodeResult> = decodeStream(
        generateAttendanceStream(config, repeats, phaseOffsetSamples, corruptFirstCrc),
        config
    )

    private fun decodeStream(audio: ShortArray, config: AudioConfig): List<PacketDecoder.DecodeResult> {
        val synchronizer = BitSynchronizer(config)
        val decoder = PacketDecoder()
        val results = mutableListOf<PacketDecoder.DecodeResult>()
        synchronizer.onSyncWordFound = { decoder.reset() }
        synchronizer.onPacketBitReceived = decoder::receiveBit
        decoder.onDecodeResult = { result ->
            results.add(result)
            synchronizer.packetComplete()
        }

        val chunkSize = 1024
        var offset = 0
        val chunk = ShortArray(chunkSize)
        while (offset < audio.size) {
            val count = minOf(chunkSize, audio.size - offset)
            System.arraycopy(audio, offset, chunk, 0, count)
            synchronizer.processSamples(chunk, count)
            offset += count
        }
        return results
    }

    private fun generateAttendanceStream(
        config: AudioConfig,
        repeats: Int,
        phaseOffsetSamples: Int,
        corruptFirstCrc: Boolean = false
    ): ShortArray {
        val uuid = UUID.fromString(attendanceSessionId)
        val payload = ByteBuffer.allocate(ProtocolConfig.ATTENDANCE_PAYLOAD_BYTES)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .put(attendanceNonceBytes)
            .putLong(attendanceExpiryMs)
            .array()
        val header = byteArrayOf(
            ProtocolConfig.PROTOCOL_VERSION,
            ProtocolConfig.TYPE_ATTENDANCE,
            0,
            payload.size.toByte()
        )
        val headerAndPayload = header + payload
        val crc = CRC16.compute(headerAndPayload)
        val crcBytes = byteArrayOf((crc ushr 8).toByte(), crc.toByte())
        val packet = headerAndPayload + crcBytes
        val frames = mutableListOf<ShortArray>()

        repeat(repeats) { repetition ->
            val framePacket = if (corruptFirstCrc && repetition == 0) {
                packet.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            } else packet
            val bits = ProtocolConfig.PREAMBLE.map { it - '0' } +
                ProtocolConfig.SYNC_WORD.map { it - '0' } + PacketDecoder.bytesToBits(framePacket)
            val audio = ShortArray(bits.size * config.samplesPerBit)
            for (bitIndex in bits.indices) {
                val frequency = if (bits[bitIndex] == 1) config.freq1 else config.freq0
                val start = bitIndex * config.samplesPerBit
                for (sampleIndex in 0 until config.samplesPerBit) {
                    val time = sampleIndex.toDouble() / config.sampleRate
                    audio[start + sampleIndex] =
                        (sin(2.0 * PI * frequency * time) * 32000.0).toInt().toShort()
                }
            }
            frames.add(audio)
        }

        val lead = ShortArray((config.sampleRate * 0.15).toInt() + phaseOffsetSamples)
        val gap = ShortArray((config.sampleRate * 0.12).toInt())
        val tail = ShortArray((config.sampleRate * 0.1).toInt())
        val parts = mutableListOf(lead)
        frames.forEachIndexed { index, frame ->
            parts.add(frame)
            if (index + 1 < frames.size) parts.add(gap)
        }
        parts.add(tail)
        return ShortArray(parts.sumOf { it.size }).also { output ->
            var offset = 0
            parts.forEach { part ->
                System.arraycopy(part, 0, output, offset, part.size)
                offset += part.size
            }
        }
    }

    @Test
    fun testExactPythonTransmitterPcmHello() {
        val pcmBytes = requireNotNull(javaClass.getResourceAsStream("/python_hello.pcm")) {
            "Missing PCM fixture generated by transmitter.py"
        }.use { it.readBytes() }
        assertEquals("PCM fixture must contain whole 16-bit samples", 0, pcmBytes.size % 2)
        val audio = ShortArray(pcmBytes.size / 2)
        ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(audio)

        val config = AudioConfig(sampleRate = 48000, freq0 = 18500.0, freq1 = 19200.0, bitDurationMs = 40.0)
        val synchronizer = BitSynchronizer(config)
        val decoder = PacketDecoder()
        val recoveredHeaderBits = StringBuilder()
        var syncCompletionSample: Long? = null
        var headerFirstSample: Long? = null
        var headerLastSampleExclusive: Long? = null
        var result: PacketDecoder.DecodeResult? = null

        synchronizer.onSyncWordFound = { decoder.reset() }
        synchronizer.onSyncWordFoundAtSample = { syncCompletionSample = it }
        synchronizer.onPacketBitObserved = { index, bit, sampleIndex ->
            if (index < 32) {
                if (index == 0) headerFirstSample = sampleIndex
                recoveredHeaderBits.append(bit)
                if (index == 31) headerLastSampleExclusive = sampleIndex + config.samplesPerBit
            }
        }
        synchronizer.onPacketBitReceived = decoder::receiveBit
        decoder.onDecodeResult = { result = it }

        // transmitter.py emits 200 ms silence, then preamble + sync, at 48 kHz.
        // Its sync completion is therefore exactly 9,600 + 24 * 1,920 = 55,680.
        assertEquals(9600 + 24L * config.samplesPerBit, 55680L)
        val chunkSize = 960
        val reusableChunk = ShortArray(chunkSize)
        var offset = 0
        while (offset < audio.size) {
            val count = minOf(chunkSize, audio.size - offset)
            System.arraycopy(audio, offset, reusableChunk, 0, count)
            synchronizer.processSamples(reusableChunk, count)
            offset += count
        }

        val expectedHeaderBits = "00000001000000010000000000000101"
        assertEquals("Sync must end at the boundary before header bit 0", 55680L, syncCompletionSample)
        assertEquals(55680L, headerFirstSample)
        assertEquals(117120L, headerLastSampleExclusive)
        assertEquals(expectedHeaderBits, recoveredHeaderBits.toString())
        assertTrue("Python-generated PCM must decode successfully", result is PacketDecoder.DecodeResult.Success)
        assertEquals("HELLO", (result as PacketDecoder.DecodeResult.Success).message)
    }

    @Test
    fun testFullPipelineHello() {
        val message = "HELLO"
        val config = AudioConfig(
            sampleRate = 48000,
            freq0 = 18500.0,
            freq1 = 19200.0,
            bitDurationMs = 40.0
        )

        val synchronizer = BitSynchronizer(config)
        val decoder = PacketDecoder()

        var decodedResult: PacketDecoder.DecodeResult? = null

        synchronizer.onSyncWordFound = {
            decoder.reset()
        }
        synchronizer.onPacketBitReceived = { bit ->
            decoder.receiveBit(bit)
        }
        decoder.onDecodeResult = { result ->
            decodedResult = result
        }

        // Generate synthetic audio for complete acoustic transmission
        val audio = generateCompleteTransmissionAudio(message, config)

        // Stream audio in chunks into synchronizer
        val chunkSize = 960
        val reusableChunk = ShortArray(chunkSize)
        var offset = 0
        while (offset < audio.size) {
            val count = minOf(chunkSize, audio.size - offset)
            // Match AudioRecord's behavior: it supplies the same mutable buffer for each read.
            System.arraycopy(audio, offset, reusableChunk, 0, count)
            synchronizer.processSamples(reusableChunk, count)
            offset += count
        }

        assertNotNull("Decoder must produce a result", decodedResult)
        assertTrue("Result must be Success", decodedResult is PacketDecoder.DecodeResult.Success)

        val success = decodedResult as PacketDecoder.DecodeResult.Success
        assertEquals("Decoded message must match transmitted text", message, success.message)
        assertEquals("CRC must be valid", success.receivedCrc, success.calculatedCrc)
    }

    @Test
    fun testFullPipelineAttendancePresent() {
        val message = "ATTENDANCE_PRESENT"
        val config = AudioConfig(
            sampleRate = 48000,
            freq0 = 18500.0,
            freq1 = 19200.0,
            bitDurationMs = 40.0
        )

        val synchronizer = BitSynchronizer(config)
        val decoder = PacketDecoder()

        var decodedResult: PacketDecoder.DecodeResult? = null

        synchronizer.onSyncWordFound = {
            decoder.reset()
        }
        synchronizer.onPacketBitReceived = { bit ->
            decoder.receiveBit(bit)
        }
        decoder.onDecodeResult = { result ->
            decodedResult = result
        }

        val audio = generateCompleteTransmissionAudio(message, config)

        val chunkSize = 960
        var offset = 0
        while (offset < audio.size) {
            val count = minOf(chunkSize, audio.size - offset)
            val chunk = ShortArray(count)
            System.arraycopy(audio, offset, chunk, 0, count)
            synchronizer.processSamples(chunk, count)
            offset += count
        }

        assertNotNull(decodedResult)
        assertTrue(decodedResult is PacketDecoder.DecodeResult.Success)
        val success = decodedResult as PacketDecoder.DecodeResult.Success
        assertEquals(message, success.message)
    }

    private fun generateCompleteTransmissionAudio(message: String, config: AudioConfig): ShortArray {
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

        val bitList = mutableListOf<Int>()
        // Preamble: "1010101010101010"
        for (c in ProtocolConfig.PREAMBLE) bitList.add(c - '0')
        // Sync Word: "11010011"
        for (c in ProtocolConfig.SYNC_WORD) bitList.add(c - '0')
        // Header
        bitList.addAll(PacketDecoder.bytesToBits(headerBytes))
        // Payload
        bitList.addAll(PacketDecoder.bytesToBits(payloadBytes))
        // CRC
        bitList.addAll(PacketDecoder.bytesToBits(crcBytes))

        val samplesPerBit = config.samplesPerBit
        val sampleRate = config.sampleRate
        val totalSamples = bitList.size * samplesPerBit
        val audio = ShortArray(totalSamples)

        for (bitIdx in bitList.indices) {
            val bit = bitList[bitIdx]
            val freq = if (bit == 1) config.freq1 else config.freq0
            val start = bitIdx * samplesPerBit
            for (s in 0 until samplesPerBit) {
                val t = s.toDouble() / sampleRate
                val sampleVal = (sin(2.0 * PI * freq * t) * 32000.0).toInt()
                audio[start + s] = sampleVal.toShort()
            }
        }
        return audio
    }
}
