package com.acoustic.receiver.network

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// --- Models ---

data class UserProfile(
    @SerializedName("user_id") val userId: String,
    @SerializedName("email") val email: String,
    @SerializedName("name") val name: String,
    @SerializedName("account_type") val accountType: String,
    @SerializedName("department") val department: String,
    @SerializedName("has_registered_key") val hasRegisteredKey: Boolean,
    @SerializedName("account_status") val accountStatus: String
)

data class LoginResponse(
    @SerializedName("access_token") val accessToken: String,
    @SerializedName("token_type") val tokenType: String,
    @SerializedName("user") val user: UserProfile
)

data class ScheduleItem(
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("title") val title: String,
    @SerializedName("class_id") val classId: String,
    @SerializedName("start_time") val startTime: String,
    @SerializedName("end_time") val endTime: String,
    @SerializedName("expires_at_ms") val expiresAtMs: Long,
    @SerializedName("status") val status: String,
    @SerializedName("can_mark") val canMark: Boolean
)

data class ScheduleResponse(
    @SerializedName("user_id") val userId: String,
    @SerializedName("account_type") val accountType: String,
    @SerializedName("department") val department: String,
    @SerializedName("attendance_percentage") val attendancePercentage: Double,
    @SerializedName("schedule") val schedule: List<ScheduleItem>
)

data class AttendanceRecordItem(
    @SerializedName("user_id") val userId: String,
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("period_or_shift") val periodOrShift: String,
    @SerializedName("timestamp") val timestamp: String,
    @SerializedName("verification_status") val verificationStatus: String
)

data class HistoryResponse(
    @SerializedName("user_id") val userId: String,
    @SerializedName("records") val records: List<AttendanceRecordItem>
)

data class VerifyAttendanceResponse(
    @SerializedName("verified") val verified: Boolean,
    @SerializedName("user_id") val userId: String,
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("period_or_shift") val periodOrShift: String?,
    @SerializedName("verification_status") val verificationStatus: String,
    @SerializedName("timestamp") val timestamp: String
)

data class ApiErrorResponse(
    @SerializedName("detail") val detail: String?
)

/**
 * HTTP client for communicating with the FastAPI attendance backend.
 */
class AttendanceApiClient(private val sessionManager: SessionManager) {

    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun getBaseUrl(): String = sessionManager.baseUrl

    /**
     * Authenticates user against FastAPI backend.
     */
    suspend fun login(
        userId: String,
        email: String,
        password: String
    ): Result<LoginResponse> = withContext(Dispatchers.IO) {
        try {
            val bodyMap = mapOf(
                "user_id" to userId.trim(),
                "email" to email.trim(),
                "password" to password
            )
            val requestBody = gson.toJson(bodyMap).toRequestBody(jsonMedia)
            val request = Request.Builder()
                .url("${getBaseUrl()}/auth/login")
                .post(requestBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseText = response.body?.string().orEmpty()

            if (response.isSuccessful) {
                val loginResponse = gson.fromJson(responseText, LoginResponse::class.java)
                sessionManager.saveSession(loginResponse.accessToken, loginResponse.user)
                Result.success(loginResponse)
            } else {
                val err = parseError(responseText, response.code)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Registers the Android Keystore ECDSA P-256 public key on the backend.
     * When overwrite is true, replaces any existing key in Firestore so that
     * a reinstalled app (new Keystore key pair) stays in sync.
     */
    suspend fun registerPublicKey(
        publicKeyPem: String,
        overwrite: Boolean = true
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val token = sessionManager.authToken ?: return@withContext Result.failure(Exception("Not authenticated"))
        try {
            val bodyMap = mapOf(
                "public_key_pem" to publicKeyPem,
                "overwrite" to overwrite
            )
            val requestBody = gson.toJson(bodyMap).toRequestBody(jsonMedia)
            val request = Request.Builder()
                .url("${getBaseUrl()}/auth/register-key")
                .addHeader("Authorization", "Bearer $token")
                .post(requestBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseText = response.body?.string().orEmpty()

            if (response.isSuccessful || response.code == 409) {
                sessionManager.hasRegisteredKey = true
                android.util.Log.i("AttendanceApiClient", "Public key registered successfully (status=${response.code})")
                Result.success(true)
            } else {
                val err = parseError(responseText, response.code)
                android.util.Log.e("AttendanceApiClient", "Public key registration failed (status=${response.code}): $err")
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Retrieves today's attendance schedule and attendance statistics.
     */
    suspend fun getSchedule(): Result<ScheduleResponse> = withContext(Dispatchers.IO) {
        val token = sessionManager.authToken ?: return@withContext Result.failure(Exception("Not authenticated"))
        try {
            val request = Request.Builder()
                .url("${getBaseUrl()}/attendance/schedule")
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseText = response.body?.string().orEmpty()

            if (response.isSuccessful) {
                val scheduleResponse = gson.fromJson(responseText, ScheduleResponse::class.java)
                Result.success(scheduleResponse)
            } else {
                val err = parseError(responseText, response.code)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Retrieves attendance history records.
     */
    suspend fun getHistory(): Result<HistoryResponse> = withContext(Dispatchers.IO) {
        val token = sessionManager.authToken ?: return@withContext Result.failure(Exception("Not authenticated"))
        try {
            val request = Request.Builder()
                .url("${getBaseUrl()}/attendance/history")
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseText = response.body?.string().orEmpty()

            if (response.isSuccessful) {
                val history = gson.fromJson(responseText, HistoryResponse::class.java)
                Result.success(history)
            } else {
                val err = parseError(responseText, response.code)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Submits the decoded 10-char nonce, session details, and ECDSA signature for backend verification.
     */
    suspend fun verifyAttendance(
        userId: String,
        sessionId: String,
        nonce: String,
        expiresAtMs: Long,
        signature: String
    ): Result<VerifyAttendanceResponse> = withContext(Dispatchers.IO) {
        val token = sessionManager.authToken ?: return@withContext Result.failure(Exception("Not authenticated"))
        try {
            val payload = mapOf(
                "user_id" to userId,
                "session_id" to sessionId,
                "nonce" to nonce,
                "expires_at_ms" to expiresAtMs,
                "signature" to signature
            )
            val requestBody = gson.toJson(payload).toRequestBody(jsonMedia)
            val request = Request.Builder()
                .url("${getBaseUrl()}/attendance/verify")
                .addHeader("Authorization", "Bearer $token")
                .post(requestBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseText = response.body?.string().orEmpty()

            if (response.isSuccessful) {
                val verifyResponse = gson.fromJson(responseText, VerifyAttendanceResponse::class.java)
                Result.success(verifyResponse)
            } else {
                val err = parseError(responseText, response.code)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseError(responseBody: String, statusCode: Int): String {
        return try {
            val err = gson.fromJson(responseBody, ApiErrorResponse::class.java)
            err.detail ?: "Server error (HTTP $statusCode)"
        } catch (_: Exception) {
            "Server error (HTTP $statusCode): $responseBody"
        }
    }
}
