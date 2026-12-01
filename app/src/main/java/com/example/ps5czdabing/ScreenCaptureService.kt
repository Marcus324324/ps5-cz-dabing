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

    private val femaleNames = setOf(
        "lucia", "woman", "girl", "lady", "female", "mother", "mom", "sister",
        "wife", "girlfriend", "queen", "princess", "actress", "waitress", "nurse"
    )

    override fun onCreate() {
        super.onCreate()
        initDualTts()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, "dabing_channel")
            .setContentTitle("PS5 CZ Dabing aktivní (Auto M/Ž)")
            .setContentText("Snímám titulky a střídám hlasy...")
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
                        .replace("\n", ". ")
                        .replace(Regex("\\b\\d{1,2}:\\d{2}\\b"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()

                    val wordsCount = rawText.split(" ").count { word -> word.count { it.isLetter() } >= 2 }

                    if (rawText.length >= 10 && wordsCount >= 2 && !isSimilar(rawText, lastSpokenSubtitle)) {
                        serviceScope.launch {
                            val parsed = parseSpeakerAndText(rawText)
                            val czechText = humanizeCzechSpeech(translateOffline(parsed.cleanText))

                            if (czechText.isNotBlank() && (isMaleReady || isFemaleReady)) {
                                lastSpokenSubtitle = rawText
                                val safetyTimeout = (czechText.length * 65L).coerceIn(1400L, 5500L)
                                busyUntilTime = System.currentTimeMillis() + safetyTimeout

                                speakWithSelectedVoice(czechText, parsed.speakerName)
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
