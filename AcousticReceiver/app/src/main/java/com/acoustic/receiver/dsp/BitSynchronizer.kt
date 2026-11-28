package com.acoustic.receiver.dsp

import com.acoustic.receiver.audio.AudioConfig
import com.acoustic.receiver.decoder.ProtocolConfig
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Searches continuously for a sample-aligned preamble, then decodes packet bits. */
class BitSynchronizer(
    private var config: AudioConfig = AudioConfig(),
    private val detector: GoertzelDetector = GoertzelDetector()
) {

    enum class SyncState { SEARCHING, PREAMBLE_DETECTED, SYNCED, RECEIVING }

    var onBitDetected: ((GoertzelDetector.DetectionDecision) -> Unit)? = null
    var onPreambleFound: (() -> Unit)? = null
    var onSyncWordFound: (() -> Unit)? = null
    /** Exclusive absolute PCM sample index at the end of the sync word. */
    var onSyncWordFoundAtSample: ((Long) -> Unit)? = null
    var onPacketBitReceived: ((Int) -> Unit)? = null
    /** Packet bit index, decoded value, and approximate start sample of the bit. */
    var onPacketBitObserved: ((Int, Int, Long) -> Unit)? = null
    /** Latest sliding 24-bit candidate while searching; these bits are only a preview. */
    var onSearchBitsUpdated: ((String) -> Unit)? = null
    var onStateChanged: ((SyncState) -> Unit)? = null

    var currentState: SyncState = SyncState.SEARCHING
        private set(value) {
            if (field != value) {
                field = value
                onStateChanged?.invoke(value)
            }
        }

    // Rolling PCM buffer of 5 seconds (240,000 samples at 48 kHz) to prevent
    // buffer wrap-around when synchronizing 40 ms bit transmissions.
    private val maxBufferCapacity = 240000
    private val sampleBuffer = ShortArray(maxBufferCapacity)
    private var bufferHead = 0
    private var bufferTail = 0
    private var bufferCount = 0
    private var oldestSampleIndex = 0L
    private var samplesSeen = 0L

    private var searchCandidateStartSample = 0.0
    private var lastSearchPreviewStartSample = -exactSamplesPerBit
    private var pendingMatchStartSample: Double? = null
    private var bestMatchedCandidateSample = 0.0
    private var bestMatchedCandidateScore = Double.NEGATIVE_INFINITY
    private var nextPacketBitStartSample = 0.0
    private var bitsInPacket = 0
    private val bitHistory = StringBuilder(64)

    private val samplesPerBit: Int
        get() = config.samplesPerBit
    private val exactSamplesPerBit: Double
        get() = config.sampleRate * config.bitDurationMs / 1000.0
    private val decisionWindowSamples: Int
        get() = (exactSamplesPerBit * 0.75).roundToInt().coerceAtLeast(1)
    private val decisionMarginSamples: Int
        get() = (exactSamplesPerBit / 8.0).roundToInt()
    private val searchHopSamples: Int
        get() = (exactSamplesPerBit / 8.0).roundToInt().coerceAtLeast(1)

    @Synchronized
    fun updateConfig(newConfig: AudioConfig) {
        config = newConfig
        reset()
    }

    @Synchronized
    fun reset() {
        bufferHead = 0
        bufferTail = 0
        bufferCount = 0
        oldestSampleIndex = 0L
        samplesSeen = 0L
        searchCandidateStartSample = 0.0
        lastSearchPreviewStartSample = -exactSamplesPerBit
        pendingMatchStartSample = null
        bestMatchedCandidateSample = 0.0
        bestMatchedCandidateScore = Double.NEGATIVE_INFINITY
        nextPacketBitStartSample = 0.0
        bitsInPacket = 0
        bitHistory.clear()
        currentState = SyncState.SEARCHING
    }

    /** Add microphone samples and consume every available search/decode window. */
    @Synchronized
    fun processSamples(samples: ShortArray, count: Int) {
        if (samplesPerBit <= 0 || count <= 0) return
        for (i in 0 until count.coerceAtMost(samples.size)) {
            sampleBuffer[bufferTail] = samples[i]
            bufferTail = (bufferTail + 1) % maxBufferCapacity
            samplesSeen++
            if (bufferCount < maxBufferCapacity) {
                bufferCount++
            } else {
                bufferHead = (bufferHead + 1) % maxBufferCapacity
                oldestSampleIndex++
            }
        }
        processAvailableSamples()
    }

    private fun processAvailableSamples() {
        while (true) {
            while (currentState == SyncState.SEARCHING || currentState == SyncState.PREAMBLE_DETECTED) {
                if (searchCandidateStartSample < oldestSampleIndex) {
                    val missed = oldestSampleIndex - searchCandidateStartSample
                    val hops = ceil(missed / searchHopSamples).toLong()
                    searchCandidateStartSample += hops * searchHopSamples
                }

                val candidateEnd = searchCandidateStartSample +
                    (ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length - 1) * exactSamplesPerBit +
                    decisionMarginSamples + decisionWindowSamples
                if (candidateEnd > samplesSeen) return

                val candidate = searchCandidateStartSample
                val pendingStart = pendingMatchStartSample
                if (pendingStart != null && candidate - pendingStart >= exactSamplesPerBit / 2.0) {
                    currentState = SyncState.RECEIVING
                    bitsInPacket = 0
                    bitHistory.clear()
                    // matchingFrameScore is evaluated with a window beginning at
                    // candidate + decisionMarginSamples. Convert that window anchor
                    // back to the bit boundary before reporting/decoding the header.
                    nextPacketBitStartSample = bestMatchedCandidateSample + decisionMarginSamples +
                        (ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length) * exactSamplesPerBit
                    onSyncWordFound?.invoke()
                    onSyncWordFoundAtSample?.invoke(nextPacketBitStartSample.roundToLong())
                    pendingMatchStartSample = null
                    continue
                }

                if (candidate - lastSearchPreviewStartSample >= exactSamplesPerBit) {
                    onSearchBitsUpdated?.invoke(buildSearchPreview(candidate))
                    lastSearchPreviewStartSample = candidate
                }
                // Four alternating bits cheaply reject noise before checking all 24 sync bits.
                if (matchesPattern(candidate, ProtocolConfig.PREAMBLE.take(4)) &&
                    matchesPattern(candidate, ProtocolConfig.PREAMBLE)
                ) {
                    val score = matchingFrameScore(candidate)
                    if (score != null) {
                        if (pendingMatchStartSample == null) {
                            pendingMatchStartSample = candidate
                            bestMatchedCandidateSample = candidate
                            bestMatchedCandidateScore = score
                            currentState = SyncState.PREAMBLE_DETECTED
                            onPreambleFound?.invoke()
                        } else if (score > bestMatchedCandidateScore) {
                            bestMatchedCandidateSample = candidate
                            bestMatchedCandidateScore = score
                        }
                    } else {
                        if (pendingMatchStartSample == null) currentState = SyncState.SEARCHING
                    }
                }
                if (currentState == SyncState.SEARCHING || currentState == SyncState.PREAMBLE_DETECTED) {
                    searchCandidateStartSample += searchHopSamples
                }
            }

            if (currentState != SyncState.RECEIVING) return
            while (currentState == SyncState.RECEIVING) {
                if (!hasWindow(nextPacketBitStartSample)) return
                val bitStart = nextPacketBitStartSample
                val decision = decisionAt(bitStart) ?: return
                bitHistory.append(decision.bit)
                if (bitHistory.length > 64) bitHistory.delete(0, bitHistory.length - 64)
                onBitDetected?.invoke(decision)
                onPacketBitObserved?.invoke(bitsInPacket, decision.bit, bitStart.roundToLong())
                bitsInPacket++
                nextPacketBitStartSample += exactSamplesPerBit
                onPacketBitReceived?.invoke(decision.bit)
            }
        }
    }

    private fun matchesPattern(startSample: Double, pattern: String): Boolean {
        for (index in pattern.indices) {
            val decision = decisionAt(startSample + index * exactSamplesPerBit) ?: return false
            if (!decision.isValid || decision.bit != pattern[index] - '0') return false
        }
        return true
    }

    private fun matchingFrameScore(startSample: Double): Double? {
        val expected = ProtocolConfig.PREAMBLE + ProtocolConfig.SYNC_WORD
        var score = 0.0
        for (index in expected.indices) {
            val decision = decisionAt(startSample + index * exactSamplesPerBit) ?: return null
            if (!decision.isValid || decision.bit != expected[index] - '0') return null
            score += ln(decision.confidence.coerceAtLeast(1.0))
        }
        return score
    }

    private fun buildSearchPreview(startSample: Double): String = buildString {
        val previewBitCount = ProtocolConfig.PREAMBLE.length + ProtocolConfig.SYNC_WORD.length
        for (index in 0 until previewBitCount) {
            val decision = decisionAt(startSample + index * exactSamplesPerBit)
            // This is a live diagnostic preview: show which carrier currently wins
            // even when it is too weak for the packet synchronizer to accept it.
            append(if (decision == null) '-' else if (decision.bit == 1) '1' else '0')
        }
    }

    private fun hasWindow(bitStartSample: Double): Boolean {
        val start = (bitStartSample + decisionMarginSamples).roundToLong()
        return start >= oldestSampleIndex && start + decisionWindowSamples <= samplesSeen
    }

    private fun decisionAt(bitStartSample: Double): GoertzelDetector.DetectionDecision? {
        if (!hasWindow(bitStartSample)) return null
        val absoluteStart = (bitStartSample + decisionMarginSamples).roundToLong()
        val relativeStart = (absoluteStart - oldestSampleIndex).toInt()
        val pcm = ShortArray(decisionWindowSamples)
        for (index in pcm.indices) {
            pcm[index] = sampleBuffer[(bufferHead + relativeStart + index) % maxBufferCapacity]
        }
        return detector.detectBit(pcm, 0, pcm.size, config)
    }

    /** Ends a packet attempt (success or failure) and resumes scanning the live stream. */
    @Synchronized
    fun packetComplete() {
        currentState = SyncState.SEARCHING
        bitsInPacket = 0
        searchCandidateStartSample = nextPacketBitStartSample
    }

    @Synchronized
    fun getRecentBits(count: Int = 32): String =
        if (bitHistory.length <= count) bitHistory.toString()
        else bitHistory.substring(bitHistory.length - count)
}
