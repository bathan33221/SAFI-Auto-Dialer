package com.safi.autodialer

import android.view.accessibility.AccessibilityNodeInfo

object CaptchaDetector {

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
        return containsAnyKeyword(root, captchaKeywords)
    }

    fun hasRateLimitOrError(root: AccessibilityNodeInfo?): Boolean {
        return containsAnyKeyword(root, errorSkipKeywords)
    }

    fun hasOtpScreen(root: AccessibilityNodeInfo?): Boolean {
        return containsAnyKeyword(root, otpScreenKeywords)
    }

    private fun containsAnyKeyword(node: AccessibilityNodeInfo?, keywords: List<String>): Boolean {
        if (node == null) return false

        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val viewId = node.viewIdResourceName?.lowercase() ?: ""

        if (keywords.any { kw -> text.contains(kw) || desc.contains(kw) || viewId.contains(kw) }) {
            return true
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = containsAnyKeyword(child, keywords)
            child.recycle()
            if (found) return true
        }

        return false
    }
}
