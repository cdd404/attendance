package com.acoustic.receiver.dsp

import com.acoustic.receiver.audio.AudioConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Goertzel Algorithm implementation for ultra-efficient tone detection.
 * Evaluates signal energy at the exact Binary 0 (e.g. 18.5 kHz) and Binary 1 (e.g. 19.2 kHz)
 * frequencies over a specified bit analysis window.
 */
class GoertzelDetector {

    data class DetectionDecision(
        val bit: Int,
        val energy0: Double,
        val energy1: Double,
        val noiseFloor: Double,
        val confidence: Double,
        val isValid: Boolean,
        val dominantFrequency: Double
    )

    /**
     * Computes the Goertzel energy at target frequency [targetFreq] over [count] samples.
     */
    fun computeEnergy(
        samples: ShortArray,
        offset: Int,
        count: Int,
        targetFreq: Double,
        sampleRate: Int
    ): Double {
        if (count <= 0 || offset + count > samples.size) return 0.0

        val omega = 2.0 * PI * targetFreq / sampleRate
        val coeff = 2.0 * cos(omega)

        var sPrev = 0.0
        var sPrev2 = 0.0

        for (i in 0 until count) {
            // Normalize sample to [-1.0, 1.0]
            val x = samples[offset + i] / 32768.0
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }

        // Power calculation from state variables
        val power = sPrev * sPrev + sPrev2 * sPrev2 - coeff * sPrev * sPrev2
        // Return normalized energy (power / N^2 for scale-independent metric)
        return (power / (count.toDouble() * count.toDouble())).coerceAtLeast(0.0)
    }

    /**
     * Computes average absolute amplitude as a baseline for noise floor estimation.
     */
    fun computeNoiseFloor(samples: ShortArray, offset: Int, count: Int): Double {
        if (count <= 0 || offset + count > samples.size) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            sum += abs(samples[offset + i].toDouble()) / 32768.0
        }
        return sum / count
    }

    /**
     * Evaluates a window of audio samples and produces a robust binary decision (0 or 1).
     * Includes thresholding against noise floor and ratio-based confidence scoring.
     */
    fun detectBit(
        samples: ShortArray,
        offset: Int,
        count: Int,
        config: AudioConfig
    ): DetectionDecision {
        val energy0 = computeEnergy(samples, offset, count, config.freq0, config.sampleRate)
        val energy1 = computeEnergy(samples, offset, count, config.freq1, config.sampleRate)
        val noiseFloor = computeNoiseFloor(samples, offset, count)

        val maxEnergy = maxOf(energy0, energy1)
        val minEnergy = minOf(energy0, energy1)

        val bit = if (energy1 > energy0) 1 else 0
        val dominantFreq = if (bit == 1) config.freq1 else config.freq0

        // Ratio of dominant energy to opposing frequency energy
        val confidenceRatio = if (minEnergy > 1e-12) {
            (maxEnergy / minEnergy).coerceAtMost(50.0)
        } else if (maxEnergy > 1e-12) {
            50.0
        } else {
            1.0
        }

        // A bit is valid if:
        // 1. Dominant energy exceeds absolute detection threshold
        // 2. Dominant energy is sufficiently higher than the noise floor estimate
        // 3. Dominant frequency energy exceeds the alternate frequency by at least minConfidenceRatio
        val thresholdExceeded = maxEnergy >= config.detectionThreshold
        val aboveNoise = maxEnergy >= (noiseFloor * noiseFloor * config.noiseFloorMultiplier * 0.01)
        val confident = confidenceRatio >= config.minConfidenceRatio

        val isValid = thresholdExceeded && aboveNoise && confident

        return DetectionDecision(
            bit = bit,
            energy0 = energy0,
            energy1 = energy1,
            noiseFloor = noiseFloor,
            confidence = confidenceRatio,
            isValid = isValid,
            dominantFrequency = dominantFreq
        )
    }
}
