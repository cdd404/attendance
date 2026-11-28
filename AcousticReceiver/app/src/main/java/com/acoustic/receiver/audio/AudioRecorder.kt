package com.acoustic.receiver.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Manages low-latency real-time microphone audio capture using Android AudioRecord.
 * Attempts 48 kHz capture first, falling back to lower supported rates if necessary.
 */
class AudioRecorder(
    private var config: AudioConfig = AudioConfig(),
    private val onBufferAvailable: (ShortArray, Int) -> Unit
) {
    companion object {
        private const val TAG = "AudioRecorder"
        // The 18.5/19.2 kHz carriers require a capture rate above 38.4 kHz.
        private val CANDIDATE_SAMPLE_RATES = intArrayOf(48000, 44100)
    }

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null

    /** Called before recording starts so DSP timing uses the rate actually selected by AudioRecord. */
    var onSampleRateSelected: ((Int) -> Unit)? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _actualSampleRate = MutableStateFlow(config.sampleRate)
    val actualSampleRate: StateFlow<Int> = _actualSampleRate.asStateFlow()

    private val _initializationError = MutableStateFlow<String?>(null)
    val initializationError: StateFlow<String?> = _initializationError.asStateFlow()

    /**
     * Starts audio recording on a background IO coroutine.
     * Returns true if successfully initialized and started.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(): Boolean {
        if (_isRecording.value) return true

        val record = initializeAudioRecord()
        if (record == null) {
            _initializationError.value = "Failed to initialize AudioRecord with any supported sample rate."
            Log.e(TAG, "AudioRecord initialization failed.")
            return false
        }

        audioRecord = record
        _initializationError.value = null

        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                _initializationError.value = "AudioRecord failed to start recording."
                release()
                return false
            }
        } catch (e: Exception) {
            _initializationError.value = "Exception starting AudioRecord: ${e.message}"
            release()
            return false
        }

        _isRecording.value = true

        val bufferSize = getValidBufferSize(record.sampleRate)
        recordingJob = scope.launch {
            val audioBuffer = ShortArray(bufferSize)
            while (isActive && _isRecording.value) {
                val readCount = record.read(audioBuffer, 0, bufferSize)
                if (readCount > 0) {
                    onBufferAvailable(audioBuffer, readCount)
                } else if (readCount < 0) {
                    Log.w(TAG, "AudioRecord read error code: $readCount")
                    if (readCount == AudioRecord.ERROR_INVALID_OPERATION || readCount == AudioRecord.ERROR_DEAD_OBJECT) {
                        break
                    }
                }
            }
        }

        Log.i(TAG, "Recording started at ${_actualSampleRate.value} Hz")
        return true
    }

    /**
     * Stops audio recording and releases hardware resources.
     */
    @Synchronized
    fun stop() {
        if (!_isRecording.value) return

        _isRecording.value = false
        recordingJob?.cancel()
        recordingJob = null

        release()
        Log.i(TAG, "Recording stopped and resources released.")
    }

    private fun release() {
        try {
            audioRecord?.apply {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    stop()
                }
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing AudioRecord: ${e.message}")
        } finally {
            audioRecord = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun initializeAudioRecord(): AudioRecord? {
        val sampleRatesToTry = mutableListOf(config.sampleRate)
        for (rate in CANDIDATE_SAMPLE_RATES) {
            if (rate != config.sampleRate && !sampleRatesToTry.contains(rate)) {
                sampleRatesToTry.add(rate)
            }
        }

        for (sampleRate in sampleRatesToTry) {
            val bufferSize = getValidBufferSize(sampleRate)
            if (bufferSize <= 0) continue

            try {
                val record = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    config.channelConfig,
                    config.audioFormat,
                    bufferSize
                )

                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    _actualSampleRate.value = sampleRate
                    onSampleRateSelected?.invoke(sampleRate)
                    return record
                } else {
                    record.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Attempt with sample rate $sampleRate failed: ${e.message}")
            }
        }
        return null
    }

    private fun getValidBufferSize(sampleRate: Int): Int {
        val minSize = AudioRecord.getMinBufferSize(
            sampleRate,
            config.channelConfig,
            config.audioFormat
        )
        if (minSize <= 0) return -1
        // Allocate buffer that is a multiple of minSize and at least 2048 shorts
        return maxOf(minSize * 2, 2048)
    }

    fun updateConfig(newConfig: AudioConfig) {
        val wasRunning = _isRecording.value
        if (wasRunning) {
            stop()
        }
        config = newConfig
        if (wasRunning) {
            start()
        }
    }
}
