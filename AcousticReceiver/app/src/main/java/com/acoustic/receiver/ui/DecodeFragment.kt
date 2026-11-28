package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.acoustic.receiver.R
import com.acoustic.receiver.databinding.FragmentDecodeBinding
import com.acoustic.receiver.decoder.PacketDecoder
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import kotlinx.coroutines.launch

class DecodeFragment : Fragment() {

    private var _binding: FragmentDecodeBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ReceiverViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDecodeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        observeViewModel()
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.decodeStatus.collect { status ->
                        binding.tvDecodeState.text = status
                    }
                }

                launch {
                    viewModel.preambleDetected.collect { detected ->
                        binding.tvPreambleStatus.text = if (detected) "DETECTED ✓" else "SEARCHING…"
                        binding.tvPreambleStatus.setTextColor(
                            ContextCompat.getColor(
                                requireContext(),
                                if (detected) R.color.success else R.color.text_hint
                            )
                        )
                    }
                }

                launch {
                    viewModel.syncWordDetected.collect { detected ->
                        binding.tvSyncWordStatus.text = if (detected) "SYNCHRONIZED ✓" else "WAITING…"
                        binding.tvSyncWordStatus.setTextColor(
                            ContextCompat.getColor(
                                requireContext(),
                                if (detected) R.color.success else R.color.text_hint
                            )
                        )
                    }
                }

                launch {
                    viewModel.lastDecodeResult.collect { result ->
                        when (result) {
                            is PacketDecoder.DecodeResult.Success -> {
                                binding.tvHeaderStatus.text = "v${result.header.version}, Type: ${result.header.type}, Len: ${result.header.payloadLength}"
                                binding.tvCrcStatus.text = "0x${result.calculatedCrc.toString(16).uppercase().padStart(4, '0')} (OK)"
                                binding.tvCrcStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.success))

                                binding.tvDecodedMessage.text = result.message
                                binding.tvDecodedMessage.setTextColor(ContextCompat.getColor(requireContext(), R.color.success))

                                binding.tvPayloadLength.text = "${result.payloadBytes.size} bytes"
                                binding.tvBitCount.text = "${result.totalBits} bits"
                                binding.tvCrcResult.text = getString(R.string.crc_valid)
                                binding.tvCrcResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.success))
                                binding.tvReceptionTime.text = result.formattedTime
                                binding.pbPacketProgress.progress = 100
                            }
                            is PacketDecoder.DecodeResult.Failure -> {
                                result.header?.let { header ->
                                    binding.tvHeaderStatus.text = "v${header.version}, Type: ${header.type}, Len: ${header.payloadLength}"
                                }
                                binding.tvCrcStatus.text = "FAILED"
                                binding.tvCrcStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.error))

                                binding.tvDecodedMessage.text = "— Error: ${result.reason} —"
                                binding.tvDecodedMessage.setTextColor(ContextCompat.getColor(requireContext(), R.color.error))

                                binding.tvCrcResult.text = getString(R.string.crc_invalid)
                                binding.tvCrcResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.error))
                                binding.pbPacketProgress.progress = 0
                            }
                            null -> {
                                binding.tvHeaderStatus.text = "—"
                                binding.tvCrcStatus.text = "—"
                                binding.tvDecodedMessage.text = "— Awaiting valid packet —"
                                binding.tvDecodedMessage.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_hint))
                                binding.tvPayloadLength.text = "—"
                                binding.tvBitCount.text = "—"
                                binding.tvCrcResult.text = "—"
                                binding.tvReceptionTime.text = "—"
                                binding.pbPacketProgress.progress = 0
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
