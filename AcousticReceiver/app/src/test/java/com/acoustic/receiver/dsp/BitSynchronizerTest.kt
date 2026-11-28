package com.acoustic.receiver.dsp

import com.acoustic.receiver.audio.AudioConfig
import com.acoustic.receiver.decoder.ProtocolConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class BitSynchronizerTest {

    private lateinit var synchronizer: BitSynchronizer
    private val config = AudioConfig(
        sampleRate = 48000,
        freq0 = 18500.0,
        freq1 = 19200.0,
        bitDurationMs = 40.0
    )

    @Before
    fun setUp() {
        synchronizer = BitSynchronizer(config)
    }

    private fun generateBitAudio(bits: String): ShortArray {
        val samplesPerBit = config.samplesPerBit
        val total = bits.length * samplesPerBit
        val audio = ShortArray(total)

        for (i in bits.indices) {
            val bit = bits[i] - '0'
            val freq = if (bit == 1) config.freq1 else config.freq0
            val start = i * samplesPerBit
            for (s in 0 until samplesPerBit) {
                val t = s.toDouble() / config.sampleRate
                audio[start + s] = (sin(2.0 * PI * freq * t) * 32000.0).toInt().toShort()
            }
        }
        return audio
    }

    @Test
    fun testPreambleAndSyncWordTransitions() {
        var preambleFound = false
        var syncWordFound = false

        synchronizer.onPreambleFound = { preambleFound = true }
        synchronizer.onSyncWordFound = { syncWordFound = true }

        // Send Preamble + Sync Word
        val streamBits = ProtocolConfig.PREAMBLE + ProtocolConfig.SYNC_WORD
        // Add one guard bit so the synchronizer can compare nearby timing phases
        // before committing to the best-aligned preamble candidate.
        val audio = generateBitAudio(streamBits + "0")

        synchronizer.processSamples(audio, audio.size)

        assertTrue("Preamble should be detected", preambleFound)
        assertTrue("Sync word should be detected", syncWordFound)
        assertEquals(BitSynchronizer.SyncState.RECEIVING, synchronizer.currentState)
    }

    @Test
    fun testBitPreviewUpdatesWhileSearchingBeforePreambleIsFound() {
        var preview = ""
        var preambleFound = false
        synchronizer.onSearchBitsUpdated = { preview = it }
        synchronizer.onPreambleFound = { preambleFound = true }

        // A stream of valid zero tones cannot match the alternating preamble, but the
        // search preview should still show the bit decisions being evaluated.
        val audio = generateBitAudio("0".repeat(35))
        synchronizer.processSamples(audio, audio.size)

        assertEquals("0".repeat(ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length), preview)
        assertTrue("The candidate stream must remain in search", !preambleFound)
        assertEquals(BitSynchronizer.SyncState.SEARCHING, synchronizer.currentState)
    }

    @Test
    fun testSearchPreviewShowsRawBitDecisionsEvenWhenThresholdRejectsThem() {
        val strictSynchronizer = BitSynchronizer(config.copy(detectionThreshold = 1.0))
        var preview = ""
        strictSynchronizer.onSearchBitsUpdated = { preview = it }

        val audio = generateBitAudio("0".repeat(35))
        strictSynchronizer.processSamples(audio, audio.size)

        assertEquals("0".repeat(ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length), preview)
        assertEquals(BitSynchronizer.SyncState.SEARCHING, strictSynchronizer.currentState)
    }
}
