package com.safi.autodialer

import android.content.Context
import android.content.SharedPreferences

data class DialConfig(
    val countryCode: String = "+92",
    val stripCountryCode: Boolean = false,
    val prependCountryCode: Boolean = false,
    val targetButtonText: String = "Send",
    val phoneInputHint: String = "",
    val stepDelayMs: Long = 1200L,
    val betweenNumbersDelayMs: Long = 3500L,
    val jitterMs: Long = 600L,
    val vibrateOnCaptcha: Boolean = true,
    val autoSkipRateLimit: Boolean = true
)

class NumberQueueManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("safi_auto_dialer_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_NUMBERS = "saved_numbers"
        private const val KEY_LAST_INDEX = "last_index"
        private const val KEY_STEP_DELAY = "saved_step_delay"
        private const val KEY_BETWEEN_DELAY = "saved_between_delay"
        private const val KEY_JITTER = "saved_jitter"
    }

    fun parseNumbers(rawText: String, config: DialConfig): List<String> {
        val codeDigits = config.countryCode.filter { it.isDigit() }
        return rawText
            .split(Regex("[\\r\\n,;\\s]+"))
            .map { it.trim().replace(Regex("[^0-9+]"), "") }
            .filter { it.length >= 6 }
            .map { number ->
                var cleaned = number
                if (config.stripCountryCode && codeDigits.isNotEmpty()) {
                    if (cleaned.startsWith("+$codeDigits")) {
                        cleaned = cleaned.removePrefix("+$codeDigits")
                    } else if (cleaned.startsWith(codeDigits) && cleaned.length > codeDigits.length + 5) {
                        cleaned = cleaned.removePrefix(codeDigits)
                    }
                } else if (config.prependCountryCode && config.countryCode.isNotBlank()) {
                    if (!cleaned.startsWith("+")) {
                        cleaned = "${config.countryCode.trim()}$cleaned"
                    }
                }
                cleaned
            }
            .distinct()
    }

    fun saveSession(numbers: List<String>, lastIndex: Int) {
        prefs.edit()
            .putString(KEY_NUMBERS, numbers.joinToString("\n"))
            .putInt(KEY_LAST_INDEX, lastIndex)
            .apply()
    }

    fun saveIndex(lastIndex: Int) {
        prefs.edit().putInt(KEY_LAST_INDEX, lastIndex).apply()
    }

    fun loadNumbers(): List<String> {
        val saved = prefs.getString(KEY_NUMBERS, "") ?: ""
        return if (saved.isBlank()) emptyList() else saved.split("\n").filter { it.isNotBlank() }
    }

    fun loadLastIndex(): Int {
        return prefs.getInt(KEY_LAST_INDEX, 0)
    }

    fun saveStepDelay(value: String) {
        prefs.edit().putString(KEY_STEP_DELAY, value).apply()
    }

    fun loadStepDelay(): String {
        return prefs.getString(KEY_STEP_DELAY, "1200") ?: "1200"
    }

    fun saveBetweenDelay(value: String) {
        prefs.edit().putString(KEY_BETWEEN_DELAY, value).apply()
    }

    fun loadBetweenDelay(): String {
        return prefs.getString(KEY_BETWEEN_DELAY, "3500") ?: "3500"
    }

    fun saveJitter(value: String) {
        prefs.edit().putString(KEY_JITTER, value).apply()
    }

    fun loadJitter(): String {
        return prefs.getString(KEY_JITTER, "600") ?: "600"
    }

    fun clearSession() {
        prefs.edit().remove(KEY_NUMBERS).remove(KEY_LAST_INDEX).apply()
    }
}
