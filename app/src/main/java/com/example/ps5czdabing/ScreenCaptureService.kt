package com.example.ps5czdabing

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var maleTts: TextToSpeech? = null
    private var femaleTts: TextToSpeech? = null
    private var isMaleReady = false
    private var isFemaleReady = false

    private var useMaleNext = true
    private var lastSpeaker = ""
    private var lastSpeechEndTime = 0L

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastSpokenSubtitle = ""
    private var isProcessing = false
    private var busyUntilTime = 0L

    private var captureWidth = 2400
    private var captureHeight = 1080
    private var screenDensity = 420

    private var windowManager: WindowManager? = null
    private var overlayButton: TextView? = null
    private var overlayResultCard: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isFullScreenTranslateRequested = false

    private val femaleNames = setOf(
        "lucia", "woman", "girl", "lady", "female", "mother", "mom", "sister",
        "wife", "girlfriend", "queen", "princess", "actress", "waitress", "nurse"
    )

    override fun onCreate() {
        super.onCreate()
        initDualTts()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ Dabing aktivní (Auto M/Ž + CZ)")
            .setContentText("Snímám titulky + tlačítko CZ pro celou obrazovku")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        startForeground(1, notification)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        captureWidth = max(metrics.widthPixels, metrics.heightPixels)
        captureHeight = min(metrics.widthPixels, metrics.heightPixels)
        screenDensity = metrics.densityDpi

        setupFloatingOverlay()
    }

    private fun setupFloatingOverlay() {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val btnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#B31A1A1A"))
            cornerRadius = 36f
            setStroke(2, Color.parseColor("#80FFFFFF"))
        }

        overlayButton = TextView(this).apply {
            text = "CZ"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = btnBg
            setPadding(28, 14, 28, 14)
        }

        val btnParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 18
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        overlayButton?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = btnParams.x
                    initialY = btnParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    btnParams.x = initialX + (event.rawX - initialTouchX).toInt()
                    btnParams.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager?.updateViewLayout(overlayButton, btnParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - initialTouchX)
                    val dy = abs(event.rawY - initialTouchY)
                    if (dx < 15 && dy < 15) {
                        isFullScreenTranslateRequested = true
                        showTranslationCard("Překládám obrazovku...", 3000L)
                    }
                    true
                }
                else -> false
            }
        }

        val cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#D910141C"))
            cornerRadius = 24f
            setStroke(2, Color.parseColor("#664FC3F7"))
        }

        overlayResultCard = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            background = cardBg
            setPadding(36, 26, 36, 26)
            visibility = View.GONE
            setOnClickListener {
                visibility = View.GONE
            }
        }

        val cardParams = WindowManager.LayoutParams(
            (captureWidth * 0.72).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 95
        }

        windowManager?.addView(overlayButton, btnParams)
        windowManager?.addView(overlayResultCard, cardParams)
    }

    private val hideCardRunnable = Runnable {
        overlayResultCard?.visibility = View.GONE
    }

    private fun showTranslationCard(translatedText: String, autoHideMs: Long = 8000L) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideCardRunnable)
            overlayResultCard?.text = translatedText
            overlayResultCard?.visibility = View.VISIBLE
            mainHandler.postDelayed(hideCardRunnable, autoHideMs)
        }
    }

    private fun initDualTts() {
        val progressListener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                busyUntilTime = 0L
                lastSpeechEndTime = System.currentTimeMillis()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                busyUntilTime = 0L
                lastSpeechEndTime = System.currentTimeMillis()
            }
        }

        maleTts = TextToSpeech(this, { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = maleTts?.setLanguage(Locale("cs", "CZ"))
                maleTts?.setSpeechRate(1.04f)
                maleTts?.setPitch(0.94f)
                maleTts?.setOnUtteranceProgressListener(progressListener)
                isMaleReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
                if (isMaleReady) {
                    maleTts?.speak("Dabing připraven.", TextToSpeech.QUEUE_FLUSH, null, "init_m")
                }
            }
        }, "org.k2fsa.sherpa.onnx.tts.engine")

        femaleTts = TextToSpeech(this, { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = femaleTts?.setLanguage(Locale("cs", "CZ"))
                femaleTts?.setSpeechRate(1.05f)
                femaleTts?.setPitch(1.01f)
                femaleTts?.setOnUtteranceProgressListener(progressListener)
                isFemaleReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
            }
        }, "com.google.android.tts")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("DATA")

        if (resultCode == Activity.RESULT_OK && data != null) {
            val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = pm.getMediaProjection(resultCode, data)
            startCaptureLoop()
        }
        return START_NOT_STICKY
    }

    private fun startCaptureLoop() {
