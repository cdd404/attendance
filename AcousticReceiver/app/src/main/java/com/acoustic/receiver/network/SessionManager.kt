package com.acoustic.receiver.network

import android.content.Context
import android.content.SharedPreferences

/**
 * Manages the user's authenticated session, access token, and device configuration.
 */
class SessionManager(context: Context) {

    companion object {
        private const val PREF_NAME = "acoustic_attendance_session"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_USER_EMAIL = "user_email"
        private const val KEY_ACCOUNT_TYPE = "account_type"
        private const val KEY_DEPARTMENT = "department"
        private const val KEY_HAS_KEY = "has_registered_key"
        private const val KEY_BASE_URL = "base_url"

        // Production default (Render HTTPS), configurable via gradle property or in-app login UI
        val DEFAULT_BASE_URL: String = com.acoustic.receiver.BuildConfig.DEFAULT_BASE_URL
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    var authToken: String?
        get() = prefs.getString(KEY_AUTH_TOKEN, null)
        set(value) = prefs.edit().putString(KEY_AUTH_TOKEN, value).apply()

    var userId: String?
        get() = prefs.getString(KEY_USER_ID, null)
        set(value) = prefs.edit().putString(KEY_USER_ID, value).apply()

    var userName: String?
        get() = prefs.getString(KEY_USER_NAME, null)
        set(value) = prefs.edit().putString(KEY_USER_NAME, value).apply()

    var userEmail: String?
        get() = prefs.getString(KEY_USER_EMAIL, null)
        set(value) = prefs.edit().putString(KEY_USER_EMAIL, value).apply()

    var accountType: String?
        get() = prefs.getString(KEY_ACCOUNT_TYPE, "student")
        set(value) = prefs.edit().putString(KEY_ACCOUNT_TYPE, value).apply()

    var department: String?
        get() = prefs.getString(KEY_DEPARTMENT, "")
        set(value) = prefs.edit().putString(KEY_DEPARTMENT, value).apply()

    var hasRegisteredKey: Boolean
        get() = prefs.getBoolean(KEY_HAS_KEY, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_KEY, value).apply()

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(value) {
            val sanitized = if (value.endsWith("/")) value.substring(0, value.length - 1) else value
            prefs.edit().putString(KEY_BASE_URL, sanitized).apply()
        }

    val isLoggedIn: Boolean
        get() = !authToken.isNullOrBlank() && !userId.isNullOrBlank()

    fun saveSession(token: String, user: UserProfile) {
        prefs.edit()
            .putString(KEY_AUTH_TOKEN, token)
            .putString(KEY_USER_ID, user.userId)
            .putString(KEY_USER_NAME, user.name)
            .putString(KEY_USER_EMAIL, user.email)
            .putString(KEY_ACCOUNT_TYPE, user.accountType)
            .putString(KEY_DEPARTMENT, user.department)
            .putBoolean(KEY_HAS_KEY, user.hasRegisteredKey)
            .apply()
    }

    fun clearSession() {
        prefs.edit()
            .remove(KEY_AUTH_TOKEN)
            .remove(KEY_USER_ID)
            .remove(KEY_USER_NAME)
            .remove(KEY_USER_EMAIL)
            .remove(KEY_ACCOUNT_TYPE)
            .remove(KEY_DEPARTMENT)
            .remove(KEY_HAS_KEY)
            .apply()
    }
}
