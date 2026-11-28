package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.acoustic.receiver.MainActivity
import com.acoustic.receiver.R
import com.acoustic.receiver.databinding.FragmentAttendanceResultBinding

class AttendanceResultFragment : Fragment() {

    private var _binding: FragmentAttendanceResultBinding? = null
    private val binding get() = _binding!!

    companion object {
        private const val ARG_SUCCESS = "is_success"
        private const val ARG_USER_ID = "user_id"
        private const val ARG_PERIOD_SHIFT = "period_or_shift"
        private const val ARG_TIMESTAMP = "timestamp"
        private const val ARG_ERROR = "error_message"

        fun newInstance(
            isSuccess: Boolean,
            userId: String,
            periodOrShift: String,
            timestamp: String,
            errorMessage: String? = null
        ): AttendanceResultFragment {
            return AttendanceResultFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SUCCESS, isSuccess)
                    putString(ARG_USER_ID, userId)
                    putString(ARG_PERIOD_SHIFT, periodOrShift)
                    putString(ARG_TIMESTAMP, timestamp)
                    putString(ARG_ERROR, errorMessage)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAttendanceResultBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val isSuccess = arguments?.getBoolean(ARG_SUCCESS, false) ?: false
        val userId = arguments?.getString(ARG_USER_ID, "").orEmpty()
        val periodOrShift = arguments?.getString(ARG_PERIOD_SHIFT, "").orEmpty()
        val timestamp = arguments?.getString(ARG_TIMESTAMP, "").orEmpty()
        val errorMessage = arguments?.getString(ARG_ERROR)

        val context = requireContext()

        binding.tvResUserId.text = userId
        binding.tvResPeriodShift.text = periodOrShift

        if (isSuccess) {
            binding.ivResultIcon.setImageResource(android.R.drawable.checkbox_on_background)
            binding.ivResultIcon.setColorFilter(ContextCompat.getColor(context, R.color.success))
            binding.tvResultTitle.text = "Attendance Marked Successfully"
            binding.tvResultSubtitle.text = "Verified by FastAPI Backend & Recorded in Firestore"
            binding.tvResTimestamp.text = timestamp.replace("T", " ").take(19)
            binding.tvResStatus.text = "VERIFIED ✓"
            binding.tvResStatus.setTextColor(ContextCompat.getColor(context, R.color.success))
            binding.layoutFailureReason.visibility = View.GONE
        } else {
            binding.ivResultIcon.setImageResource(android.R.drawable.ic_delete)
            binding.ivResultIcon.setColorFilter(ContextCompat.getColor(context, R.color.error))
            binding.tvResultTitle.text = "Attendance Verification Failed"
            binding.tvResultSubtitle.text = "Backend validation was not successful"
            binding.tvResTimestamp.text = if (timestamp.isNotBlank()) timestamp.replace("T", " ").take(19) else "N/A"
            binding.tvResStatus.text = "REJECTED ✗"
            binding.tvResStatus.setTextColor(ContextCompat.getColor(context, R.color.error))
            binding.layoutFailureReason.visibility = View.VISIBLE
            binding.tvResReason.text = errorMessage ?: "Verification criteria not met"
        }

        binding.btnReturnDashboard.setOnClickListener {
            (activity as? MainActivity)?.navigateToDashboard()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
