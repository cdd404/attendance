package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.acoustic.receiver.MainActivity
import com.acoustic.receiver.crypto.BiometricAuthHelper
import com.acoustic.receiver.crypto.CryptoManager
import com.acoustic.receiver.databinding.FragmentUserDashboardBinding
import com.acoustic.receiver.network.AttendanceApiClient
import com.acoustic.receiver.network.ScheduleItem
import com.acoustic.receiver.network.SessionManager
import kotlinx.coroutines.launch
import java.security.Signature

class UserDashboardFragment : Fragment() {

    private var _binding: FragmentUserDashboardBinding? = null
    private val binding get() = _binding!!

    private lateinit var sessionManager: SessionManager
    private lateinit var apiClient: AttendanceApiClient
    private lateinit var cryptoManager: CryptoManager
    private lateinit var biometricHelper: BiometricAuthHelper
    private lateinit var scheduleAdapter: ScheduleAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUserDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val context = requireContext()
        sessionManager = SessionManager(context)
        apiClient = AttendanceApiClient(sessionManager)
        cryptoManager = CryptoManager(context)
        biometricHelper = BiometricAuthHelper(requireActivity())

        setupUserProfile()
        setupRecyclerView()
        setupListeners()

        loadScheduleAndStats()
    }

    private fun setupUserProfile() {
        binding.tvProfileName.text = sessionManager.userName ?: "Registered User"
        binding.tvProfileId.text = "ID: ${sessionManager.userId}"

        val role = sessionManager.accountType.orEmpty().uppercase()
        binding.tvAccountTypeBadge.text = role
        binding.tvDepartmentBadge.text = sessionManager.department ?: "All"

        val hasKey = cryptoManager.hasKeyPair(sessionManager.userId.orEmpty())
        val hasBackend = sessionManager.hasRegisteredKey
        binding.tvKeystoreStatus.text = when {
            hasKey && hasBackend -> "Keystore: Bound & Registered ✓"
            hasKey -> "Keystore: Bound (Syncing...)"
            else -> "Keystore: Pending setup"
        }

        // Tailor heading according to role: periods for students, work shifts for employees/workers
        if (role == "EMPLOYEE" || role == "WORKER") {
            binding.tvScheduleHeading.text = "Today's Work Shifts"
        } else {
            binding.tvScheduleHeading.text = "Today's Academic Periods"
        }
    }

    private fun setupRecyclerView() {
        scheduleAdapter = ScheduleAdapter { sessionItem ->
            onMarkAttendanceClicked(sessionItem)
        }
        binding.recyclerSchedule.layoutManager = LinearLayoutManager(context)
        binding.recyclerSchedule.adapter = scheduleAdapter
    }

    private fun setupListeners() {
        binding.swipeRefresh.setOnRefreshListener {
            loadScheduleAndStats()
        }

        binding.btnRefreshSchedule.setOnClickListener {
            loadScheduleAndStats()
        }

        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Sign Out")
                .setMessage("Are you sure you want to sign out?")
                .setPositiveButton("Sign Out") { _, _ ->
                    sessionManager.clearSession()
                    (activity as? MainActivity)?.onUserLoggedOut()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    fun loadScheduleAndStats() {
        val currentBinding = _binding ?: return
        currentBinding.progressSchedule.visibility = View.VISIBLE
        currentBinding.tvEmptySchedule.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            // Auto-heal / sync public key to backend if not yet registered
            val userId = sessionManager.userId.orEmpty()
            if (userId.isNotEmpty() && !sessionManager.hasRegisteredKey) {
                android.util.Log.i("UserDashboardFragment", "Auto-syncing public key for user $userId to backend...")
                val pubKeyPem = cryptoManager.exportPublicKeyPem(userId)
                val regRes = apiClient.registerPublicKey(pubKeyPem)
                if (regRes.isSuccess || regRes.exceptionOrNull()?.message?.contains("already registered", true) == true) {
                    sessionManager.hasRegisteredKey = true
                    _binding?.tvKeystoreStatus?.text = "Keystore: Bound & Registered ✓"
                    android.util.Log.i("UserDashboardFragment", "Public key auto-synced successfully for user $userId")
                } else {
                    android.util.Log.w("UserDashboardFragment", "Public key auto-sync failed: ${regRes.exceptionOrNull()?.message}")
                }
            }

            val result = apiClient.getSchedule()
            val b = _binding ?: return@launch
            b.swipeRefresh.isRefreshing = false
            b.progressSchedule.visibility = View.GONE

            if (result.isSuccess) {
                val data = result.getOrThrow()
                b.tvAttendancePercentage.text = "${data.attendancePercentage}%"
                b.progressAttendance.progress = data.attendancePercentage.toInt()

                if (data.schedule.isEmpty()) {
                    b.tvEmptySchedule.visibility = View.VISIBLE
                } else {
                    b.tvEmptySchedule.visibility = View.GONE
                }
                scheduleAdapter.submitList(data.schedule)
            } else {
                val error = result.exceptionOrNull()?.message ?: "Failed to load schedule"
                context?.let { ctx ->
                    Toast.makeText(ctx, error, Toast.LENGTH_SHORT).show()
                }
                b.tvEmptySchedule.visibility = View.VISIBLE
            }
        }
    }

    private fun onMarkAttendanceClicked(item: ScheduleItem) {
        val mainActivity = activity as? MainActivity ?: return

        // 1. Verify Microphone Permission
        if (!mainActivity.checkAndRequestPermission()) {
            Toast.makeText(context, "Microphone permission is required to listen for the acoustic signal", Toast.LENGTH_LONG).show()
            return
        }

        // 2. Prepare Keystore Signature for Biometric CryptoObject binding
        val userId = sessionManager.userId.orEmpty()
        val signatureToAuthorize: Signature? = try {
            cryptoManager.initSignature(userId)
        } catch (e: Exception) {
            Toast.makeText(context, "Crypto Keystore error: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }

        // 3. Biometric Prompt
        biometricHelper.authenticate(
            title = "Biometric Attendance Authorization",
            subtitle = "Authorize ECDSA signing for ${item.title}",
            description = "Authenticate using fingerprint or biometric recognition to begin acoustic reception.",
            signatureToAuthorize = signatureToAuthorize
        ) { authResult ->
            when (authResult) {
                is BiometricAuthHelper.AuthResult.Success -> {
                    Toast.makeText(context, "Biometric authentication verified ✓", Toast.LENGTH_SHORT).show()
                    // 4. Start listening screen with authorized signature
                    mainActivity.startAcousticListening(
                        sessionId = item.sessionId,
                        sessionTitle = item.title,
                        classId = item.classId,
                        expiresAtMs = item.expiresAtMs,
                        authorizedSignature = authResult.authorizedSignature
                    )
                }
                is BiometricAuthHelper.AuthResult.Failure -> {
                    Toast.makeText(context, authResult.message, Toast.LENGTH_SHORT).show()
                }
                is BiometricAuthHelper.AuthResult.Error -> {
                    Toast.makeText(context, "Biometric error (${authResult.errorCode}): ${authResult.errString}", Toast.LENGTH_LONG).show()
                }
                is BiometricAuthHelper.AuthResult.Cancelled -> {
                    Toast.makeText(context, "Attendance authorization cancelled", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
