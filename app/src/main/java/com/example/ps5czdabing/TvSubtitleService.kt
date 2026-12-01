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
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min

class TvSubtitleService : Service() {

    private var windowManager: WindowManager? = null
    private var tvSubtitleView: TextView? = null
    private var tvParams: WindowManager.LayoutParams? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

    private var screenWidth = 1920
    private var screenHeight = 1080
    private var lastShownPayload = ""

    @Volatile
    private var discoveredHost = ""
    @Volatile
    private var discoveredPort = 8765

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ TV Titulky aktivní")
            .setContentText("Hledám telefon v síti přes mDNS...")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        startForeground(2, notification)
        setupTvOverlay()
        startNsdDiscovery()
        startPollingFromPhone()
    }

    private fun setupTvOverlay() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        screenWidth = max(metrics.widthPixels, metrics.heightPixels)
        screenHeight = min(metrics.widthPixels, metrics.heightPixels)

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
            text = "Hledám telefon v domácí Wi-Fi..."
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = bg
            setPadding(36, 18, 36, 18)
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }

        tvParams = WindowManager.LayoutParams(
            (screenWidth * 0.75f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth * 0.125f).toInt()
            y = (screenHeight * 0.80f).toInt()
        }

        windowManager?.addView(tvSubtitleView, tvParams)
        scheduleAutoHide(6000L)
    }

    private val hideRunnable = Runnable {
        tvSubtitleView?.visibility = View.GONE
    }

    private fun scheduleAutoHide(delayMs: Long) {
        mainHandler.removeCallbacks(hideRunnable)
        mainHandler.postDelayed(hideRunnable, delayMs)
    }

    private fun applyLiveSubtitleUpdate(text: String, xRatio: Float, yRatio: Float, widthRatio: Float, fontScale: Float) {
        mainHandler.post {
            val view = tvSubtitleView ?: return@post
            val params = tvParams ?: return@post

            val boxW = (screenWidth * widthRatio.coerceIn(0.35f, 0.98f)).toInt()
            val centerX = (screenWidth * xRatio.coerceIn(0.10f, 0.90f)).toInt()
            val centerY = (screenHeight * yRatio.coerceIn(0.08f, 0.95f)).toInt()

            params.width = boxW
            params.x = (centerX - boxW / 2).coerceIn(10, (screenWidth - boxW - 10).coerceAtLeast(10))
            params.y = (centerY - 45).coerceIn(10, (screenHeight - 90).coerceAtLeast(10))
            view.textSize = 24f * fontScale.coerceIn(0.6f, 1.8f)

            try {
                windowManager?.updateViewLayout(view, params)
            } catch (_: Exception) {
            }

            if (text.isBlank()) {
                view.visibility = View.GONE
            } else {
                view.text = text
                view.visibility = View.VISIBLE
                scheduleAutoHide(7500L)
            }
        }
    }

    private fun startNsdDiscovery() {
        try {
            nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceName.contains("PS5CZDabing")) {
                        nsdManager?.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                val host = serviceInfo.host?.hostAddress ?: return
                                discoveredHost = host
                                discoveredPort = serviceInfo.port
                                applyLiveSubtitleUpdate("Připojeno k telefonu!", 0.50f, 0.85f, 0.75f, 1.0f)
                            }
                        })
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            nsdManager?.discoverServices("_http._tcp.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (_: Exception) {
        }
    }

    private fun startPollingFromPhone() {
        serviceScope.launch {
            while (isActive) {
                val host = discoveredHost
                if (host.isNotEmpty()) {
                    try {
                        val conn = URL("http://$host:$discoveredPort/status").openConnection() as HttpURLConnection
                        conn.connectTimeout = 700
                        conn.readTimeout = 700
                        conn.requestMethod = "GET"

                        if (conn.responseCode == 200) {
                            val rawJson = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                            if (rawJson != lastShownPayload && rawJson.startsWith("{")) {
                                lastShownPayload = rawJson
                                val obj = JSONObject(rawJson)
                                val subText = obj.optString("text", "")
                                val xRatio = obj.optDouble("x", 0.50).toFloat()
                                val yRatio = obj.optDouble("y", 0.85).toFloat()
                                val wRatio = obj.optDouble("w", 0.75).toFloat()
                                val fScale = obj.optDouble("f", 1.0).toFloat()
                                applyLiveSubtitleUpdate(subText, xRatio, yRatio, wRatio, fScale)
                            }
                        }
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                }
                delay(300)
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
        try { discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) } } catch (_: Exception) {}
        tvSubtitleView?.let { windowManager?.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
