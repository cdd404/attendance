package com.acoustic.receiver.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.acoustic.receiver.MainActivity
import com.acoustic.receiver.crypto.CryptoManager
import com.acoustic.receiver.databinding.FragmentLoginBinding
import com.acoustic.receiver.network.AttendanceApiClient
import com.acoustic.receiver.network.SessionManager
import kotlinx.coroutines.launch

class LoginFragment : Fragment() {

    private var _binding: FragmentLoginBinding? = null
    private val binding get() = _binding!!

    private lateinit var sessionManager: SessionManager
    private lateinit var apiClient: AttendanceApiClient
    private lateinit var cryptoManager: CryptoManager

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoginBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val context = requireContext()
        sessionManager = SessionManager(context)
        apiClient = AttendanceApiClient(sessionManager)
        cryptoManager = CryptoManager(context)

        binding.etBackendUrl.setText(sessionManager.baseUrl)

        setupQuickFillButtons()
        setupLoginButton()
    }

    private fun setupQuickFillButtons() {
        // Student preset
        binding.btnFillStudent.setOnClickListener {
            binding.etUserId.setText("1CE24IC002")
            binding.etEmail.setText("student@acoustic.edu")
            binding.etPassword.setText("Student@123")
        }

        // Employee preset
        binding.btnFillEmployee.setOnClickListener {
            binding.etUserId.setText("EMP001")
            binding.etEmail.setText("employee@acoustic.corp")
            binding.etPassword.setText("Employee@123")
        }

        // Worker preset
        binding.btnFillWorker.setOnClickListener {
            binding.etUserId.setText("WRK001")
            binding.etEmail.setText("worker@acoustic.factory")
            binding.etPassword.setText("Worker@123")
        }
    }

    private fun setupLoginButton() {
        binding.btnLogin.setOnClickListener {
            val userId = binding.etUserId.text?.toString()?.trim().orEmpty()
            val email = binding.etEmail.text?.toString()?.trim().orEmpty()
            val password = binding.etPassword.text?.toString().orEmpty()
            val backendUrl = binding.etBackendUrl.text?.toString()?.trim().orEmpty()

            if (userId.isEmpty() || email.isEmpty() || password.isEmpty()) {
                showError("Please enter your Registered ID, Email, and Password.")
                return@setOnClickListener
            }

            if (backendUrl.isNotEmpty()) {
                sessionManager.baseUrl = backendUrl
            }

            performLogin(userId, email, password)
        }
    }

    private fun performLogin(userId: String, email: String, password: String) {
        setLoading(true)
        binding.tvLoginError.visibility = View.GONE

        lifecycleScope.launch {
            val result = apiClient.login(userId, email, password)
            if (result.isSuccess) {
                val loginData = result.getOrThrow()
                // Automatic Public/Private Key Pair check and generation
                handleAutomaticKeyRegistration(loginData.user.userId, loginData.user.hasRegisteredKey)
            } else {
                setLoading(false)
                val errorMsg = result.exceptionOrNull()?.message ?: "Login failed"
                showError(errorMsg)
            }
        }
    }

    private suspend fun handleAutomaticKeyRegistration(userId: String, alreadyRegisteredOnBackend: Boolean) {
        val hasLocalKey = cryptoManager.hasKeyPair(userId)
        android.util.Log.i("LoginFragment", "Key registration check for $userId: backendHasKey=$alreadyRegisteredOnBackend, localKeystoreHasKey=$hasLocalKey")

        // Always export the current Keystore public key and upload with overwrite=true.
        // This ensures that even if the app was reinstalled (new Keystore key pair),
        // Firestore always has the key that matches the device's current private key.
        android.util.Log.i("LoginFragment", "Syncing Keystore public key for $userId to backend (overwrite=true)...")
        val pubKeyPem = cryptoManager.exportPublicKeyPem(userId)
        val pubKeyFp = cryptoManager.getPublicKeyFingerprint(userId)
        android.util.Log.i("LoginFragment", "Local Keystore PubKey fingerprint for $userId: $pubKeyFp")

        val regResult = apiClient.registerPublicKey(pubKeyPem, overwrite = true)
        if (regResult.isSuccess) {
            android.util.Log.i("LoginFragment", "Public key synced to backend for $userId (overwrite=true)")
            sessionManager.hasRegisteredKey = true
        } else {
            val err = regResult.exceptionOrNull()?.message
            android.util.Log.e("LoginFragment", "Public key sync failed for $userId: $err")
            if (err?.contains("already registered", ignoreCase = true) == true) {
                sessionManager.hasRegisteredKey = true
            } else {
                Toast.makeText(
                    context,
                    "Key sync failed: $err",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        // Ensure local Keystore has a key pair (generates if missing on this device)
        if (!hasLocalKey) {
            android.util.Log.i("LoginFragment", "Generating local Keystore key pair for user $userId")
            cryptoManager.getOrCreateKeyPair(userId)
        }

        setLoading(false)
        (activity as? MainActivity)?.onUserLoggedIn()
    }

    private fun setLoading(loading: Boolean) {
        binding.btnLogin.isEnabled = !loading
        binding.progressLogin.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun showError(msg: String) {
        binding.tvLoginError.text = msg
        binding.tvLoginError.visibility = View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
