package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.acoustic.receiver.databinding.FragmentAttendanceHistoryBinding
import com.acoustic.receiver.network.AttendanceApiClient
import com.acoustic.receiver.network.SessionManager
import kotlinx.coroutines.launch

class AttendanceHistoryFragment : Fragment() {

    private var _binding: FragmentAttendanceHistoryBinding? = null
    private val binding get() = _binding!!

    private lateinit var sessionManager: SessionManager
    private lateinit var apiClient: AttendanceApiClient
    private lateinit var historyAdapter: HistoryAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAttendanceHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        sessionManager = SessionManager(requireContext())
        apiClient = AttendanceApiClient(sessionManager)

        historyAdapter = HistoryAdapter()
        binding.recyclerHistory.layoutManager = LinearLayoutManager(context)
        binding.recyclerHistory.adapter = historyAdapter

        binding.swipeHistory.setOnRefreshListener {
            loadHistory()
        }

        loadHistory()
    }

    private fun loadHistory() {
        binding.progressHistory.visibility = View.VISIBLE
        binding.tvEmptyHistory.visibility = View.GONE

        lifecycleScope.launch {
            val result = apiClient.getHistory()
            binding.swipeHistory.isRefreshing = false
            binding.progressHistory.visibility = View.GONE

            if (result.isSuccess) {
                val data = result.getOrThrow()
                if (data.records.isEmpty()) {
                    binding.tvEmptyHistory.visibility = View.VISIBLE
                } else {
                    binding.tvEmptyHistory.visibility = View.GONE
                }
                historyAdapter.submitList(data.records)
            } else {
                val error = result.exceptionOrNull()?.message ?: "Failed to load history"
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                binding.tvEmptyHistory.visibility = View.VISIBLE
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
