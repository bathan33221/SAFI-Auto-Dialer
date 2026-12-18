package com.safi.autodialer

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.random.Random

enum class RunnerState {
    IDLE,
    RUNNING,
    PAUSED_MANUAL,
    PAUSED_CAPTCHA,
    COMPLETED
}

enum class FlowStep {
    ENTERING_NUMBER,
    WAITING_FOR_OTP,
    RETURNING_BACK
}

data class RunnerStatus(
    val state: RunnerState = RunnerState.IDLE,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val sentCount: Int = 0,
    val captchaCount: Int = 0,
    val skippedCount: Int = 0,
    val lastLog: String = "Ready"
)

class AutoDialAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var queueManager: NumberQueueManager? = null

    private var numberQueue: List<String> = emptyList()
    private var activeConfig: DialConfig = DialConfig()
    private var flowStep: FlowStep = FlowStep.ENTERING_NUMBER
    private var otpWaitChecks: Int = 0

    private val cycleRunnable = Runnable {
        try {
            executeStep()
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                state = RunnerState.PAUSED_MANUAL,
                lastLog = "Safe pause: ${e.message ?: "error"}"
            )
        }
    }

    private val fallbackProceedLabels = listOf(
        "send code",
        "send",
        "next",
        "continue",
        "get code",
        "submit",
        "proceed"
    )

    companion object {
        private const val MAX_DEPTH = 25

        var instance: AutoDialAccessibilityService? = null
            private set

        private val _status = MutableStateFlow(RunnerStatus())
        val status: StateFlow<RunnerStatus> = _status.asStateFlow()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        queueManager = NumberQueueManager(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        instance = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Handler-based loop avoids event spam and ANR hangs
    }

    override fun onInterrupt() {
        pauseManual()
    }

    fun startQueue(numbers: List<String>, startIndex: Int, config: DialConfig) {
        if (numbers.isEmpty()) return
        handler.removeCallbacksAndMessages(null)
        numberQueue = numbers
        activeConfig = config
        flowStep = FlowStep.ENTERING_NUMBER
        otpWaitChecks = 0

        val safeIndex = startIndex.coerceIn(0, numbers.size)
        queueManager?.saveSession(numbers, safeIndex)

        _status.value = RunnerStatus(
            state = RunnerState.RUNNING,
            currentIndex = safeIndex,
            totalCount = numbers.size,
            sentCount = 0,
            captchaCount = 0,
            skippedCount = 0,
            lastLog = "Started at #${safeIndex + 1}"
        )
        scheduleNext(600L)
    }

    fun pauseManual() {
        handler.removeCallbacksAndMessages(null)
        _status.value = _status.value.copy(
            state = RunnerState.PAUSED_MANUAL,
            lastLog = "Paused manually"
        )
    }

    fun resumeQueue() {
        val current = _status.value
        if (current.currentIndex >= numberQueue.size) {
            _status.value = current.copy(state = RunnerState.COMPLETED, lastLog = "Queue completed")
            return
        }
        _status.value = current.copy(
            state = RunnerState.RUNNING,
            lastLog = "Resumed #${current.currentIndex + 1}"
        )
        scheduleNext(700L)
    }

    fun skipCurrent() {
        handler.removeCallbacksAndMessages(null)
        val current = _status.value
        val nextIndex = current.currentIndex + 1
        queueManager?.saveIndex(nextIndex)
        flowStep = FlowStep.ENTERING_NUMBER
        otpWaitChecks = 0

        if (nextIndex >= numberQueue.size) {
            _status.value = current.copy(
                state = RunnerState.COMPLETED,
                currentIndex = nextIndex,
                skippedCount = current.skippedCount + 1,
                lastLog = "Queue finished (Auto-Stopped)"
            )
            return
        }

        _status.value = current.copy(
            currentIndex = nextIndex,
            skippedCount = current.skippedCount + 1,
            lastLog = "Auto-skipped to #${nextIndex + 1}"
        )
        if (current.state == RunnerState.RUNNING) {
            scheduleNext(900L)
        }
    }

    fun stopQueue() {
        handler.removeCallbacksAndMessages(null)
        flowStep = FlowStep.ENTERING_NUMBER
        otpWaitChecks = 0
        _status.value = RunnerStatus(state = RunnerState.IDLE, lastLog = "Stopped")
    }

    private fun scheduleNext(baseDelayMs: Long) {
        handler.removeCallbacks(cycleRunnable)
        val safeBase = baseDelayMs.coerceAtLeast(400L)
        val jitter = if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L
        handler.postDelayed(cycleRunnable, safeBase + jitter)
    }

    private fun executeStep() {
        val current = _status.value
        if (current.state == RunnerState.PAUSED_MANUAL ||
            current.state == RunnerState.IDLE ||
            current.state == RunnerState.COMPLETED
        ) {
            return
        }

        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }

        if (root == null) {
            _status.value = current.copy(lastLog = "Waiting for screen...")
            scheduleNext(1200L)
            return
        }

        if (CaptchaDetector.hasCaptcha(root)) {
            if (current.state != RunnerState.PAUSED_CAPTCHA) {
                if (activeConfig.vibrateOnCaptcha) vibrateAlert()
                _status.value = current.copy(
                    state = RunnerState.PAUSED_CAPTCHA,
                    captchaCount = current.captchaCount + 1,
                    lastLog = "CAPTCHA! Auto-paused"
                )
            }
            scheduleNext(1600L)
            return
        } else if (current.state == RunnerState.PAUSED_CAPTCHA) {
            _status.value = current.copy(
                state = RunnerState.RUNNING,
                lastLog = "CAPTCHA cleared! Resuming..."
            )
            scheduleNext(800L)
            return
        }

        if (activeConfig.autoSkipRateLimit && CaptchaDetector.hasRateLimitOrError(root)) {
            skipCurrent()
            return
        }

        when (flowStep) {
            FlowStep.ENTERING_NUMBER -> handleEnterAndProceed(root)
            FlowStep.WAITING_FOR_OTP -> handleWaitForOtp(root)
            FlowStep.RETURNING_BACK -> handleReturnBack(root)
        }
    }

    private fun handleEnterAndProceed(root: AccessibilityNodeInfo) {
        val current = _status.value
        if (current.currentIndex >= numberQueue.size) {
            _status.value = current.copy(state = RunnerState.COMPLETED, lastLog = "All done! Auto-stopped")
            return
        }

        val inputNode = findPhoneInputNode(root, activeConfig.phoneInputHint, 0)
        if (inputNode == null) {
            _status.value = current.copy(lastLog = "Phone box not found")
            scheduleNext(1400L)
            return
        }

        val number = numberQueue[current.currentIndex]
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, number)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val stepWait = activeConfig.stepDelayMs.coerceAtLeast(500L) +
            (if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L)

        handler.postDelayed({
            if (_status.value.state != RunnerState.RUNNING) return@postDelayed
            val afterRoot = try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return@postDelayed

            val buttonNode = findProceedButton(afterRoot, activeConfig.targetButtonText)
            if (buttonNode != null) {
                buttonNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                flowStep = FlowStep.WAITING_FOR_OTP
                otpWaitChecks = 0
                _status.value = _status.value.copy(
                    lastLog = "Proceeded: $number (waiting OTP)"
                )
                scheduleNext(1300L)
            } else {
                _status.value = _status.value.copy(lastLog = "Proceed button not found")
                scheduleNext(1400L)
            }
        }, stepWait)
    }

    private fun handleWaitForOtp(root: AccessibilityNodeInfo) {
        otpWaitChecks++
        if (CaptchaDetector.hasOtpScreen(root)) {
            val nextIndex = _status.value.currentIndex + 1
            queueManager?.saveIndex(nextIndex)
            _status.value = _status.value.copy(
                currentIndex = nextIndex,
                sentCount = _status.value.sentCount + 1,
                lastLog = "OTP opened! Going Back..."
            )
            flowStep = FlowStep.RETURNING_BACK
            scheduleNext(1100L)
        } else if (otpWaitChecks >= 8) {
            _status.value = _status.value.copy(lastLog = "OTP timeout, auto-skipping")
            skipCurrent()
        } else {
            _status.value = _status.value.copy(lastLog = "Waiting OTP ($otpWaitChecks/8)")
            scheduleNext(1100L)
        }
    }

    private fun handleReturnBack(root: AccessibilityNodeInfo) {
        val backOnPhone = findPhoneInputNode(root, activeConfig.phoneInputHint, 0) != null &&
            !CaptchaDetector.hasOtpScreen(root)
        if (backOnPhone) {
            flowStep = FlowStep.ENTERING_NUMBER
            if (_status.value.currentIndex >= numberQueue.size) {
                _status.value = _status.value.copy(
                    state = RunnerState.COMPLETED,
                    lastLog = "All numbers done! Auto-stopped"
                )
                return
            }
            _status.value = _status.value.copy(
                lastLog = "Back on phone! Next #${_status.value.currentIndex + 1}"
            )
            scheduleNext(activeConfig.betweenNumbersDelayMs)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
            scheduleNext(1300L)
        }
    }

    private fun findPhoneInputNode(
        node: AccessibilityNodeInfo?,
        hintFilter: String,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > MAX_DEPTH) return null
        if (node.isEditable) {
            if (hintFilter.isBlank()) return node
            val text = node.text?.toString()?.lowercase() ?: ""
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase() ?: ""
            } else ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val filter = hintFilter.lowercase()
            if (text.contains(filter) || hint.contains(filter) || desc.contains(filter)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findPhoneInputNode(node.getChild(i), hintFilter, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun findProceedButton(root: AccessibilityNodeInfo?, preferredLabel: String): AccessibilityNodeInfo? {
        val preferred = findClickableByLabel(root, preferredLabel, 0)
        if (preferred != null) return preferred
        for (label in fallbackProceedLabels) {
            val found = findClickableByLabel(root, label, 0)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableByLabel(
        node: AccessibilityNodeInfo?,
        label: String,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || label.isBlank() || depth > MAX_DEPTH) return null
        val target = label.lowercase().trim()
        val text = node.text?.toString()?.lowercase()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase()?.trim() ?: ""

        if ((text == target || text.contains(target) || desc.contains(target)) && node.isClickable) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findClickableByLabel(node.getChild(i), label, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun vibrateAlert() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(400)
            }
        } catch (_: Exception) {
            // Ignore vibration failures on restricted devices
        }
    }
}
