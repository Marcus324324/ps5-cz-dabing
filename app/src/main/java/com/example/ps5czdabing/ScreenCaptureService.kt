package com.example.ps5czdabing

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.DisplayMetrics
import android.view.WindowManager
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
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service(), TextToSpeech.OnInitListener {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastSpokenSubtitle = ""
    private var isProcessing = false
    private var busyUntilTime = 0L

    private var captureWidth = 2400
    private var captureHeight = 1080
    private var screenDensity = 420

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this, this)
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ Dabing aktivní")
            .setContentText("Snímám titulky ve spodní části obrazovky...")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        startForeground(1, notification)

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        captureWidth = max(metrics.widthPixels, metrics.heightPixels)
        captureHeight = min(metrics.widthPixels, metrics.heightPixels)
        screenDensity = metrics.densityDpi
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("cs", "CZ"))
            tts?.setSpeechRate(1.22f)
            tts?.setPitch(0.95f)

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    busyUntilTime = 0L
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    busyUntilTime = 0L
                }
            })

            isTtsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
            tts?.speak("Dabing připraven", TextToSpeech.QUEUE_FLUSH, null, "init")
        }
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
                if (!isProcessing && now >= busyUntilTime) {
                    captureAndProcess()
                }
            }
        }
    }

    private fun captureAndProcess() {
        val image = imageReader?.acquireLatestImage() ?: return
        isProcessing = true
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

            val cropLeft = (w * 0.12).toInt()
            val cropWidth = (w * 0.68).toInt()
            val cropTop = (h * 0.65).toInt()
            val cropHeight = (h * 0.27).toInt()

            val subtitleBitmap = Bitmap.createBitmap(
                fullBitmap,
                cropLeft.coerceAtLeast(0),
                cropTop.coerceAtLeast(0),
                cropWidth.coerceAtMost(w - cropLeft),
                cropHeight.coerceAtMost(h - cropTop)
            )
            fullBitmap.recycle()

            val inputImage = InputImage.fromBitmap(subtitleBitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    subtitleBitmap.recycle()
                    val rawText = visionText.text
                        .replace("\n", " ")
                        .replace(Regex("\\b\\d{1,2}:\\d{2}\\b"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()

                    val wordsCount = rawText.split(" ").count { word -> word.count { it.isLetter() } >= 2 }

                    if (rawText.length >= 10 && wordsCount >= 2 && !isSimilar(rawText, lastSpokenSubtitle)) {
                        serviceScope.launch {
                            val czechText = translateOffline(rawText)
                            if (czechText.isNotBlank() && isTtsReady) {
                                lastSpokenSubtitle = rawText
                                val safetyTimeout = (czechText.length * 48L).coerceIn(1200L, 4200L)
                                busyUntilTime = System.currentTimeMillis() + safetyTimeout
                                tts?.speak(czechText, TextToSpeech.QUEUE_FLUSH, null, "sub_id")
                            }
                            isProcessing = false
                        }
                    } else {
                        isProcessing = false
                    }
                }
                .addOnFailureListener {
                    subtitleBitmap.recycle()
                    isProcessing = false
                }
        } catch (e: Exception) {
            isProcessing = false
        } finally {
            image.close()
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
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        tts?.stop()
        tts?.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
