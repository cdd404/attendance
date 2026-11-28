package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.acoustic.receiver.MainActivity
import com.acoustic.receiver.R
import com.acoustic.receiver.crypto.CryptoManager
import com.acoustic.receiver.databinding.FragmentListeningBinding
import com.acoustic.receiver.decoder.PacketDecoder
import com.acoustic.receiver.decoder.ProtocolConfig
import com.acoustic.receiver.network.AttendanceApiClient
import com.acoustic.receiver.network.SessionManager
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.security.Signature

class ListeningFragment : Fragment() {

    private var _binding: FragmentListeningBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ReceiverViewModel by activityViewModels()

    private lateinit var sessionManager: SessionManager
    private lateinit var apiClient: AttendanceApiClient
    private lateinit var cryptoManager: CryptoManager

    private var targetSessionId: String = ""
    private var targetSessionTitle: String = ""
    private var targetClassId: String = ""
    private var targetExpiresAtMs: Long = 0L
    private var authorizedSignature: Signature? = null

    private var hasProcessedVerification = false

    companion object {
        private const val ARG_SESSION_ID = "session_id"
        private const val ARG_TITLE = "title"
        private const val ARG_CLASS_ID = "class_id"
        private const val ARG_EXPIRES_AT = "expires_at_ms"

        fun newInstance(
            sessionId: String,
            title: String,
            classId: String,
            expiresAtMs: Long,
            signature: Signature? = null
        ): ListeningFragment {
            return ListeningFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_SESSION_ID, sessionId)
                    putString(ARG_TITLE, title)
                    putString(ARG_CLASS_ID, classId)
                    putLong(ARG_EXPIRES_AT, expiresAtMs)
                }
                this.authorizedSignature = signature
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            targetSessionId = it.getString(ARG_SESSION_ID, "")
            targetSessionTitle = it.getString(ARG_TITLE, "")
            targetClassId = it.getString(ARG_CLASS_ID, "")
            targetExpiresAtMs = it.getLong(ARG_EXPIRES_AT, 0L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentListeningBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val context = requireContext()
        sessionManager = SessionManager(context)
        apiClient = AttendanceApiClient(sessionManager)
        cryptoManager = CryptoManager(context)

        binding.tvListenSessionTitle.text = targetSessionTitle
        binding.tvListenSessionId.text = "Session ID: $targetSessionId"

        binding.btnCancelListen.setOnClickListener {
            viewModel.stopListening()
            (activity as? MainActivity)?.navigateToDashboard()
        }

        // Start listening
        hasProcessedVerification = false
        viewModel.clearResults()
        val started = viewModel.startListening()
        if (!started) {
            Toast.makeText(context, "Could not start microphone receiver", Toast.LENGTH_LONG).show()
        }

        observeViewModel()
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.isListening.collectLatest { listening ->
                        binding.tvMicStatus.text = if (listening) "Microphone Active: Listening" else "Microphone Inactive"
                        binding.listenSpinner.visibility = if (listening) View.VISIBLE else View.GONE
                    }
                }

                launch {
                    viewModel.signalStrength.collectLatest { strength ->
                        binding.barSignalStrength.progress = strength
                    }
                }

                launch {
                    viewModel.dominantFreq.collectLatest { freq ->
                        binding.tvLiveFreq.text = if (freq > 0) "Peak Freq: %,.0f Hz".format(freq) else "Peak Freq: -- Hz"
                    }
                }

                launch {
                    viewModel.sampleRate.collectLatest { rate ->
                        binding.tvSampleRate.text = "Sample Rate: %,d Hz".format(rate)
                    }
                }

                launch {
                    viewModel.recentBits.collectLatest { bits ->
                        binding.tvBitBuffer.text = bits
                    }
                }

                launch {
                    viewModel.preambleDetected.collectLatest { detected ->
                        val context = requireContext()
                        if (detected) {
                            binding.tvIndicatorPreamble.text = "Preamble: DETECTED ✓"
                            binding.tvIndicatorPreamble.setTextColor(ContextCompat.getColor(context, R.color.success))
                            binding.tvStatusNonce.text = "Preamble detected; synchronizing packet..."
                            binding.tvStatusNonce.setTextColor(ContextCompat.getColor(context, R.color.accent))
                        } else {
                            binding.tvIndicatorPreamble.text = "Preamble: Searching"
                            binding.tvIndicatorPreamble.setTextColor(ContextCompat.getColor(context, R.color.text_disabled))
                        }
                    }
                }

