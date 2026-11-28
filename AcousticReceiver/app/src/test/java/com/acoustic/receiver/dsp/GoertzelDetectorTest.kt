package com.acoustic.receiver.dsp

import com.acoustic.receiver.audio.AudioConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class GoertzelDetectorTest {

    private lateinit var detector: GoertzelDetector
    private val config = AudioConfig(
        sampleRate = 48000,
        freq0 = 18500.0,
        freq1 = 19200.0,
        bitDurationMs = 40.0
    )

    @Before
    fun setUp() {
        detector = GoertzelDetector()
    }

    private fun generateTone(freq: Double, numSamples: Int): ShortArray {
        val samples = ShortArray(numSamples)
        for (i in 0 until numSamples) {
            val t = i.toDouble() / config.sampleRate
            val v = (sin(2.0 * PI * freq * t) * 32000.0).toInt()
            samples[i] = v.toShort()
        }
        return samples
    }

    @Test
    fun testDetectFreq0() {
        val samples = generateTone(config.freq0, config.samplesPerBit)
        val decision = detector.detectBit(samples, 0, config.samplesPerBit, config)

        assertEquals("Should detect bit 0", 0, decision.bit)
        assertEquals(config.freq0, decision.dominantFrequency, 0.1)
        assertTrue("Energy0 should be much larger than energy1", decision.energy0 > decision.energy1 * 2.0)
        assertTrue("Detection must be valid", decision.isValid)
    }

    @Test
    fun testDetectFreq1() {
        val samples = generateTone(config.freq1, config.samplesPerBit)
        val decision = detector.detectBit(samples, 0, config.samplesPerBit, config)

        assertEquals("Should detect bit 1", 1, decision.bit)
        assertEquals(config.freq1, decision.dominantFrequency, 0.1)
        assertTrue("Energy1 should be much larger than energy0", decision.energy1 > decision.energy0 * 2.0)
        assertTrue("Detection must be valid", decision.isValid)
    }

    @Test
    fun testRandomNoiseRejection() {
        val random = Random(42)
        val noiseSamples = ShortArray(config.samplesPerBit) {
            random.nextInt(-500, 500).toShort()
        }

        val decision = detector.detectBit(noiseSamples, 0, config.samplesPerBit, config)
        assertFalse("Random noise should not produce valid detection", decision.isValid)
    }
}
