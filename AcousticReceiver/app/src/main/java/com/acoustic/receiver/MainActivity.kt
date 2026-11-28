package com.acoustic.receiver

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.acoustic.receiver.databinding.ActivityMainBinding
import com.acoustic.receiver.network.SessionManager
import com.acoustic.receiver.ui.AttendanceHistoryFragment
import com.acoustic.receiver.ui.AttendanceResultFragment
import com.acoustic.receiver.ui.DiagnosticsFragment
import com.acoustic.receiver.ui.ListeningFragment
import com.acoustic.receiver.ui.LoginFragment
import com.acoustic.receiver.ui.SpectrumFragment
import com.acoustic.receiver.ui.UserDashboardFragment
import com.acoustic.receiver.viewmodel.ReceiverViewModel
import com.google.android.material.snackbar.Snackbar
import java.security.Signature

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: ReceiverViewModel by viewModels()
    private lateinit var sessionManager: SessionManager

    private val loginFragment = LoginFragment()
    private val userDashboardFragment = UserDashboardFragment()
    private val historyFragment = AttendanceHistoryFragment()
    private val spectrumFragment = SpectrumFragment()
    private val diagnosticsFragment = DiagnosticsFragment()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        viewModel.updatePermissionStatus(isGranted)
        if (isGranted) {
            Snackbar.make(
                binding.root,
                getString(R.string.permission_granted_msg),
                Snackbar.LENGTH_SHORT
            ).show()
        } else {
            Snackbar.make(
                binding.root,
                getString(R.string.permission_denied_msg),
                Snackbar.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        sessionManager = SessionManager(this)

        checkInitialPermission()
        setupNavigation()

        if (savedInstanceState == null) {
            if (sessionManager.isLoggedIn) {
                onUserLoggedIn()
            } else {
                onUserLoggedOut()
            }
        }
    }

    private fun checkInitialPermission() {
        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.updatePermissionStatus(hasPermission)
    }

    fun checkAndRequestPermission(): Boolean {
        return when {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED -> {
                viewModel.updatePermissionStatus(true)
                true
            }
            shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) -> {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.permission_rationale_title))
                    .setMessage(getString(R.string.permission_rationale_message))
                    .setPositiveButton(getString(R.string.ok)) { _, _ ->
                        requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
                false
            }
            else -> {
                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                false
            }
        }
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dashboard -> {
                    switchFragment(userDashboardFragment)
                    binding.toolbar.subtitle = "Attendance Dashboard"
                    true
                }
                R.id.nav_history -> {
                    switchFragment(historyFragment)
                    binding.toolbar.subtitle = "Attendance History"
                    true
                }
                R.id.nav_spectrum -> {
                    switchFragment(spectrumFragment)
                    binding.toolbar.subtitle = getString(R.string.nav_spectrum)
                    true
                }
                R.id.nav_diagnostics -> {
                    switchFragment(diagnosticsFragment)
                    binding.toolbar.subtitle = getString(R.string.nav_diagnostics)
                    true
                }
                else -> false
            }
        }
    }

    fun onUserLoggedIn() {
        binding.bottomNav.visibility = View.VISIBLE
        binding.toolbar.subtitle = "Attendance Dashboard"
        binding.bottomNav.selectedItemId = R.id.nav_dashboard
        switchFragment(userDashboardFragment)
    }

    fun onUserLoggedOut() {
        binding.bottomNav.visibility = View.GONE
        binding.toolbar.subtitle = "Sign In"
        switchFragment(loginFragment)
    }

    fun startAcousticListening(
        sessionId: String,
        sessionTitle: String,
        classId: String,
        expiresAtMs: Long,
        authorizedSignature: Signature?
    ) {
        binding.bottomNav.visibility = View.GONE
        binding.toolbar.subtitle = "Acoustic Nonce Reception"
        val fragment = ListeningFragment.newInstance(
            sessionId,
            sessionTitle,
            classId,
            expiresAtMs,
            authorizedSignature
        )
        switchFragment(fragment)
    }

    fun showAttendanceResult(
        isSuccess: Boolean,
        userId: String,
        periodOrShift: String,
        timestamp: String,
        errorMessage: String?
    ) {
        binding.bottomNav.visibility = View.GONE
        binding.toolbar.subtitle = if (isSuccess) "Verification Success" else "Verification Rejected"
        val fragment = AttendanceResultFragment.newInstance(
            isSuccess,
            userId,
            periodOrShift,
            timestamp,
            errorMessage
        )
        switchFragment(fragment)
    }

    fun navigateToDashboard() {
        binding.bottomNav.visibility = View.VISIBLE
        binding.toolbar.subtitle = "Attendance Dashboard"
        binding.bottomNav.selectedItemId = R.id.nav_dashboard
        switchFragment(userDashboardFragment)
    }

    private fun switchFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, fragment)
            .commit()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.stopListening()
    }
}
