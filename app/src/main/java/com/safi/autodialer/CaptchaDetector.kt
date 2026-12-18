package com.safi.autodialer

import android.view.accessibility.AccessibilityNodeInfo

object CaptchaDetector {

    private const val MAX_DEPTH = 25

    private val captchaKeywords = listOf(
        "captcha",
        "recaptcha",
        "verify you are human",
        "security verification",
        "complete the puzzle",
        "drag the slider",
        "human verification",
        "i'm not a robot",
        "select all images"
    )

    private val errorSkipKeywords = listOf(
        "too many attempts",
        "invalid number",
        "try again later",
        "maximum number of attempts",
        "temporarily blocked",
        "please enter a valid phone"
    )

    private val otpScreenKeywords = listOf(
        "enter 4-digit code",
        "enter 6-digit code",
        "enter code",
        "verification code",
        "we sent a code",
        "code sent to",
        "resend code",
        "sms code",
        "enter the code",
        "verify your phone"
    )

    fun hasCaptcha(root: AccessibilityNodeInfo?): Boolean {
        return try {
            containsAnyKeyword(root, captchaKeywords, 0)
        } catch (_: Exception) {
            false
        }
    }

    fun hasRateLimitOrError(root: AccessibilityNodeInfo?): Boolean {
        return try {
            containsAnyKeyword(root, errorSkipKeywords, 0)
        } catch (_: Exception) {
            false
        }
    }

    fun hasOtpScreen(root: AccessibilityNodeInfo?): Boolean {
        return try {
            containsAnyKeyword(root, otpScreenKeywords, 0)
        } catch (_: Exception) {
            false
        }
    }

    private fun containsAnyKeyword(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        depth: Int
    ): Boolean {
        if (node == null || depth > MAX_DEPTH) return false

        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val viewId = node.viewIdResourceName?.lowercase() ?: ""

        if (keywords.any { kw ->
                text.contains(kw) || desc.contains(kw) || viewId.contains(kw)
            }
        ) {
            return true
        }

        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }

        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            if (containsAnyKeyword(child, keywords, depth + 1)) {
                return true
            }
        }

        return false
    }
}
