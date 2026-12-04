package com.a1drain.scratchpad

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String
)

class AuthManager(context: Context) {
    companion object {
        // Supabase project URL and publishable key. These are public client values;
        // authorization is enforced by Supabase Auth and Row Level Security.
        private const val SUPABASE_URL = "https://abgrvsnwjvigtuqwhssa.supabase.co"
        private const val SUPABASE_KEY = "sb_publishable_RR_c6sYHy5o-lgSYDCMuzg_CcPUVdGB"
        private const val PREFS = "a1_auth"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentSession(): AuthSession? {
        val access = prefs.getString("access_token", null) ?: return null
        val refresh = prefs.getString("refresh_token", null) ?: return null
        val userId = prefs.getString("user_id", null) ?: return null
        return AuthSession(access, refresh, userId, prefs.getString("email", "").orEmpty())
    }

    fun clearSession() {
        prefs.edit().clear().apply()
    }

    fun signIn(email: String, password: String): AuthSession {
        val json = request(
            "/auth/v1/token?grant_type=password",
            "POST",
            JSONObject().put("email", email).put("password", password),
            null
        )
        return saveSession(json)
    }

    fun signUp(email: String, password: String): AuthSession? {
        val json = request(
            "/auth/v1/signup",
            "POST",
            JSONObject().put("email", email).put("password", password),
            null
        )
        val access = json.optString("access_token")
        if (access.isBlank()) return null
        return saveSession(json)
    }

    fun restoreSession(): AuthSession? {
        val old = currentSession() ?: return null
        return try {
            val user = request("/auth/v1/user", "GET", null, old.accessToken)
            val id = user.optString("id")
            if (id.isBlank()) throw IllegalStateException("Supabase returned no user ID.")
            val refreshed = old.copy(
                userId = id,
                email = user.optString("email", old.email)
            )
            prefs.edit().putString("user_id", refreshed.userId)
                .putString("email", refreshed.email).apply()
            refreshed
        } catch (_: Exception) {
            try {
                val json = request(
                    "/auth/v1/token?grant_type=refresh_token",
                    "POST",
                    JSONObject().put("refresh_token", old.refreshToken),
                    null
                )
                saveSession(json)
            } catch (_: Exception) {
                clearSession()
                null
            }
        }
    }

    private fun saveSession(json: JSONObject): AuthSession {
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token")
        val user = json.optJSONObject("user")
            ?: throw IllegalStateException("Supabase did not return a user record.")
        val id = user.optString("id")
        if (access.isBlank() || refresh.isBlank() || id.isBlank()) {
            throw IllegalStateException("Supabase did not return a complete login session.")
        }
        val email = user.optString("email")
        prefs.edit().putString("access_token", access)
            .putString("refresh_token", refresh)
            .putString("user_id", id)
            .putString("email", email)
            .apply()
        return AuthSession(access, refresh, id, email)
    }

    private fun request(
        path: String,
        method: String,
        body: JSONObject?,
        bearer: String?
    ): JSONObject {
        val connection = (URL(SUPABASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", SUPABASE_KEY)
            setRequestProperty("Accept", "application/json")
            if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val message = try {
                    JSONObject(response).optString("msg")
                        .ifBlank { JSONObject(response).optString("message") }
                        .ifBlank { JSONObject(response).optString("error_description") }
                        .ifBlank { "Supabase request failed (HTTP $status)." }
                } catch (_: Exception) {
                    "Supabase request failed (HTTP $status)."
                }
                throw IllegalStateException(message)
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }
}
