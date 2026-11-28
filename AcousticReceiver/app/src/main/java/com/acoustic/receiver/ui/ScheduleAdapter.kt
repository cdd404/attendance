package com.acoustic.receiver.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.acoustic.receiver.R
import com.acoustic.receiver.databinding.ItemScheduleBinding
import com.acoustic.receiver.network.ScheduleItem

class ScheduleAdapter(
    private val onMarkClick: (ScheduleItem) -> Unit
) : RecyclerView.Adapter<ScheduleAdapter.ViewHolder>() {

    private val items = mutableListOf<ScheduleItem>()

    fun submitList(newItems: List<ScheduleItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemScheduleBinding.inflate(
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

    inner class ViewHolder(private val binding: ItemScheduleBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ScheduleItem) {
            binding.tvSessionTitle.text = item.title
            binding.tvSessionTime.text = "Time: ${item.startTime} – ${item.endTime}"
            binding.tvSessionDept.text = item.classId
            binding.tvSessionStatus.text = item.status

            val context = binding.root.context
            when (item.status.lowercase()) {
                "available" -> {
                    binding.tvSessionStatus.setTextColor(ContextCompat.getColor(context, R.color.success))
                    binding.btnMarkAttendance.isEnabled = true
                    binding.btnMarkAttendance.visibility = android.view.View.VISIBLE
                    binding.btnMarkAttendance.text = "Mark Attendance"
                    binding.btnMarkAttendance.setBackgroundColor(ContextCompat.getColor(context, R.color.success))
                }
                "present" -> {
                    binding.tvSessionStatus.setTextColor(ContextCompat.getColor(context, R.color.accent))
                    binding.btnMarkAttendance.isEnabled = false
                    binding.btnMarkAttendance.visibility = android.view.View.GONE
                }
                else -> { // Expired or closed
                    binding.tvSessionStatus.setTextColor(ContextCompat.getColor(context, R.color.text_disabled))
                    binding.btnMarkAttendance.isEnabled = false
                    binding.btnMarkAttendance.visibility = android.view.View.GONE
                }
            }

            binding.btnMarkAttendance.setOnClickListener {
                if (item.canMark) {
                    onMarkClick(item)
                }
            }
        }
    }
}
