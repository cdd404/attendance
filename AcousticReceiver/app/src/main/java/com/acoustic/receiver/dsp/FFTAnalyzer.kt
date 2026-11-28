package com.acoustic.receiver.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * FFT Spectrum Analyzer implemented in pure Kotlin using Cooley-Tukey Radix-2 DIT FFT.
 * Applies Hanning window before transformation and computes normalized magnitude spectrum.
 */
class FFTAnalyzer(private val windowSize: Int = 2048) {

    init {
        require(windowSize > 0 && (windowSize and (windowSize - 1)) == 0) {
            "windowSize must be a positive power of 2, received $windowSize"
        }
    }

    private val hanningWindow = FloatArray(windowSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (windowSize - 1)))).toFloat()
    }

    // Pre-calculated twiddle factors
    private val cosTable = DoubleArray(windowSize / 2) { i -> cos(-2.0 * PI * i / windowSize) }
    private val sinTable = DoubleArray(windowSize / 2) { i -> sin(-2.0 * PI * i / windowSize) }

    /**
     * Computes the normalized magnitude spectrum for the given PCM audio samples.
     * Returns an array of magnitudes for bins 0 .. (windowSize / 2).
     */
    fun computeMagnitudeSpectrum(samples: ShortArray, offset: Int = 0, length: Int = samples.size): FloatArray {
        val real = DoubleArray(windowSize)
        val imag = DoubleArray(windowSize)

        val copyLength = minOf(length, windowSize)
        for (i in 0 until copyLength) {
            val sampleIndex = offset + i
            if (sampleIndex < samples.size) {
                // Normalize 16-bit PCM to range [-1.0, 1.0] and apply Hanning window
                val normalized = samples[sampleIndex] / 32768.0
                real[i] = normalized * hanningWindow[i]
            }
        }

        // Perform in-place FFT
        fft(real, imag)

        val halfSize = windowSize / 2
        val magnitudes = FloatArray(halfSize + 1)
        for (i in 0..halfSize) {
            val r = real[i]
            val im = imag[i]
            // Magnitude normalized by window size
            magnitudes[i] = (2.0 * sqrt(r * r + im * im) / windowSize).toFloat()
        }
        return magnitudes
    }

    /**
     * Converts an FFT bin index to its corresponding center frequency (Hz).
     */
    fun binToFrequency(bin: Int, sampleRate: Int): Double {
        return bin.toDouble() * sampleRate / windowSize
    }

    /**
     * Converts a target frequency (Hz) to the closest FFT bin index.
     */
    fun frequencyToBin(freq: Double, sampleRate: Int): Int {
        val bin = (freq * windowSize / sampleRate).toInt()
        return bin.coerceIn(0, windowSize / 2)
    }

    /**
     * Reads magnitude around a target frequency by taking the maximum within a small ±tolerance window.
     */
    fun getMagnitudeAtFrequency(spectrum: FloatArray, freq: Double, sampleRate: Int, toleranceBins: Int = 2): Float {
        val targetBin = frequencyToBin(freq, sampleRate)
        var maxMag = 0f
        val startBin = (targetBin - toleranceBins).coerceAtLeast(0)
        val endBin = (targetBin + toleranceBins).coerceAtMost(spectrum.size - 1)
        for (b in startBin..endBin) {
            if (spectrum[b] > maxMag) {
                maxMag = spectrum[b]
            }
        }
        return maxMag
    }

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = windowSize

        // Bit-reversal permutation
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tempR = real[i]
                real[i] = real[j]
                real[j] = tempR

                val tempI = imag[i]
                imag[i] = imag[j]
                imag[j] = tempI
            }
            var k = n shr 1
            while (k <= j) {
                j -= k
                k = k shr 1
            }
            j += k
        }

        // Cooley-Tukey computation
        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val step = n / len
            var k = 0
            while (k < n) {
                for (i in 0 until halfLen) {
                    val twiddleIndex = i * step
                    val cosVal = cosTable[twiddleIndex]
                    val sinVal = sinTable[twiddleIndex]

                    val uR = real[k + i]
                    val uI = imag[k + i]

                    val vR = real[k + i + halfLen] * cosVal - imag[k + i + halfLen] * sinVal
                    val vI = real[k + i + halfLen] * sinVal + imag[k + i + halfLen] * cosVal

                    real[k + i] = uR + vR
                    imag[k + i] = uI + vI
                    real[k + i + halfLen] = uR - vR
                    imag[k + i + halfLen] = uI - vI
                }
                k += len
            }
            len = len shl 1
        }
    }
}