                launch {
                    viewModel.syncWordDetected.collectLatest { detected ->
                        val context = requireContext()
                        if (detected) {
                            binding.tvIndicatorSync.text = "Sync Word: DETECTED ✓"
                            binding.tvIndicatorSync.setTextColor(ContextCompat.getColor(context, R.color.success))
                        } else {
                            binding.tvIndicatorSync.text = "Sync Word: Waiting"
                            binding.tvIndicatorSync.setTextColor(ContextCompat.getColor(context, R.color.text_disabled))
                        }
                    }
                }

                launch {
                    viewModel.lastDecodeResult.collectLatest { result ->
                        if (result is PacketDecoder.DecodeResult.Success && !hasProcessedVerification) {
                            handleDecodedPacket(result)
                        } else if (result is PacketDecoder.DecodeResult.Failure) {
                            binding.tvStatusNonce.text = "CRC Mismatch: retrying reception..."
                            binding.tvStatusNonce.setTextColor(ContextCompat.getColor(requireContext(), R.color.warning))
                        }
                    }
                }
            }
        }
    }

    private fun handleDecodedPacket(success: PacketDecoder.DecodeResult.Success) {
        val nonce = success.decodedNonce
        if (nonce != null && (nonce.length == ProtocolConfig.NONCE_LENGTH_CHARS || nonce.length in 6..128)) {
            hasProcessedVerification = true
            // Stop listening immediately upon decoding the valid nonce
            viewModel.stopListening()

            val context = requireContext()
            binding.tvStatusNonce.text = "Decoded Nonce: $nonce ✓"
            binding.tvStatusNonce.setTextColor(ContextCompat.getColor(context, R.color.success))
            binding.tvStatusBackend.text = "Signing challenge & submitting to FastAPI..."
            binding.tvStatusBackend.setTextColor(ContextCompat.getColor(context, R.color.accent))

            submitAttendanceVerification(nonce)
        }
    }

    private fun submitAttendanceVerification(nonce: String) {
        val userId = sessionManager.userId.orEmpty()
        lifecycleScope.launch {
            try {
                // Ensure device public key is registered on the backend before submitting attendance.
                // Always use overwrite=true so reinstalled apps sync their new Keystore key.
                if (!sessionManager.hasRegisteredKey) {
                    android.util.Log.i("ListeningFragment", "Pre-flight key sync for $userId (overwrite=true)...")
                    binding.tvStatusBackend.text = "Syncing public key with backend..."
                    val pubKeyPem = cryptoManager.exportPublicKeyPem(userId)
                    val pubKeyFp = cryptoManager.getPublicKeyFingerprint(userId)
                    android.util.Log.i("ListeningFragment", "Local Keystore PubKey FP for $userId: $pubKeyFp")
                    val regResult = apiClient.registerPublicKey(pubKeyPem, overwrite = true)
                    if (regResult.isSuccess || regResult.exceptionOrNull()?.message?.contains("already registered", true) == true) {
                        sessionManager.hasRegisteredKey = true
                        android.util.Log.i("ListeningFragment", "Public key synced for $userId")
                    } else {
                        android.util.Log.w("ListeningFragment", "Public key sync notice: ${regResult.exceptionOrNull()?.message}")
                    }
                }

                // Construct canonical message and sign using ECDSA P-256 Keystore private key
                val signatureBase64 = cryptoManager.signChallenge(
                    userId = userId,
                    sessionId = targetSessionId,
                    nonce = nonce,
                    expiresAtMs = targetExpiresAtMs,
                    authorizedSignature = authorizedSignature
                )

                // Submit to backend POST /attendance/verify
                val result = apiClient.verifyAttendance(
                    userId = userId,
                    sessionId = targetSessionId,
                    nonce = nonce,
                    expiresAtMs = targetExpiresAtMs,
                    signature = signatureBase64
                )

                if (result.isSuccess) {
                    val record = result.getOrThrow()
                    (activity as? MainActivity)?.showAttendanceResult(
                        isSuccess = true,
                        userId = record.userId,
                        periodOrShift = record.periodOrShift ?: targetSessionTitle,
                        timestamp = record.timestamp,
                        errorMessage = null
                    )
                } else {
                    val errorDetail = result.exceptionOrNull()?.message ?: "Verification rejected by backend"
                    (activity as? MainActivity)?.showAttendanceResult(
                        isSuccess = false,
                        userId = userId,
                        periodOrShift = targetSessionTitle,
                        timestamp = "",
                        errorMessage = errorDetail
                    )
                }
            } catch (e: Exception) {
                (activity as? MainActivity)?.showAttendanceResult(
                    isSuccess = false,
                    userId = userId,
                    periodOrShift = targetSessionTitle,
                    timestamp = "",
                    errorMessage = "Signing error: ${e.message}"
                )
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        viewModel.stopListening()
        _binding = null
    }
}
