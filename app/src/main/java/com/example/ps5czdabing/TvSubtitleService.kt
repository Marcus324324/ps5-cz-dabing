package com.example.ps5czdabing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

class TvSubtitleService : Service() {

    private var windowManager: WindowManager? = null
    private var tvSubtitleView: TextView? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastShownText = ""

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ TV Titulky aktivní")
            .setContentText("Přijímám živé české titulky z telefonu...")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        startForeground(2, notification)
        setupTvOverlay()
    }

    private fun setupTvOverlay() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        val screenWidth = max(metrics.widthPixels, metrics.heightPixels)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC000000"))
            cornerRadius = 18f
        }

        tvSubtitleView = TextView(this).apply {
            text = "Čekám na titulky z telefonu..."
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = bg
            setPadding(40, 20, 40, 20)
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }

        val params = WindowManager.LayoutParams(
            (screenWidth * 0.84).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 55
        }

        windowManager?.addView(tvSubtitleView, params)
        scheduleAutoHide(5000L)
    }

    private val hideRunnable = Runnable {
        tvSubtitleView?.visibility = View.GONE
    }

    private fun scheduleAutoHide(delayMs: Long) {
        mainHandler.removeCallbacks(hideRunnable)
        mainHandler.postDelayed(hideRunnable, delayMs)
    }

    private fun updateSubtitleOnScreen(newText: String) {
        mainHandler.post {
            if (newText.isBlank()) {
                tvSubtitleView?.visibility = View.GONE
            } else {
                tvSubtitleView?.text = newText
                tvSubtitleView?.visibility = View.VISIBLE
                scheduleAutoHide(7500L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val phoneIp = intent?.getStringExtra("PHONE_IP")?.trim() ?: ""
        if (phoneIp.isNotEmpty()) {
            startPollingFromPhone(phoneIp)
        }
        return START_NOT_STICKY
    }

    private fun startPollingFromPhone(phoneIp: String) {
        serviceScope.launch {
            val targetUrl = "http://$phoneIp:8765/subtitle"
            while (isActive) {
                try {
                    val conn = URL(targetUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 800
                    conn.readTimeout = 800
                    conn.requestMethod = "GET"

                    if (conn.responseCode == 200) {
                        val responseText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                        if (responseText != lastShownText) {
                            lastShownText = responseText
                            updateSubtitleOnScreen(responseText)
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                }
                delay(350)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel("dabing_channel", "PS5 CZ Dabing", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        mainHandler.removeCallbacks(hideRunnable)
        tvSubtitleView?.let { windowManager?.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
