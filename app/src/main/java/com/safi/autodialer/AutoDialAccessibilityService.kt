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
    private lateinit var queueManager: NumberQueueManager

    private var numberQueue: List<String> = emptyList()
    private var activeConfig: DialConfig = DialConfig()
    private var flowStep: FlowStep = FlowStep.ENTERING_NUMBER
    private var otpWaitChecks: Int = 0

    private val cycleRunnable = Runnable { executeStep() }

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
        handler.removeCallbacks(cycleRunnable)
        instance = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Loop handler-based hai taake unnecessary event spam na ho
    }

    override fun onInterrupt() {
        pauseManual()
    }

    fun startQueue(numbers: List<String>, startIndex: Int, config: DialConfig) {
        if (numbers.isEmpty()) return
        numberQueue = numbers
        activeConfig = config
        flowStep = FlowStep.ENTERING_NUMBER
        otpWaitChecks = 0

        val safeIndex = startIndex.coerceIn(0, numbers.size)
        queueManager.saveSession(numbers, safeIndex)

        _status.value = RunnerStatus(
            state = RunnerState.RUNNING,
            currentIndex = safeIndex,
            totalCount = numbers.size,
            sentCount = 0,
            captchaCount = 0,
            skippedCount = 0,
            lastLog = "Started at #${safeIndex + 1}"
        )
        scheduleNext(500L)
    }

    fun pauseManual() {
        handler.removeCallbacks(cycleRunnable)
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
        scheduleNext(600L)
    }

    fun skipCurrent() {
        handler.removeCallbacks(cycleRunnable)
        val current = _status.value
        val nextIndex = current.currentIndex + 1
        queueManager.saveIndex(nextIndex)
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
        handler.removeCallbacks(cycleRunnable)
        flowStep = FlowStep.ENTERING_NUMBER
        otpWaitChecks = 0
        _status.value = RunnerStatus(state = RunnerState.IDLE, lastLog = "Stopped")
    }

    private fun scheduleNext(baseDelayMs: Long) {
        handler.removeCallbacks(cycleRunnable)
        val jitter = if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L
        handler.postDelayed(cycleRunnable, baseDelayMs + jitter)
    }

    private fun executeStep() {
        val current = _status.value
        if (current.state == RunnerState.PAUSED_MANUAL ||
            current.state == RunnerState.IDLE ||
            current.state == RunnerState.COMPLETED
        ) {
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            _status.value = current.copy(lastLog = "Waiting for screen...")
            scheduleNext(1000L)
            return
        }

        // Intelligent Auto-Pause & Auto-Resume on Captcha
        if (CaptchaDetector.hasCaptcha(root)) {
            if (current.state != RunnerState.PAUSED_CAPTCHA) {
                if (activeConfig.vibrateOnCaptcha) vibrateAlert()
                _status.value = current.copy(
                    state = RunnerState.PAUSED_CAPTCHA,
                    captchaCount = current.captchaCount + 1,
                    lastLog = "CAPTCHA! Auto-paused (will auto-resume)"
                )
            }
            scheduleNext(1500L)
            return
        } else if (current.state == RunnerState.PAUSED_CAPTCHA) {
            _status.value = current.copy(
                state = RunnerState.RUNNING,
                lastLog = "CAPTCHA cleared! Auto-resuming..."
            )
            scheduleNext(700L)
            return
        }

        // Auto-Skip on Rate Limit / Invalid Number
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

        val inputNode = findPhoneInputNode(root, activeConfig.phoneInputHint)
        if (inputNode == null) {
            _status.value = current.copy(lastLog = "Phone box not found")
            scheduleNext(1200L)
            return
        }

        val number = numberQueue[current.currentIndex]
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, number)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val stepWait = activeConfig.stepDelayMs +
            (if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L)

        handler.postDelayed({
            val afterRoot = rootInActiveWindow ?: return@postDelayed
            val buttonNode = findProceedButton(afterRoot, activeConfig.targetButtonText)
            if (buttonNode != null) {
                buttonNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                flowStep = FlowStep.WAITING_FOR_OTP
                otpWaitChecks = 0
                _status.value = _status.value.copy(
                    lastLog = "Proceeded: $number (waiting OTP screen)"
                )
                scheduleNext(1200L)
            } else {
                _status.value = _status.value.copy(lastLog = "Proceed button not found")
                scheduleNext(1200L)
            }
        }, stepWait)
    }

    private fun handleWaitForOtp(root: AccessibilityNodeInfo) {
        otpWaitChecks++
        if (CaptchaDetector.hasOtpScreen(root)) {
            val nextIndex = _status.value.currentIndex + 1
            queueManager.saveIndex(nextIndex)
            _status.value = _status.value.copy(
                currentIndex = nextIndex,
                sentCount = _status.value.sentCount + 1,
                lastLog = "OTP opened! Going Back..."
            )
            // Thoda wait taake OTP popup poora load ho jaye, phir Back press
            flowStep = FlowStep.RETURNING_BACK
            scheduleNext(1000L)
        } else if (otpWaitChecks >= 8) {
            // Agar 8 checks ke baad bhi OTP screen na aaye to agla number skip
            _status.value = _status.value.copy(lastLog = "OTP timeout, auto-skipping")
            skipCurrent()
        } else {
            _status.value = _status.value.copy(lastLog = "Waiting OTP screen ($otpWaitChecks/8)")
            scheduleNext(1000L)
        }
    }

    private fun handleReturnBack(root: AccessibilityNodeInfo) {
        if (findPhoneInputNode(root, activeConfig.phoneInputHint) != null && !CaptchaDetector.hasOtpScreen(root)) {
            flowStep = FlowStep.ENTERING_NUMBER
            if (_status.value.currentIndex >= numberQueue.size) {
                _status.value = _status.value.copy(
                    state = RunnerState.COMPLETED,
                    lastLog = "All numbers done! Auto-stopped"
                )
                return
            }
            _status.value = _status.value.copy(
                lastLog = "Back on phone screen! Next #${_status.value.currentIndex + 1}"
            )
            scheduleNext(activeConfig.betweenNumbersDelayMs)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
            scheduleNext(1200L)
        }
    }

    private fun findPhoneInputNode(node: AccessibilityNodeInfo?, hintFilter: String): AccessibilityNodeInfo? {
        if (node == null) return null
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
            val found = findPhoneInputNode(node.getChild(i), hintFilter)
            if (found != null) return found
        }
        return null
    }

    private fun findProceedButton(root: AccessibilityNodeInfo?, preferredLabel: String): AccessibilityNodeInfo? {
        val preferred = findClickableByLabel(root, preferredLabel)
        if (preferred != null) return preferred
        for (label in fallbackProceedLabels) {
            val found = findClickableByLabel(root, label)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableByLabel(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null || label.isBlank()) return null
        val target = label.lowercase().trim()
        val text = node.text?.toString()?.lowercase()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase()?.trim() ?: ""

        if ((text == target || text.contains(target) || desc.contains(target)) && node.isClickable) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findClickableByLabel(node.getChild(i), label)
            if (found != null) return found
        }
        return null
    }

    private fun vibrateAlert() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(450)
        }
    }
}
