package com.acoustic.receiver.audio

import android.media.AudioFormat

/**
 * Configuration parameters for acoustic signal reception and decoding.
 * All parameters are configurable to accommodate testing on different hardware
 * or with modified transmitter parameters.
 */
data class AudioConfig(
    val sampleRate: Int = 48000,
    val freq0: Double = 18500.0, // Frequency representing binary 0 (Hz)
    val freq1: Double = 19200.0, // Frequency representing binary 1 (Hz)
    val bitDurationMs: Double = 40.0, // Slower 40 ms per bit for reliable acoustic reception
    val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    val detectionThreshold: Double = 0.00005,
    val noiseFloorMultiplier: Double = 1.5,
    val minConfidenceRatio: Double = 1.2
) {
    /**
     * Number of audio samples per transmitted bit.
     * At 48 kHz and 40 ms bit duration = 1920 samples.
     */
    val samplesPerBit: Int
        get() = ((sampleRate * bitDurationMs) / 1000.0).toInt()

    /**
     * Size of the FFT analysis window (power of 2).
     */
    val fftWindowSize: Int = 2048
}
