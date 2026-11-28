package com.acoustic.receiver.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class FFTAnalyzerTest {

    private lateinit var analyzer: FFTAnalyzer
    private val windowSize = 2048
    private val sampleRate = 48000

    @Before
    fun setUp() {
        analyzer = FFTAnalyzer(windowSize)
    }

    @Test
    fun testFFTLength() {
        val samples = ShortArray(windowSize)
        val spectrum = analyzer.computeMagnitudeSpectrum(samples)
        assertEquals(windowSize / 2 + 1, spectrum.size)
    }

    @Test
    fun testBinFrequencyConversion() {
        val targetFreq = 18500.0
        val bin = analyzer.frequencyToBin(targetFreq, sampleRate)
        val recoveredFreq = analyzer.binToFrequency(bin, sampleRate)

        val binBandwidth = sampleRate.toDouble() / windowSize
        assertEquals(targetFreq, recoveredFreq, binBandwidth)
    }

    @Test
    fun testDetectTonePeak() {
        val targetFreq = 18500.0
        val samples = ShortArray(windowSize)
        for (i in 0 until windowSize) {
            val t = i.toDouble() / sampleRate
            samples[i] = (sin(2.0 * PI * targetFreq * t) * 32000.0).toInt().toShort()
        }

        val spectrum = analyzer.computeMagnitudeSpectrum(samples)
        val peakBin = spectrum.indices.maxByOrNull { spectrum[it] } ?: 0
        val peakFreq = analyzer.binToFrequency(peakBin, sampleRate)

        val binBandwidth = sampleRate.toDouble() / windowSize
        assertEquals(targetFreq, peakFreq, binBandwidth * 2)
    }
}
