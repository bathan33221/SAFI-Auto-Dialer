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
        // Yahan apna Google Apps Script Web App URL paste karein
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
                val fullUrl = "$SERVER_URL?action=request&username=$u&name=$n&device_id=$d"

                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val code = conn.responseCode
                val body = if (code in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                }
                conn.disconnect()

                val json = JSONObject(body)
                AccessResult(
                    status = json.optString("status", "error"),
                    message = json.optString("message", "Unknown response")
                )
            } catch (e: Exception) {
                AccessResult("error", "Server connect nahi hua: ${e.message ?: "check internet"}")
            }
        }
    }
}
