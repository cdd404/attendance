package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.acoustic.receiver.MainActivity
import com.acoustic.receiver.R
import com.acoustic.receiver.databinding.FragmentDashboardBinding
import com.acoustic.receiver.decoder.PacketDecoder
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import kotlinx.coroutines.launch

class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ReceiverViewModel by activityViewModels()
    private var pulseAnimation: AlphaAnimation? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupControls()
        observeViewModel()
    }

    private fun setupControls() {
        binding.btnStartListening.setOnClickListener {
            val activity = requireActivity() as MainActivity
            if (activity.checkAndRequestPermission()) {
                viewModel.startListening()
            }
        }

        binding.btnStopListening.setOnClickListener {
            viewModel.stopListening()
        }

        binding.btnClear.setOnClickListener {
            viewModel.clearResults()
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.isListening.collect { listening ->
                        binding.btnStartListening.isEnabled = !listening
                        binding.btnStopListening.isEnabled = listening
                        if (listening) {
                            startIndicatorPulse()
                        } else {
                            stopIndicatorPulse()
                        }
                    }
                }

                launch {
                    viewModel.receiverStatus.collect { status ->
                        binding.tvStatus.text = status
                        val color = when (status) {
                            "LISTENING" -> ContextCompat.getColor(requireContext(), R.color.accent)
                            "MESSAGE RECEIVED" -> ContextCompat.getColor(requireContext(), R.color.success)
                            "INIT ERROR" -> ContextCompat.getColor(requireContext(), R.color.error)
                            else -> ContextCompat.getColor(requireContext(), R.color.text_primary)
                        }
                        binding.tvStatus.setTextColor(color)
                    }
                }

                launch {
                    viewModel.permissionGranted.collect { granted ->
                        binding.tvPermissionStatus.text = if (granted) {
                            getString(R.string.permission_granted)
                        } else {
                            getString(R.string.permission_denied)
                        }
                        binding.tvPermissionStatus.setTextColor(
                            ContextCompat.getColor(
                                requireContext(),
                                if (granted) R.color.success else R.color.warning
                            )
                        )
                    }
                }

                launch {
                    viewModel.sampleRate.collect { rate ->
                        binding.tvSampleRate.text = "$rate Hz"
                    }
                }

                launch {
                    viewModel.freq0.collect { f0 ->
                        binding.tvFreq0.text = "${f0.toInt()} Hz"
                    }
                }

                launch {
                    viewModel.freq1.collect { f1 ->
                        binding.tvFreq1.text = "${f1.toInt()} Hz"
                    }
                }

                launch {
                    viewModel.signalStrength.collect { strength ->
                        binding.pbSignalStrength.progress = strength
                    }
                }

                launch {
                    viewModel.lastDecodeResult.collect { result ->
                        if (result is PacketDecoder.DecodeResult.Success) {
                            binding.tvLastMessage.text = result.message
                            binding.tvLastTimestamp.text = "Received at ${result.formattedTime}"
                        } else if (result == null) {
                            binding.tvLastMessage.text = getString(R.string.no_message_yet)
                            binding.tvLastTimestamp.text = ""
                        }
                    }
                }
            }
        }
    }

    private fun startIndicatorPulse() {
        binding.listeningIndicator.visibility = View.VISIBLE
        if (pulseAnimation == null) {
            pulseAnimation = AlphaAnimation(1.0f, 0.2f).apply {
                duration = 600
                repeatMode = Animation.REVERSE
                repeatCount = Animation.INFINITE
            }
        }
        binding.listeningIndicator.startAnimation(pulseAnimation)
    }

    private fun stopIndicatorPulse() {
        pulseAnimation?.cancel()
        binding.listeningIndicator.clearAnimation()
        binding.listeningIndicator.visibility = View.INVISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopIndicatorPulse()
        _binding = null
    }
}
