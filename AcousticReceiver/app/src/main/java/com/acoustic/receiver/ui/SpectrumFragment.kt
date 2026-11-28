package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.acoustic.receiver.databinding.FragmentSpectrumBinding
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import kotlinx.coroutines.launch

class SpectrumFragment : Fragment() {

    private var _binding: FragmentSpectrumBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ReceiverViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSpectrumBinding.inflate(inflater, container, false)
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
                    viewModel.spectrumMagnitudes.collect { spectrum ->
                        if (spectrum.isNotEmpty()) {
                            binding.spectrumView.updateSpectrum(
                                spectrum,
                                viewModel.sampleRate.value,
                                2048,
                                viewModel.freq0.value,
                                viewModel.freq1.value
                            )
                        }
                    }
                }

                launch {
                    viewModel.energy0.collect { e0 ->
                        binding.tvEnergy0.text = "%.6f".format(e0)
                    }
                }

                launch {
                    viewModel.energy1.collect { e1 ->
                        binding.tvEnergy1.text = "%.6f".format(e1)
                    }
                }

                launch {
                    viewModel.dominantFreq.collect { dom ->
                        binding.tvDominantFreq.text = if (dom > 0) {
                            "Dominant: ${dom.toInt()} Hz"
                        } else {
                            "Dominant: —"
                        }
                    }
                }

                launch {
                    viewModel.syncState.collect { state ->
                        binding.tvSyncStatus.text = state
                    }
                }

                launch {
                    viewModel.recentBits.collect { bits ->
                        binding.tvBitBuffer.text = bits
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
