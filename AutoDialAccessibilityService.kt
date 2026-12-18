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

    private val cycleRunnable = Runnable { executeStep() }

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
        // Active loop handler-based hai taake unnecessary event spam na ho
    }

    override fun onInterrupt() {
        pauseManual()
    }

    fun startQueue(numbers: List<String>, startIndex: Int, config: DialConfig) {
        if (numbers.isEmpty()) return
        numberQueue = numbers
        activeConfig = config
        val safeIndex = startIndex.coerceIn(0, numbers.size)
        queueManager.saveSession(numbers, safeIndex)

        _status.value = RunnerStatus(
            state = RunnerState.RUNNING,
            currentIndex = safeIndex,
            totalCount = numbers.size,
            sentCount = _status.value.sentCount,
            captchaCount = _status.value.captchaCount,
            skippedCount = _status.value.skippedCount,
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

        if (nextIndex >= numberQueue.size) {
            _status.value = current.copy(
                state = RunnerState.COMPLETED,
                currentIndex = nextIndex,
                skippedCount = current.skippedCount + 1,
                lastLog = "Skipped last number"
            )
            return
        }

        _status.value = current.copy(
            currentIndex = nextIndex,
            skippedCount = current.skippedCount + 1,
            lastLog = "Skipped to #${nextIndex + 1}"
        )
        if (current.state == RunnerState.RUNNING) {
            scheduleNext(800L)
        }
    }

    fun stopQueue() {
        handler.removeCallbacks(cycleRunnable)
        _status.value = RunnerStatus(state = RunnerState.IDLE, lastLog = "Stopped")
    }

    private fun scheduleNext(baseDelayMs: Long) {
        handler.removeCallbacks(cycleRunnable)
        val jitter = if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L
        handler.postDelayed(cycleRunnable, baseDelayMs + jitter)
    }

    private fun executeStep() {
        val current = _status.value
        if (current.state != RunnerState.RUNNING) return
        if (current.currentIndex >= numberQueue.size) {
            _status.value = current.copy(state = RunnerState.COMPLETED, lastLog = "All done!")
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            _status.value = current.copy(lastLog = "Waiting for screen...")
            scheduleNext(1000L)
            return
        }

        if (CaptchaDetector.hasCaptcha(root)) {
            if (activeConfig.vibrateOnCaptcha) vibrateAlert()
            _status.value = current.copy(
                state = RunnerState.PAUSED_CAPTCHA,
                captchaCount = current.captchaCount + 1,
                lastLog = "CAPTCHA detected! Solve & Resume"
            )
            return
        }

        if (activeConfig.autoSkipRateLimit && CaptchaDetector.hasRateLimitOrError(root)) {
            skipCurrent()
            return
        }

        val number = numberQueue[current.currentIndex]
        val inputNode = findPhoneInputNode(root, activeConfig.phoneInputHint)
        if (inputNode == null) {
            _status.value = current.copy(lastLog = "Phone box not found")
            scheduleNext(1500L)
            return
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, number)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val stepWait = activeConfig.stepDelayMs +
            (if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L)

        handler.postDelayed({
            val afterRoot = rootInActiveWindow
            if (afterRoot != null && CaptchaDetector.hasCaptcha(afterRoot)) {
                if (activeConfig.vibrateOnCaptcha) vibrateAlert()
                _status.value = _status.value.copy(
                    state = RunnerState.PAUSED_CAPTCHA,
                    captchaCount = _status.value.captchaCount + 1,
                    lastLog = "CAPTCHA detected!"
                )
                return@postDelayed
            }

            val buttonNode = findActionButton(afterRoot, activeConfig.targetButtonText)
            if (buttonNode != null) {
                buttonNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val nextIndex = _status.value.currentIndex + 1
                queueManager.saveIndex(nextIndex)
                _status.value = _status.value.copy(
                    currentIndex = nextIndex,
                    sentCount = _status.value.sentCount + 1,
                    lastLog = "Sent: $number"
                )
                scheduleNext(activeConfig.betweenNumbersDelayMs)
            } else {
                _status.value = _status.value.copy(lastLog = "Button '${activeConfig.targetButtonText}' not found")
                scheduleNext(1500L)
            }
        }, stepWait)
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

    private fun findActionButton(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val target = label.lowercase().trim()
        val text = node.text?.toString()?.lowercase()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase()?.trim() ?: ""

        if ((text == target || text.contains(target) || desc.contains(target)) && node.isClickable) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findActionButton(node.getChild(i), label)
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
