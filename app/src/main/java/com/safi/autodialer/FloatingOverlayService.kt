package com.safi.autodialer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var statusDot: View
    private lateinit var statusDotBg: GradientDrawable
    private lateinit var cardBg: GradientDrawable
    private lateinit var tvProgress: TextView
    private lateinit var tvCounters: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPauseResume: Button

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createOverlayView()
        observeStatus()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
                // View already removed
            }
            overlayView = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "safi_business_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Safi Business Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Safi Business Active")
            .setContentText("Floating controls are running")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .build()
        try {
            startForeground(101, notification)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun createOverlayView() {
        if (overlayView != null) return

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 200
        }

        cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#E6111827"))
            cornerRadius = 28f
            setStroke(3, Color.parseColor("#38BDF8"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(28, 22, 28, 22)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusDotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#94A3B8"))
        }
        statusDot = View(this).apply {
            background = statusDotBg
            layoutParams = LinearLayout.LayoutParams(20, 20).apply {
                setMargins(0, 0, 14, 0)
            }
        }

        tvProgress = TextView(this).apply {
            text = "Queue: 0 / 0"
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        headerRow.addView(statusDot)
        headerRow.addView(tvProgress)

        tvCounters = TextView(this).apply {
            text = "Sent: 0 | Cap: 0 | Skip: 0"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, 6, 0, 0)
        }

        tvStatus = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setPadding(0, 4, 0, 0)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 0)
        }

        btnPauseResume = Button(this).apply {
            text = "Pause"
            textSize = 11f
            setOnClickListener {
                val service = AutoDialAccessibilityService.instance ?: return@setOnClickListener
                if (AutoDialAccessibilityService.status.value.state == RunnerState.RUNNING) {
                    service.pauseManual()
                } else {
                    service.resumeQueue()
                }
            }
        }

        val btnSkip = Button(this).apply {
            text = "Next"
            textSize = 11f
            setOnClickListener {
                AutoDialAccessibilityService.instance?.skipCurrent()
            }
        }

        val btnStop = Button(this).apply {
            text = "Stop"
            textSize = 11f
            setOnClickListener {
                AutoDialAccessibilityService.instance?.stopQueue()
                stopSelf()
            }
        }

        btnRow.addView(btnPauseResume)
        btnRow.addView(btnSkip)
        btnRow.addView(btnStop)

        root.addView(headerRow)
        root.addView(tvCounters)
        root.addView(tvStatus)
        root.addView(btnRow)

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    try {
                        windowManager.updateViewLayout(root, params)
                    } catch (_: Exception) {
                        // Ignore layout update race
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(root, params)
            overlayView = root
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun observeStatus() {
        serviceScope.launch {
            AutoDialAccessibilityService.status.collectLatest { st ->
                tvProgress.text = "Queue: ${st.currentIndex} / ${st.totalCount}"
                tvCounters.text = "Sent: ${st.sentCount} | Cap: ${st.captchaCount} | Skip: ${st.skippedCount}"
                tvStatus.text = st.lastLog
                btnPauseResume.text = if (st.state == RunnerState.RUNNING) "Pause" else "Resume"

                val indicatorColor = when {
                    st.state == RunnerState.PAUSED_CAPTCHA -> Color.parseColor("#F59E0B")
                    st.state == RunnerState.PAUSED_MANUAL -> Color.parseColor("#94A3B8")
                    st.state == RunnerState.COMPLETED -> Color.parseColor("#22C55E")
                    st.state == RunnerState.IDLE -> Color.parseColor("#64748B")
                    st.lastLog.contains("OTP", ignoreCase = true) -> Color.parseColor("#A855F7")
                    else -> Color.parseColor("#38BDF8")
                }

                statusDotBg.setColor(indicatorColor)
                cardBg.setStroke(3, indicatorColor)
                tvStatus.setTextColor(indicatorColor)
            }
        }
    }
}
