package com.safi.autodialer

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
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

private data class ButtonCandidate(
    val node: AccessibilityNodeInfo,
    val label: String,
    val score: Int,
    val bounds: Rect
)

private data class InputCandidate(
    val node: AccessibilityNodeInfo,
    val score: Int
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

    private val proceedKeywords = listOf(
        "send code",
        "poslat kód",
        "poslat kod",
        "send otp",
        "send sms",
        "get code",
        "get otp",
        "request code",
        "request otp",
        "continue",
        "pokračovat",
        "pokracovat",
        "další",
        "dalsi",
        "next",
        "proceed",
        "verify phone",
        "verify number",
        "verify",
        "submit",
        "send",
        "confirm",
        "done",
        "log in",
        "login"
    )

    private val proceedViewIdHints = listOf(
        "send_code",
        "btn_send",
        "btn_continue",
        "continue_btn",
        "btn_next",
        "next_btn",
        "submit",
        "proceed",
        "send_otp",
        "get_code"
    )

    private val excludedKeywords = listOf(
        "back",
        "cancel",
        "close",
        "skip",
        "resend",
        "terms",
        "privacy",
        "policy",
        "learn more",
        "help",
        "faq",
        "use email",
        "email",
        "e-mail",
        "google",
        "facebook",
        "apple",
        "twitter",
        "instagram",
        "kakao",
        "line",
        "country",
        "region",
        "clear",
        "delete",
        "backspace",
        "don't have",
        "already have",
        "save login",
        "automatically",
        "sms fees",
        "may apply",
        "agree to",
        "confirm that",
        "sign up",
        "podmínky",
        "zásady",
        "zaregistrovat",
        "souhlasíš",
        "registraci"
    )

    private val phoneInputHints = listOf(
        "phone",
        "mobile",
        "number",
        "tel",
        "cell",
        "contact",
        "telefon",
        "číslo"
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
        scheduleNext(300L)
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
        scheduleNext(300L)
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
            scheduleNext(activeConfig.betweenNumbersDelayMs)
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
        val safeBase = baseDelayMs.coerceAtLeast(0L)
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
            scheduleNext(1000L)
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
            scheduleNext(1400L)
            return
        } else if (current.state == RunnerState.PAUSED_CAPTCHA) {
            _status.value = current.copy(
                state = RunnerState.RUNNING,
                lastLog = "CAPTCHA cleared! Resuming..."
            )
            scheduleNext(500L)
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

        val inputNode = findPhoneInputNode(root, activeConfig.phoneInputHint)
        if (inputNode == null) {
            _status.value = current.copy(lastLog = "Phone box not found")
            scheduleNext(1200L)
            return
        }

        val inputRect = Rect()
        inputNode.getBoundsInScreen(inputRect)

        val number = numberQueue[current.currentIndex]
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, number)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val stepWait = activeConfig.stepDelayMs.coerceAtLeast(0L) +
            (if (activeConfig.jitterMs > 0) Random.nextLong(0, activeConfig.jitterMs) else 0L)

        handler.postDelayed({
            if (_status.value.state != RunnerState.RUNNING) return@postDelayed
            val afterRoot = try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return@postDelayed

            val candidate = findBestProceedCandidate(afterRoot, activeConfig.targetButtonText, inputRect)
            if (candidate != null) {
                val clicked = smartClick(candidate)
                if (clicked) {
                    flowStep = FlowStep.WAITING_FOR_OTP
                    otpWaitChecks = 0
                    _status.value = _status.value.copy(
                        lastLog = "Clicked '${candidate.label}' for $number"
                    )
                    scheduleNext(1200L)
                } else {
                    _status.value = _status.value.copy(
                        lastLog = "Found '${candidate.label}' but click failed"
                    )
                    scheduleNext(1200L)
                }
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
            queueManager?.saveIndex(nextIndex)
            _status.value = _status.value.copy(
                currentIndex = nextIndex,
                sentCount = _status.value.sentCount + 1,
                lastLog = "OTP opened! Going Back..."
            )
            flowStep = FlowStep.RETURNING_BACK
            scheduleNext(1000L)
        } else if (otpWaitChecks >= 8) {
            _status.value = _status.value.copy(lastLog = "OTP timeout, auto-skipping")
            skipCurrent()
        } else {
            _status.value = _status.value.copy(lastLog = "Waiting OTP ($otpWaitChecks/8)")
            scheduleNext(1000L)
        }
    }

    private fun handleReturnBack(root: AccessibilityNodeInfo) {
        val backOnPhone = findPhoneInputNode(root, activeConfig.phoneInputHint) != null &&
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
            scheduleNext(1100L)
        }
    }

    private fun findBestProceedCandidate(
        root: AccessibilityNodeInfo,
        preferredLabel: String,
        inputRect: Rect
    ): ButtonCandidate? {
        val screenWidth = resources.displayMetrics.widthPixels
        val candidates = mutableListOf<ButtonCandidate>()
        collectButtonCandidates(root, preferredLabel.lowercase().trim(), inputRect.bottom, screenWidth, candidates, 0)
        return candidates.maxByOrNull { it.score }
    }

    private fun collectButtonCandidates(
        node: AccessibilityNodeInfo?,
        preferred: String,
        inputBottomY: Int,
        screenWidth: Int,
        out: MutableList<ButtonCandidate>,
        depth: Int
    ) {
        if (node == null || depth > MAX_DEPTH) return

        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""
        val viewId = node.viewIdResourceName?.lowercase() ?: ""
        val combined = "$text $desc".lowercase().trim()

        if (node.isVisibleToUser && node.isEnabled && !node.isEditable && combined.isNotEmpty()) {
            val isExcluded = excludedKeywords.any { combined.contains(it) }
            if (!isExcluded && combined.length <= 28) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val validSize = rect.width() >= 40 && rect.height() >= 30

                if (validSize) {
                    var score = 0
                    val displayLabel = if (text.isNotEmpty()) text else desc

                    // 1. User's preferred button text
                    if (preferred.isNotEmpty()) {
                        if (combined == preferred) score += 100
                        else if (combined.contains(preferred)) score += 75
                    }

                    // 2. Known OTP proceed keywords (including Czech/multi-language)
                    if (score == 0) {
                        for ((idx, kw) in proceedKeywords.withIndex()) {
                            if (combined == kw) {
                                score += 90 - idx
                                break
                            } else if (combined.contains(kw)) {
                                score += 60 - idx
                                break
                            }
                        }
                    }

                    // 3. View ID hint bonus
                    if (proceedViewIdHints.any { viewId.contains(it) }) {
                        score += 35
                    }

                    // 4. Safe wide primary button fallback below input box (for any language)
                    val isBelowInput = inputBottomY > 0 && rect.top >= inputBottomY
                    val isWideButton = screenWidth > 0 && rect.width() >= (screenWidth * 0.55f)
                    val clickableAncestor = findClickableAncestor(node)
                    val className = node.className?.toString()?.lowercase() ?: ""
                    if (score == 0 && isBelowInput && isWideButton &&
                        (clickableAncestor != null || className.contains("button"))
                    ) {
                        score += 40
                    }

                    if (score > 0) {
                        if (inputBottomY > 0 && rect.top >= inputBottomY - 40) {
                            score += 25
                        }
                        if (className.contains("button")) score += 20
                        if (clickableAncestor != null) score += 15

                        out.add(ButtonCandidate(node, displayLabel, score, rect))
                    }
                }
            }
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
            collectButtonCandidates(child, preferred, inputBottomY, screenWidth, out, depth + 1)
        }
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var hops = 0
        while (current != null && hops < 4) {
            if (current.isClickable && current.isEnabled) return current
            current = try {
                current.parent
            } catch (_: Exception) {
                null
            }
            hops++
        }
        return null
    }

    private fun smartClick(candidate: ButtonCandidate): Boolean {
        val clickable = findClickableAncestor(candidate.node)
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val cx = candidate.bounds.exactCenterX()
            val cy = candidate.bounds.exactCenterY()
            if (cx > 0f && cy > 0f) {
                val path = Path().apply { moveTo(cx, cy) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
                    .build()
                return try {
                    dispatchGesture(gesture, null, null)
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }

    private fun findPhoneInputNode(
        root: AccessibilityNodeInfo?,
        hintFilter: String
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val candidates = mutableListOf<InputCandidate>()
        collectInputCandidates(root, hintFilter.lowercase().trim(), candidates, 0)
        return candidates.maxByOrNull { it.score }?.node
    }

    private fun collectInputCandidates(
        node: AccessibilityNodeInfo?,
        hintFilter: String,
        out: MutableList<InputCandidate>,
        depth: Int
    ) {
        if (node == null || depth > MAX_DEPTH) return
        if (node.isEditable && node.isVisibleToUser && node.isEnabled) {
            val text = node.text?.toString()?.lowercase() ?: ""
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase() ?: ""
            } else ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val viewId = node.viewIdResourceName?.lowercase() ?: ""
            val combined = "$text $hint $desc $viewId"

            var score = 10
            if (hintFilter.isNotBlank() && combined.contains(hintFilter)) {
                score += 100
            }
            if (phoneInputHints.any { combined.contains(it) }) {
                score += 40
            }
            if (combined.contains("email") || combined.contains("password") || combined.contains("search")) {
                score -= 30
            }
            out.add(InputCandidate(node, score))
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
            collectInputCandidates(child, hintFilter, out, depth + 1)
        }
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
