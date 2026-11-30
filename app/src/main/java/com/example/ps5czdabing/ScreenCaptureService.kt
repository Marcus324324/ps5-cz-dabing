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

    // Známá ženská jména v titulcích (pro přesné určení hlasu)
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

        // 1. Mužský hlas (Next-gen Kaldi - Jirka)
        maleTts = TextToSpeech(this, { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = maleTts?.setLanguage(Locale("cs", "CZ"))
                maleTts?.setSpeechRate(1.22f)
                maleTts?.setPitch(0.95f)
                maleTts?.setOnUtteranceProgressListener(progressListener)
                isMaleReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
                if (isMaleReady) {
                    maleTts?.speak("Dabing připraven", TextToSpeech.QUEUE_FLUSH, null, "init_m")
                }
            }
        }, "org.k2fsa.sherpa.onnx.tts.engine")

        // 2. Ženský hlas (Google TTS)
        femaleTts = TextToSpeech(this, { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = femaleTts?.setLanguage(Locale("cs", "CZ"))
                femaleTts?.setSpeechRate(1.22f)
                femaleTts?.setPitch(1.02f)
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
                        .replace("\n", " ")
                        .replace(Regex("\\b\\d{1,2}:\\d{2}\\b"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()

                    val wordsCount = rawText.split(" ").count { word -> word.count { it.isLetter() } >= 2 }

                    if (rawText.length >= 10 && wordsCount >= 2 && !isSimilar(rawText, lastSpokenSubtitle)) {
                        serviceScope.launch {
                            // Rozpoznání mluvčího a očištění textu před překladem
                            val parsed = parseSpeakerAndText(rawText)
                            val czechText = translateOffline(parsed.cleanText)

                            if (czechText.isNotBlank() && (isMaleReady || isFemaleReady)) {
                                lastSpokenSubtitle = rawText
                                val safetyTimeout = (czechText.length * 48L).coerceIn(1200L, 4200L)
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
        // Pokud je na začátku jméno mluvčího (max 18 znaků před dvojtečkou)
        if (colonIndex in 2..18) {
            val possibleName = raw.substring(0, colonIndex).trim()
            val rest = raw.substring(colonIndex + 1).trim()
            if (rest.length >= 4 && possibleName.all { it.isLetter() || it == ' ' || it == '.' }) {
                return ParsedSubtitle(possibleName.lowercase(), rest)
            }
        }
        return ParsedSubtitle("", raw)
    }

