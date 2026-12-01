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
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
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
import org.json.JSONObject
import java.net.ServerSocket
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    companion object {
        @Volatile var dubbingEnabled = true
        @Volatile var tvSubX = 0.50f
        @Volatile var tvSubY = 0.85f
        @Volatile var tvSubW = 0.75f
        @Volatile var tvSubF = 1.00f
    }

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

    @Volatile
    private var latestTvSubtitle = ""
    private var tvServerSocket: ServerSocket? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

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
        startTvBroadcastServer()
        registerNsdService(8765)

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ Dabing + Auto TV")
            .setContentText("Aktivní vysílání titulků do TV TCL")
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

    private fun registerNsdService(port: Int) {
        try {
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "PS5CZDabing"
                serviceType = "_http._tcp."
                setPort(port)
            }
            nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {}
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            }
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (_: Exception) {
        }
    }

    private fun startTvBroadcastServer() {
        serviceScope.launch {
            try {
                tvServerSocket = ServerSocket(8765)
                while (isActive) {
                    val client = tvServerSocket?.accept() ?: break
                    launch {
                        try {
                            client.getInputStream().bufferedReader().readLine()
                            val json = JSONObject().apply {
                                put("text", latestTvSubtitle)
                                put("x", tvSubX.toDouble())
                                put("y", tvSubY.toDouble())
                                put("w", tvSubW.toDouble())
                                put("f", tvSubF.toDouble())
                            }.toString()
                            val body = json.toByteArray(Charsets.UTF_8)
                            val header = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json; charset=UTF-8\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            val out = client.getOutputStream()
                            out.write(header.toByteArray(Charsets.UTF_8))
                            out.write(body)
                            out.flush()
                        } catch (_: Exception) {
                        } finally {
                            try { client.close() } catch (_: Exception) {}
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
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
                if (isMaleReady && dubbingEnabled) {
                    maleTts?.speak("Dabing i televize připraveny.", TextToSpeech.QUEUE_FLUSH, null, "init_m")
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
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "PS5Capture", captureWidth, captureHeight, screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )

        serviceScope.launch {
            while (isActive) {
                delay(450)
                val now = System.currentTimeMillis()
                if (!isProcessing && (isFullScreenTranslateRequested || now >= busyUntilTime)) {
                    captureAndProcess()
                }
            }
        }
    }
    private fun captureAndProcess() {
        val image = imageReader?.acquireLatestImage() ?: return
        isProcessing = true
        val translateFull = isFullScreenTranslateRequested
        if (translateFull) {
            isFullScreenTranslateRequested = false
        }

        try {
            val plane = image.planes.first()
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val fullBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            fullBitmap.copyPixelsFromBuffer(buffer)

            val w = fullBitmap.width
            val h = fullBitmap.height

            val targetBitmap = if (translateFull) {
                Bitmap.createBitmap(fullBitmap, 0, 0, w, h)
            } else {
                val cropLeft = (w * 0.12).toInt()
                val cropWidth = (w * 0.68).toInt()
                val cropTop = (h * 0.65).toInt()
                val cropHeight = (h * 0.27).toInt()
                Bitmap.createBitmap(
                    fullBitmap,
                    cropLeft.coerceAtLeast(0),
                    cropTop.coerceAtLeast(0),
                    cropWidth.coerceAtMost(w - cropLeft),
                    cropHeight.coerceAtMost(h - cropTop)
                )
            }
            fullBitmap.recycle()

            val inputImage = InputImage.fromBitmap(targetBitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    targetBitmap.recycle()

                    if (translateFull) {
                        val lines = ArrayList<String>()
                        for (block in visionText.textBlocks) {
                            val clean = block.text.replace("\n", " ").trim()
                            if (clean.length >= 2 && clean != "CZ") {
                                lines.add(clean)
                            }
                        }

                        if (lines.isEmpty()) {
                            showTranslationCard("Na obrazovce nebyl nalezen žádný text.", 3500L)
                            isProcessing = false
                        } else {
                            serviceScope.launch {
                                val translatedList = ArrayList<String>()
                                for (line in lines) {
                                    translatedList.add(translateOffline(line))
                                }
                                val finalOutput = translatedList.joinToString("\n• ", prefix = "• ")
                                latestTvSubtitle = finalOutput
                                showTranslationCard(finalOutput, 9000L)
                                isProcessing = false
                            }
                        }
                        return@addOnSuccessListener
                    }

                    val rawText = visionText.text
                        .replace("\n", ". ")
                        .replace(Regex("\\b\\d{1,2}:\\d{2}\\b"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()

                    val wordsCount = rawText.split(" ").count { word -> word.count { it.isLetter() } >= 2 }

                    if (rawText.length >= 10 && wordsCount >= 2 && !isSimilar(rawText, lastSpokenSubtitle)) {
                        serviceScope.launch {
                            val parsed = parseSpeakerAndText(rawText)
                            val translated = translateOffline(parsed.cleanText)
                            val czechText = humanizeCzechSpeech(translated)

                            if (czechText.isNotBlank()) {
                                lastSpokenSubtitle = rawText
                                latestTvSubtitle = czechText
                                if (dubbingEnabled && (isMaleReady || isFemaleReady)) {
                                    val safetyTimeout = (czechText.length * 65L).coerceIn(1400L, 5500L)
                                    busyUntilTime = System.currentTimeMillis() + safetyTimeout
                                    speakWithSelectedVoice(czechText, parsed.speakerName)
                                } else {
                                    busyUntilTime = System.currentTimeMillis() + 900L
                                }
                            }
                            isProcessing = false
                        }
                    } else {
                        isProcessing = false
                    }
                }
                .addOnFailureListener {
                    targetBitmap.recycle()
                    isProcessing = false
                }
        } catch (e: Exception) {
            isProcessing = false
        } finally {
            image.close()
        }
    }

    private data class ParsedSubtitle(val speakerName: String, val cleanText: String)

    private fun parseSpeakerAndText(raw: String): ParsedSubtitle {
        val colonIndex = raw.indexOf(':')
        if (colonIndex in 2..18) {
            val possibleName = raw.substring(0, colonIndex).trim()
            val rest = raw.substring(colonIndex + 1).trim()
            if (rest.length >= 4 && possibleName.all { it.isLetter() || it == ' ' || it == '.' }) {
                return ParsedSubtitle(possibleName.lowercase(), rest)
            }
        }
        return ParsedSubtitle("", raw)
    }

    private fun humanizeCzechSpeech(text: String): String {
        return text
            .replace("...", ", ")
            .replace(" - ", ", ")
            .replace(" – ", ", ")
            .replace("..", ".")
            .replace(".,", ",")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun speakWithSelectedVoice(text: String, speaker: String) {
        val now = System.currentTimeMillis()

        if (speaker.isNotEmpty()) {
            val isFemaleName = femaleNames.any { speaker.contains(it) } ||
                    (speaker.endsWith("a") && speaker != "joshua" && speaker != "luca")
            useMaleNext = !isFemaleName
            lastSpeaker = speaker
        } else {
            if (lastSpeechEndTime > 0L && (now - lastSpeechEndTime) < 3500L) {
                useMaleNext = !useMaleNext
            } else {
                useMaleNext = true
            }
            lastSpeaker = ""
        }

        if (useMaleNext && isMaleReady) {
            femaleTts?.stop()
            maleTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sub_m")
        } else if (!useMaleNext && isFemaleReady) {
            maleTts?.stop()
            femaleTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sub_f")
        } else if (isMaleReady) {
            maleTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sub_m")
        } else if (isFemaleReady) {
            femaleTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sub_f")
        }
    }

    private fun isSimilar(a: String, b: String): Boolean {
        if (b.isEmpty()) return false
        val s1 = a.lowercase()
        val s2 = b.lowercase()
        if (s1 == s2) return true

        val set1 = s1.split(" ").filter { it.length > 1 }.toSet()
        val set2 = s2.split(" ").filter { it.length > 1 }.toSet()
        if (set1.isEmpty() || set2.isEmpty()) return s1 == s2

        val commonWords = set1.intersect(set2).size
        val similarity = commonWords.toDouble() / max(set1.size, set2.size)
        return similarity >= 0.70
    }

    private val offlineTranslator by lazy {
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.CZECH)
            .build()
        Translation.getClient(options)
    }

    private fun translateOffline(englishText: String): String {
        return try {
            Tasks.await(offlineTranslator.downloadModelIfNeeded())
            Tasks.await(offlineTranslator.translate(englishText))
        } catch (e: Exception) {
            "Stahuji slovník"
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
        try { registrationListener?.let { nsdManager?.unregisterService(it) } } catch (_: Exception) {}
        try { tvServerSocket?.close() } catch (_: Exception) {}
        mainHandler.removeCallbacks(hideCardRunnable)
        overlayButton?.let { windowManager?.removeView(it) }
        overlayResultCard?.let { windowManager?.removeView(it) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        maleTts?.stop()
        maleTts?.shutdown()
        femaleTts?.stop()
        femaleTts?.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
