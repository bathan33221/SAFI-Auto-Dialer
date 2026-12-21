package com.safi.autodialer

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class AccessResult(
    val status: String, // "approved", "pending", "rejected", "error"
    val message: String
)

class AccessManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("safi_access_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val SERVER_URL = "https://script.google.com/macros/s/AKfycbxBAiIVPNxqcA2i50zEUqB2I91C-p1qFEsJn6fLW9HAAOcp33_O8e5WF5nVZyOYp7yx/exec"

        private const val KEY_USERNAME = "access_username"
        private const val KEY_NAME = "access_name"
    }

    fun getDeviceId(): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown_device"
    }

    fun getSavedUsername(): String = prefs.getString(KEY_USERNAME, "") ?: ""
    fun getSavedName(): String = prefs.getString(KEY_NAME, "") ?: ""

    fun saveUser(username: String, name: String) {
        prefs.edit()
            .putString(KEY_USERNAME, username.trim().lowercase())
            .putString(KEY_NAME, name.trim())
            .apply()
    }

    fun clearUser() {
        prefs.edit()
            .remove(KEY_USERNAME)
            .remove(KEY_NAME)
            .apply()
    }

    suspend fun requestOrCheckAccess(username: String, name: String): AccessResult {
        return withContext(Dispatchers.IO) {
            try {
                val u = URLEncoder.encode(username.trim().lowercase(), "UTF-8")
                val n = URLEncoder.encode(name.trim(), "UTF-8")
                val d = URLEncoder.encode(getDeviceId(), "UTF-8")
                var currentUrl = "$SERVER_URL?action=request&username=$u&name=$n&device_id=$d"

                var body = ""
                var redirects = 0
                while (redirects < 6) {
                    val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 12000
                        readTimeout = 12000
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }

                    val code = conn.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val nextLocation = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (nextLocation.isNullOrBlank()) {
                            return@withContext AccessResult("error", "Server redirect failed.")
                        }
                        currentUrl = nextLocation
                        redirects++
                        continue
                    }

                    body = if (code in 200..299) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    }
                    conn.disconnect()
                    break
                }

                val trimmed = body.trim()
                if (trimmed.isEmpty()) {
                    return@withContext AccessResult("error", "Empty response from server.")
                }

                if (trimmed.startsWith("<")) {
                    val lower = trimmed.lowercase()
                    val reason = when {
                        lower.contains("sign in") || lower.contains("servicelogin") ->
                            "Server requires Google Sign-In. Set Apps Script deployment 'Who has access' to 'Anyone'."
                        lower.contains("page not found") || lower.contains("sorry, unable to open") ->
                            "Invalid Apps Script URL or deployment removed."
                        else ->
                            "Server returned HTML instead of JSON. Re-deploy Apps Script as a New Version with access set to 'Anyone'."
                    }
                    return@withContext AccessResult("error", reason)
                }

                val json = JSONObject(trimmed)
                AccessResult(
                    status = json.optString("status", "error"),
                    message = json.optString("message", "Unknown response")
                )
            } catch (e: Exception) {
                AccessResult("error", "Could not connect to server: ${e.message ?: "check internet"}")
            }
        }
    }
}
