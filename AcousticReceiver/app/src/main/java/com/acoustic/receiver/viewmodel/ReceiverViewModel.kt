package com.acoustic.receiver.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.acoustic.receiver.audio.AudioConfig
import com.acoustic.receiver.audio.AudioRecorder
import com.acoustic.receiver.decoder.CRC16
import com.acoustic.receiver.decoder.PacketDecoder
import com.acoustic.receiver.decoder.ProtocolConfig
import com.acoustic.receiver.dsp.BitSynchronizer
import com.acoustic.receiver.dsp.FFTAnalyzer
import com.acoustic.receiver.dsp.GoertzelDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ViewModel orchestrating the real-time acoustic reception pipeline:
 * Audio capture -> FFT Analysis -> Goertzel Tone Detection -> Bit Timing Sync -> Packet Decoding.
 */
class ReceiverViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "AcousticReceiver"
    }

    private var audioConfig = AudioConfig()
    private val fftAnalyzer = FFTAnalyzer(audioConfig.fftWindowSize)
    private val goertzelDetector = GoertzelDetector()
    private val bitSynchronizer = BitSynchronizer(audioConfig, goertzelDetector)
    private val packetDecoder = PacketDecoder()

    private var audioRecorder: AudioRecorder? = null
    private var attendancePacketAccepted = false

    // UI StateFlows
    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _receiverStatus = MutableStateFlow("IDLE")
    val receiverStatus: StateFlow<String> = _receiverStatus.asStateFlow()

    private val _permissionGranted = MutableStateFlow(false)
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val _sampleRate = MutableStateFlow(audioConfig.sampleRate)
    val sampleRate: StateFlow<Int> = _sampleRate.asStateFlow()

    private val _freq0 = MutableStateFlow(audioConfig.freq0)
    val freq0: StateFlow<Double> = _freq0.asStateFlow()

    private val _freq1 = MutableStateFlow(audioConfig.freq1)
    val freq1: StateFlow<Double> = _freq1.asStateFlow()

    private val _signalStrength = MutableStateFlow(0)
    val signalStrength: StateFlow<Int> = _signalStrength.asStateFlow()

    private val _spectrumMagnitudes = MutableStateFlow(FloatArray(0))
    val spectrumMagnitudes: StateFlow<FloatArray> = _spectrumMagnitudes.asStateFlow()

    private val _energy0 = MutableStateFlow(0.0)
    val energy0: StateFlow<Double> = _energy0.asStateFlow()

    private val _energy1 = MutableStateFlow(0.0)
    val energy1: StateFlow<Double> = _energy1.asStateFlow()

    private val _dominantFreq = MutableStateFlow(0.0)
    val dominantFreq: StateFlow<Double> = _dominantFreq.asStateFlow()

    private val _syncState = MutableStateFlow("SEARCHING")
    val syncState: StateFlow<String> = _syncState.asStateFlow()

    private val _recentBits = MutableStateFlow("Waiting for acoustic signal…")
    val recentBits: StateFlow<String> = _recentBits.asStateFlow()

    private val detectedBitsBuffer = StringBuilder(128)

    private fun formatBitBuffer(raw: String): String {
        val binaryOnly = raw.filter { it == '0' || it == '1' }
        if (binaryOnly.isEmpty()) return "Waiting for acoustic signal…"
        // Group bits in 8-bit bytes for clean readability, e.g. "10101010 11010011 00000001"
        return binaryOnly.chunked(8).joinToString(" ")
    }

    private val _preambleDetected = MutableStateFlow(false)
    val preambleDetected: StateFlow<Boolean> = _preambleDetected.asStateFlow()

    private val _syncWordDetected = MutableStateFlow(false)
    val syncWordDetected: StateFlow<Boolean> = _syncWordDetected.asStateFlow()

    private val _decodeStatus = MutableStateFlow("Waiting for signal…")
    val decodeStatus: StateFlow<String> = _decodeStatus.asStateFlow()

    private val _lastDecodeResult = MutableStateFlow<PacketDecoder.DecodeResult?>(null)
    val lastDecodeResult: StateFlow<PacketDecoder.DecodeResult?> = _lastDecodeResult.asStateFlow()

    private val _testOutput = MutableStateFlow("Run a diagnostic test to see results.")
    val testOutput: StateFlow<String> = _testOutput.asStateFlow()

    private val observedHeaderBits = StringBuilder(ProtocolConfig.HEADER_SIZE_BITS)
    private var headerStartSampleIndex: Long? = null

    init {
        setupPipelineCallbacks()
    }

    private fun setupPipelineCallbacks() {
        bitSynchronizer.onBitDetected = { decision ->
            _energy0.value = decision.energy0
            _energy1.value = decision.energy1
            _dominantFreq.value = decision.dominantFrequency
            _signalStrength.value = signalStrengthFromEnergy(decision.energy0, decision.energy1)

            // When bits are being detected, display the real detected bit stream
            if (detectedBitsBuffer.isNotEmpty()) {
                _recentBits.value = formatBitBuffer(detectedBitsBuffer.toString())
            }
        }

        bitSynchronizer.onPreambleFound = {
            _preambleDetected.value = true
            _decodeStatus.value = "Preamble detected (1010101010101010) ✓"
            detectedBitsBuffer.clear()
            detectedBitsBuffer.append(ProtocolConfig.PREAMBLE)
            _recentBits.value = formatBitBuffer(detectedBitsBuffer.toString())
        }

        bitSynchronizer.onSyncWordFound = {
            _syncWordDetected.value = true
            _decodeStatus.value = "Sync word detected (11010011) ✓"
            detectedBitsBuffer.append(ProtocolConfig.SYNC_WORD)
            _recentBits.value = formatBitBuffer(detectedBitsBuffer.toString())
            packetDecoder.reset()
        }

        bitSynchronizer.onSyncWordFoundAtSample = { nextSampleIndex ->
            observedHeaderBits.clear()
            headerStartSampleIndex = nextSampleIndex
            Log.i(TAG, "Sync ends at PCM sample $nextSampleIndex; header window starts at that sample")
        }

        bitSynchronizer.onStateChanged = { state ->
            _syncState.value = state.name
        }

        bitSynchronizer.onSearchBitsUpdated = { previewBits ->
            // During search state, only update preview if we do not already have an active/completed
            // packet bitstream, and only show valid binary digits (avoid overwriting with '----')
            if (detectedBitsBuffer.isEmpty()) {
                val binaryOnly = previewBits.filter { it == '0' || it == '1' }
                if (binaryOnly.length >= 8 && _signalStrength.value > 5) {
                    _recentBits.value = formatBitBuffer(binaryOnly)
                }
            }
        }

        bitSynchronizer.onPacketBitReceived = { bit ->
            packetDecoder.receiveBit(bit)
            detectedBitsBuffer.append(bit)
            if (detectedBitsBuffer.length > 256) {
                detectedBitsBuffer.delete(0, detectedBitsBuffer.length - 256)
            }
            _recentBits.value = formatBitBuffer(detectedBitsBuffer.toString())
            _decodeStatus.value = "Receiving packet bits (${detectedBitsBuffer.length} bits)…"
        }
        packetDecoder.onHeaderParsed = { header, bytes ->
            val raw = bytes.joinToString(separator = " ") { "%02X".format(it.toInt() and 0xFF) }
            Log.i(TAG, "Header parser received bytes=[$raw]: v${header.version}, type=${header.type}, len=${header.payloadLength}")
        }

        bitSynchronizer.onPacketBitObserved = { packetBitIndex, bit, sampleIndex ->
            if (packetBitIndex < ProtocolConfig.HEADER_SIZE_BITS) {
                observedHeaderBits.append(bit)
                if (packetBitIndex == ProtocolConfig.HEADER_SIZE_BITS - 1) {
                    Log.i(
                        TAG,
                        "Recovered header bits=${observedHeaderBits}; " +
                                "sample range ${headerStartSampleIndex ?: "?"}..${sampleIndex + audioConfig.samplesPerBit}"
                    )
                }
            }
        }

        packetDecoder.onDecodeResult = { result ->
            _lastDecodeResult.value = result
            when (result) {
                is PacketDecoder.DecodeResult.Success -> {
                    if (result.header.type == ProtocolConfig.TYPE_ATTENDANCE.toInt()) {
                        attendancePacketAccepted = true
                        _decodeStatus.value = "Attendance challenge received; waiting for the next listening session."
                    } else {
                        _decodeStatus.value = "CRC valid! Message decoded."
                    }
                    _receiverStatus.value = "MESSAGE RECEIVED"
                    // Ensure the completed detected bit stream remains visible
                    if (detectedBitsBuffer.isNotEmpty()) {
                        _recentBits.value = formatBitBuffer(detectedBitsBuffer.toString())
                    }
                }
                is PacketDecoder.DecodeResult.Failure -> {
                    _decodeStatus.value = "Decode failed: ${result.reason}"
                    Log.w(
                        TAG,
                        "Packet decode failure after ${result.bitsReceived} bits: ${result.reason}; " +
                                "recent decisions=${bitSynchronizer.getRecentBits(32)}; " +
                                "header=${result.header}"
                    )
                }
            }
            bitSynchronizer.packetComplete()
        }
    }

    fun updatePermissionStatus(granted: Boolean) {
        _permissionGranted.value = granted
    }

    /**
     * Starts listening on the microphone.
     */
    fun startListening(): Boolean {
        if (_isListening.value) return true

        attendancePacketAccepted = false
        detectedBitsBuffer.clear()
        bitSynchronizer.reset()
        packetDecoder.reset()
        _recentBits.value = "Waiting for acoustic signal…"

        audioRecorder = AudioRecorder(audioConfig, onBufferAvailable = { buffer, count ->
            // AudioRecorder reuses this array on its next read. Process it before returning so
            // samples cannot be overwritten or reordered by separately launched coroutines.
            processAudioBuffer(buffer, count)
        }).apply {
            onSampleRateSelected = { actualRate ->
                audioConfig = audioConfig.copy(sampleRate = actualRate)
                bitSynchronizer.updateConfig(audioConfig)
                _sampleRate.value = actualRate
                Log.i(TAG, "Using microphone sample rate ${actualRate} Hz")
            }
        }

        val started = audioRecorder?.start() ?: false
        if (started) {
            _isListening.value = true
            _receiverStatus.value = "LISTENING"
            _sampleRate.value = audioRecorder?.actualSampleRate?.value ?: audioConfig.sampleRate
            _decodeStatus.value = "Listening for transmission…"
        } else {
            _receiverStatus.value = "INIT ERROR"
            _decodeStatus.value = audioRecorder?.initializationError?.value ?: "Microphone init failed"
        }
        return started
    }

    /**
     * Stops listening on the microphone.
     */
    fun stopListening() {
        audioRecorder?.stop()
        audioRecorder = null
        _isListening.value = false
        _receiverStatus.value = "STOPPED"
        _decodeStatus.value = "Stopped."
        _signalStrength.value = 0
        if (detectedBitsBuffer.isEmpty()) {
            _recentBits.value = "No signal detected"
        }
    }

    fun clearResults() {
        _lastDecodeResult.value = null
        _preambleDetected.value = false
        _syncWordDetected.value = false
        _decodeStatus.value = if (_isListening.value) "Listening for transmission…" else "Waiting for signal…"
        detectedBitsBuffer.clear()
        _recentBits.value = if (_isListening.value) "Waiting for acoustic signal…" else "No signal detected"
        bitSynchronizer.reset()
        packetDecoder.reset()
    }

    private fun processAudioBuffer(buffer: ShortArray, count: Int) {
        if (attendancePacketAccepted) return
        // Called synchronously from AudioRecorder's single read loop. Keeping this synchronous
        // preserves chunk order and ensures the reused AudioRecord buffer remains unchanged.
        val spectrum = fftAnalyzer.computeMagnitudeSpectrum(buffer, 0, count)
        _spectrumMagnitudes.value = spectrum

        // Measure the carrier tones continuously, including while searching for a preamble.
        // The packet-bit callback below only runs after synchronization, so it cannot drive
        // the dashboard's signal-strength meter during the search phase.
        val liveDecision = goertzelDetector.detectBit(buffer, 0, count, audioConfig)
        _energy0.value = liveDecision.energy0
        _energy1.value = liveDecision.energy1
        _dominantFreq.value = liveDecision.dominantFrequency
        _signalStrength.value = signalStrengthFromEnergy(liveDecision.energy0, liveDecision.energy1)

        bitSynchronizer.processSamples(buffer, count)
    }

    private fun signalStrengthFromEnergy(energy0: Double, energy1: Double): Int {
        val dominantEnergy = maxOf(energy0, energy1)
        return (sqrt(dominantEnergy) * 1000.0).coerceIn(0.0, 100.0).toInt()
    }

    // ---------------------------------------------------------------------------------------------
    // DIAGNOSTIC TESTS (Software Signal Generation)
    // ---------------------------------------------------------------------------------------------

    /**
     * Test 1: Synthesizes a tone at [freqHz] and tests Goertzel detection and FFT spectrum.
     */
    fun runFrequencyTest(freqHz: Double) {
        viewModelScope.launch(Dispatchers.Default) {
            val sampleRate = audioConfig.sampleRate
            val numSamples = audioConfig.samplesPerBit * 4
            val testBuffer = ShortArray(numSamples)

            for (i in 0 until numSamples) {
                val t = i.toDouble() / sampleRate
                val sampleVal = (sin(2.0 * PI * freqHz * t) * 32000.0).toInt()
                testBuffer[i] = sampleVal.toShort()
            }

            val decision = goertzelDetector.detectBit(testBuffer, 0, audioConfig.samplesPerBit, audioConfig)
            val spectrum = fftAnalyzer.computeMagnitudeSpectrum(testBuffer, 0, audioConfig.fftWindowSize)
            _spectrumMagnitudes.value = spectrum

            val resultStr = buildString {
                appendLine("=== FREQUENCY TEST: $freqHz Hz ===")
                appendLine("Samples generated: $numSamples at $sampleRate Hz")
                appendLine("Goertzel Energy @ 18500 Hz: ${"%.6f".format(decision.energy0)}")
                appendLine("Goertzel Energy @ 19200 Hz: ${"%.6f".format(decision.energy1)}")
                appendLine("Dominant Frequency: ${decision.dominantFrequency} Hz (Bit: ${decision.bit})")
                appendLine("Confidence Ratio: ${"%.2f".format(decision.confidence)}")
                appendLine("Exceeds Thresholds (Valid): ${decision.isValid}")
                appendLine(if (decision.isValid) "RESULT: SUCCESS ✓" else "RESULT: WEAK / BELOW THRESHOLD ✗")
            }
            _testOutput.value = resultStr
        }
    }

    /**
     * Test 2: Synthesizes an alternating bit sequence ("0101010101010101") and verifies detection.
     */
    fun runAlternatingBitTest() {
        viewModelScope.launch(Dispatchers.Default) {
            val pattern = "0101010101010101"
            val sampleRate = audioConfig.sampleRate
            val samplesPerBit = audioConfig.samplesPerBit
            val totalSamples = samplesPerBit * pattern.length
            val testBuffer = ShortArray(totalSamples)

            for (bitIdx in pattern.indices) {
                val bit = pattern[bitIdx] - '0'
                val freq = if (bit == 1) audioConfig.freq1 else audioConfig.freq0
                val start = bitIdx * samplesPerBit
                for (s in 0 until samplesPerBit) {
                    val t = s.toDouble() / sampleRate
                    val sampleVal = (sin(2.0 * PI * freq * t) * 32000.0).toInt()
                    testBuffer[start + s] = sampleVal.toShort()
                }
            }

            val detectedBits = StringBuilder()
            for (bitIdx in pattern.indices) {
                val start = bitIdx * samplesPerBit
                val decision = goertzelDetector.detectBit(testBuffer, start, samplesPerBit, audioConfig)
                detectedBits.append(decision.bit)
            }

            val matches = pattern == detectedBits.toString()
            val resultStr = buildString {
                appendLine("=== ALTERNATING BIT TEST ===")
                appendLine("Transmitted: $pattern")
                appendLine("Detected:    $detectedBits")
                appendLine("Matches:     $matches")
                appendLine(if (matches) "RESULT: SUCCESS ✓" else "RESULT: MISMATCH ✗")
            }
            _testOutput.value = resultStr
        }
    }

    /**
     * Test 3 & 4: Generates a complete acoustic packet for [message] (e.g. "HELLO" or "ATTENDANCE_PRESENT")
     * and processes it through the entire receiver pipeline.
     */
    fun runPacketReceptionTest(message: String) {
        viewModelScope.launch(Dispatchers.Default) {
            val packetAudio = generateTestPacketAudio(message)

            // Reset synchronizer and decoder
            bitSynchronizer.reset()
            packetDecoder.reset()

            // Feed samples through pipeline
            val chunkSize = 1024
            var offset = 0
            while (offset < packetAudio.size) {
                val count = minOf(chunkSize, packetAudio.size - offset)
                val chunk = ShortArray(count)
                System.arraycopy(packetAudio, offset, chunk, 0, count)
                bitSynchronizer.processSamples(chunk, count)
                offset += count
            }

            val result = _lastDecodeResult.value
            val resultStr = buildString {
                appendLine("=== PACKET RECEPTION TEST: \"$message\" ===")
                appendLine("Synthesized audio duration: ${packetAudio.size / 48000.0 * 1000.0} ms")
                when (result) {
                    is PacketDecoder.DecodeResult.Success -> {
                        appendLine("STATUS: PACKET DECODED SUCCESSFULLY ✓")
                        appendLine("Message: \"${result.message}\"")
                        appendLine("CRC Valid: true (0x${result.calculatedCrc.toString(16).uppercase()})")
                        appendLine("Total Bits: ${result.totalBits}")
                    }
                    is PacketDecoder.DecodeResult.Failure -> {
                        appendLine("STATUS: FAILED ✗")
                        appendLine("Reason: ${result.reason}")
                    }
                    null -> {
                        appendLine("STATUS: NO PACKET RECOGNIZED ✗")
                    }
                }
            }
            _testOutput.value = resultStr
        }
    }

    /**
     * Synthesizes audio for: PREAMBLE + SYNC WORD + HEADER + PAYLOAD + CRC
     */
    private fun generateTestPacketAudio(message: String): ShortArray {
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
        // Preamble
        for (c in ProtocolConfig.PREAMBLE) bitList.add(c - '0')
        // Sync Word
        for (c in ProtocolConfig.SYNC_WORD) bitList.add(c - '0')
        // Header
        bitList.addAll(PacketDecoder.bytesToBits(headerBytes))
        // Payload
        bitList.addAll(PacketDecoder.bytesToBits(payloadBytes))
        // CRC
        bitList.addAll(PacketDecoder.bytesToBits(crcBytes))

        val samplesPerBit = audioConfig.samplesPerBit
        val sampleRate = audioConfig.sampleRate
        val totalSamples = bitList.size * samplesPerBit
        val audio = ShortArray(totalSamples)

        for (bitIdx in bitList.indices) {
            val bit = bitList[bitIdx]
            val freq = if (bit == 1) audioConfig.freq1 else audioConfig.freq0
            val start = bitIdx * samplesPerBit
            for (s in 0 until samplesPerBit) {
                val t = s.toDouble() / sampleRate
                val sampleVal = (sin(2.0 * PI * freq * t) * 32000.0).toInt()
                audio[start + s] = sampleVal.toShort()
            }
        }
        return audio
    }

    override fun onCleared() {
        super.onCleared()
        stopListening()
    }
}
