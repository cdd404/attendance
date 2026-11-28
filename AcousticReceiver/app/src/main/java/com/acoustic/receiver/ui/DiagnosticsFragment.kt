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
import com.acoustic.receiver.databinding.FragmentDiagnosticsBinding
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import kotlinx.coroutines.launch

class DiagnosticsFragment : Fragment() {

    private var _binding: FragmentDiagnosticsBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ReceiverViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDiagnosticsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupTestButtons()
        observeViewModel()
    }

    private fun setupTestButtons() {
        binding.btnTestFreq0.setOnClickListener {
            binding.tvTestTitle.text = "Test 1A: 18,500 Hz Tone Detection"
            viewModel.runFrequencyTest(18500.0)
        }

        binding.btnTestFreq1.setOnClickListener {
            binding.tvTestTitle.text = "Test 1B: 19,200 Hz Tone Detection"
            viewModel.runFrequencyTest(19200.0)
        }

        binding.btnTestAlternating.setOnClickListener {
            binding.tvTestTitle.text = "Test 2: Alternating Bit Sequence (0101010101010101)"
            viewModel.runAlternatingBitTest()
        }

        binding.btnTestPacket.setOnClickListener {
            binding.tvTestTitle.text = "Test 3: Full Packet Decoding (\"HELLO\")"
            viewModel.runPacketReceptionTest("HELLO")
        }

        binding.btnTestAttendance.setOnClickListener {
            binding.tvTestTitle.text = "Test 4: Attendance Token (\"ATTENDANCE_PRESENT\")"
            viewModel.runPacketReceptionTest("ATTENDANCE_PRESENT")
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.testOutput.collect { output ->
                        binding.tvTestResult.text = output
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
