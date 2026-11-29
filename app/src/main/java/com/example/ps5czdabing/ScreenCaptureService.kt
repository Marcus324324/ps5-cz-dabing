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
    private var screenWidth = 1080
    private var screenHeight = 2400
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
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("cs", "CZ"))
            tts?.setSpeechRate(1.15f)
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
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "PS5Capture", screenWidth, screenHeight, screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )

        serviceScope.launch {
            while (isActive) {
                delay(1100)
                if (!isProcessing) {
                    captureAndProcess()
                }
            }
        }
    }

    private fun captureAndProcess() {
        val image = imageReader?.acquireLatestImage() ?: return
        isProcessing = true
        try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val fullBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            fullBitmap.copyPixelsFromBuffer(buffer)

            // Orizne jen prostrednich 70 % sirky a spodnich 25 % vysky (ignoruje HUD v rozich)
            val cropLeft = (screenWidth * 0.15).toInt()
            val cropWidth = (screenWidth * 0.70).toInt()
            val cropTop = (fullBitmap.height * 0.75).toInt()
            val cropHeight = fullBitmap.height - cropTop

            val subtitleBitmap = Bitmap.createBitmap(
                fullBitmap,
                cropLeft.coerceAtLeast(0),
                cropTop.coerceAtLeast(0),
                cropWidth.coerceAtMost(fullBitmap.width - cropLeft),
                cropHeight.coerceAtMost(fullBitmap.height - cropTop)
            )
            fullBitmap.recycle()

            val inputImage = InputImage.fromBitmap(subtitleBitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    subtitleBitmap.recycle()
                    val rawText = cleanOcrText(visionText.text)

                    if (isValidSentence(rawText) && !isSimilar(rawText, lastSpokenSubtitle)) {
                        serviceScope.launch {
                            val czechText = translateOffline(rawText)
                            if (czechText.isNotBlank() && isTtsReady) {
                                lastSpokenSubtitle = rawText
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

    // Ocisti text od typickych OCR chyb a prebytecnych mezer
    private fun cleanOcrText(text: String): String {
        return text
            .replace("\n", " ")
            .replace("|", "I")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    // Overi, ze jde o skutecnou vetu a ne o herní ikony, cisla nebo sum z textur
    private fun isValidSentence(text: String): Boolean {
        if (text.length < 10) return false
        val letters = text.count { it.isLetter() }
        val digitsAndSymbols = text.count { !it.isLetter() && !it.isWhitespace() && it !in listOf('.', ',', '!', '?', '\'', '-', ':') }

        // Musi obsahovat prevazne pismena a minimum podivnych znaku
        if (letters < text.length * 0.75) return false
        if (digitsAndSymbols > 2) return false

        // Musi obsahovat alespon 2 slova o delce minimalne 2 pismena
        val realWords = text.split(" ").count { word -> word.count { it.isLetter() } >= 2 }
        return realWords >= 2
    }

    // Porovna podobnost dvou textu (vrati true, pokud jsou shodne z 80 % a vice)
    private fun isSimilar(a: String, b: String): Boolean {
        if (b.isEmpty()) return false
        val s1 = a.lowercase()
        val s2 = b.lowercase()
        if (s1 == s2) return true

        val maxLen = max(s1.length, s2.length)
        if (maxLen == 0) return true
        val distance = levenshteinDistance(s1, s2)
        val similarity = 1.0 - (distance.toDouble() / maxLen)
        return similarity >= 0.80
    }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = IntArray(s2.length + 1) { it }
        for (i in 1..s1.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..s2.length) {
                val temp = dp[j]
                dp[j] = if (s1[i - 1] == s2[j - 1]) prev else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = temp
            }
        }
        return dp[s2.length]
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
            ""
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
