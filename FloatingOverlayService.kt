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

    private lateinit var tvProgress: TextView
    private lateinit var tvCounters: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPauseResume: Button

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createOverlayView()
        observeStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        overlayView?.let { windowManager.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "safi_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "SAFI Auto Dialer Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("SAFI Auto Dialer Active")
            .setContentText("Floating controls are running")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .build()
        startForeground(101, notification)
    }

    private fun createOverlayView() {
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

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E61E293B"))
            cornerRadius = 28f
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(28, 22, 28, 22)
        }

        tvProgress = TextView(this).apply {
            text = "Queue: 0 / 0"
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        tvCounters = TextView(this).apply {
            text = "Sent: 0 | Cap: 0 | Skip: 0"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
        }
        tvStatus = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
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

        root.addView(tvProgress)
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
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        overlayView = root
        windowManager.addView(overlayView, params)
    }

    private fun observeStatus() {
        serviceScope.launch {
            AutoDialAccessibilityService.status.collectLatest { st ->
                tvProgress.text = "Queue: ${st.currentIndex} / ${st.totalCount}"
                tvCounters.text = "Sent: ${st.sentCount} | Cap: ${st.captchaCount} | Skip: ${st.skippedCount}"
                tvStatus.text = st.lastLog
                btnPauseResume.text = if (st.state == RunnerState.RUNNING) "Pause" else "Resume"
            }
        }
    }
}
