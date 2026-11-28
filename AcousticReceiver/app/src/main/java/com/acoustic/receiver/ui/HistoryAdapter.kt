package com.acoustic.receiver.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.acoustic.receiver.databinding.ItemHistoryBinding
import com.acoustic.receiver.network.AttendanceRecordItem

class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.ViewHolder>() {

    private val items = mutableListOf<AttendanceRecordItem>()

    fun submitList(newItems: List<AttendanceRecordItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(private val binding: ItemHistoryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AttendanceRecordItem) {
            binding.tvHistPeriod.text = if (item.periodOrShift.isNotBlank()) item.periodOrShift else "Attendance Session"
            binding.tvHistTimestamp.text = "Recorded: ${item.timestamp.replace("T", " ").take(19)}"
            binding.tvHistSessionId.text = "Session: ${item.sessionId}"
            binding.tvHistStatus.text = item.verificationStatus.uppercase() + " ✓"
        }
    }
}
