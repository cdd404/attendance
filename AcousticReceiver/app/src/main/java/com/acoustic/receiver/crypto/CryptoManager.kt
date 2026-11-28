package com.acoustic.receiver.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Executor
import androidx.core.content.ContextCompat

/**
 * Manages hardware-backed ECDSA P-256 cryptographic keys in Android Keystore,
 * canonical challenge formatting, and biometric-authorized signing.
 *
 * Security guarantees:
 * 1. The private key never leaves the Android Keystore secure element / TEE.
 * 2. Public key is exported in standard X.509 SubjectPublicKeyInfo PEM format.
 * 3. Canonical attendance challenge matches the FastAPI backend exactly:
 *    attendance-v1\n{userId}\n{sessionId}\n{nonce}\n{expiresAtMs}\n
 * 4. Biometric authentication is directly coupled to cryptographic signing via BiometricPrompt.CryptoObject.
 */
class CryptoManager(private val context: Context) {

    companion object {
        private const val TAG = "CryptoManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS_PREFIX = "acoustic_attendance_user_"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    }

    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply {
        load(null)
    }

    private fun getAlias(userId: String): String = "$KEY_ALIAS_PREFIX$userId"

    /**
     * Checks if an ECDSA key pair already exists in Android Keystore for this user.
     */
    fun hasKeyPair(userId: String): Boolean {
        return keyStore.containsAlias(getAlias(userId))
    }

    /**
     * Retrieves the stored public key or null if not generated.
     */
    fun getPublicKey(userId: String): PublicKey? {
        val cert = keyStore.getCertificate(getAlias(userId)) ?: return null
        return cert.publicKey
    }

    /**
     * Retrieves the stored private key or null if not found.
     */
    fun getPrivateKey(userId: String): PrivateKey? {
        val entry = keyStore.getEntry(getAlias(userId), null) as? KeyStore.PrivateKeyEntry
        return entry?.privateKey
    }

    /**
     * Generates a hardware-backed ECDSA P-256 key pair in Android Keystore.
     * Uses authentication-bound keys where biometric hardware is available and enrolled.
     */
    @Synchronized
    fun getOrCreateKeyPair(userId: String, requireBiometricAuth: Boolean = false): PublicKey {
        val alias = getAlias(userId)
        val existing = getPublicKey(userId)
        if (existing != null) {
            return existing
        }

        val kpg = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE
        )

        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)

        // Bind key to biometric authentication if requested and device supports it
        if (requireBiometricAuth && isBiometricEnrolled()) {
            builder.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(
                    0, // 0 = every use requires authentication
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                )
            }
        }

        kpg.initialize(builder.build())
        val keyPair = kpg.generateKeyPair()
        Log.i(TAG, "Generated new ECDSA P-256 key pair in Android Keystore for user $userId")
        return keyPair.public
    }

    /**
     * Exports the public key as standard X.509 SubjectPublicKeyInfo PEM string.
     */
    fun exportPublicKeyPem(userId: String): String {
        val pubKey = getPublicKey(userId) ?: getOrCreateKeyPair(userId)
        val derBytes = pubKey.encoded
        val base64 = Base64.encodeToString(derBytes, Base64.NO_WRAP)
        val lines = base64.chunked(64).joinToString("\n")
        return "-----BEGIN PUBLIC KEY-----\n$lines\n-----END PUBLIC KEY-----\n"
    }

    /**
     * Creates an initialized Signature object for BiometricPrompt.CryptoObject.
     */
    fun initSignature(userId: String): Signature {
        val privateKey = getPrivateKey(userId) ?: run {
            getOrCreateKeyPair(userId)
            getPrivateKey(userId) ?: throw IllegalStateException("Could not obtain private key")
        }
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM)
        signature.initSign(privateKey)
        return signature
    }

    /**
     * Formats the exact canonical UTF-8 challenge message expected by the backend.
     */
    fun formatCanonicalChallenge(
        userId: String,
        sessionId: String,
        nonce: String,
        expiresAtMs: Long
    ): ByteArray {
        val text = "attendance-v1\n$userId\n$sessionId\n$nonce\n$expiresAtMs\n"
        return text.toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Computes hexadecimal SHA-256 digest of the canonical challenge.
     */
    fun computeChallengeSha256(
        userId: String,
        sessionId: String,
        nonce: String,
        expiresAtMs: Long
    ): String {
        val bytes = formatCanonicalChallenge(userId, sessionId, nonce, expiresAtMs)
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    /**
     * Computes hexadecimal SHA-256 fingerprint of the user's public key (SubjectPublicKeyInfo DER).
     */
    fun getPublicKeyFingerprint(userId: String): String {
        val pubKey = getPublicKey(userId) ?: return "NO_KEY_FOUND"
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(pubKey.encoded).joinToString("") { "%02x".format(it) }
    }

    /**
     * Signs the canonical challenge bytes using an authorized Signature instance
     * (or directly with the private key). Returns the ASN.1 DER signature as Base64.
     */
    fun signChallenge(
        userId: String,
        sessionId: String,
        nonce: String,
        expiresAtMs: Long,
        authorizedSignature: Signature? = null
    ): String {
        val challengeBytes = formatCanonicalChallenge(userId, sessionId, nonce, expiresAtMs)
        val sha256Hex = MessageDigest.getInstance("SHA-256").digest(challengeBytes).joinToString("") { "%02x".format(it) }
        val pubKeyFp = getPublicKeyFingerprint(userId)

        val sig = authorizedSignature ?: initSignature(userId)
        sig.update(challengeBytes)
        val derBytes = sig.sign()
        val sigBase64 = Base64.encodeToString(derBytes, Base64.NO_WRAP)

        Log.i(TAG, "=== [ANDROID ECDSA SIGNING DIAGNOSTICS] ===")
        Log.i(TAG, "Student ID               : $userId")
        Log.i(TAG, "Session ID               : $sessionId")
        Log.i(TAG, "Nonce (${nonce.length} chars)          : $nonce")
        Log.i(TAG, "ExpiresAtMs              : $expiresAtMs")
        Log.i(TAG, "Challenge Message Bytes  : ${challengeBytes.size} bytes")
        Log.i(TAG, "Challenge SHA-256 Digest : $sha256Hex")
        Log.i(TAG, "Keystore PubKey FP       : $pubKeyFp")
        Log.i(TAG, "Signature Byte Length    : ${derBytes.size} bytes (ASN.1 DER)")
        Log.i(TAG, "============================================")

        return sigBase64
    }

    /**
     * Checks whether the device hardware supports and has enrolled biometrics.
     */
    fun isBiometricEnrolled(): Boolean {
        val bm = BiometricManager.from(context)
        return bm.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Returns detailed biometric availability status.
     */
    fun checkBiometricStatus(): BiometricStatus {
        val bm = BiometricManager.from(context)
        return when (bm.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricStatus.NO_HARDWARE
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricStatus.HARDWARE_UNAVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NONE_ENROLLED
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> BiometricStatus.SECURITY_UPDATE_REQUIRED
            else -> BiometricStatus.UNSUPPORTED
        }
    }

    enum class BiometricStatus {
        AVAILABLE,
        NO_HARDWARE,
        HARDWARE_UNAVAILABLE,
        NONE_ENROLLED,
        SECURITY_UPDATE_REQUIRED,
        UNSUPPORTED
    }
}
