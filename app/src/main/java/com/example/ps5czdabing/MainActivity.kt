package com.example.ps5czdabing

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var tvStatus: TextView
    private lateinit var tvConnectionState: TextView
    private lateinit var etApiKey: EditText
    private lateinit var swDubbing: Switch
    private lateinit var subtitlePreview: SubtitlePreviewView
    private lateinit var btnLockPosition: Button
    private lateinit var tvWidthLabel: TextView
    private lateinit var tvFontSizeLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        tvStatus = findViewById(R.id.tvStatus)
        tvConnectionState = findViewById(R.id.tvConnectionState)
        etApiKey = findViewById(R.id.etApiKey)
        swDubbing = findViewById(R.id.swDubbing)
        subtitlePreview = findViewById(R.id.subtitlePreview)
        btnLockPosition = findViewById(R.id.btnLockPosition)
        tvWidthLabel = findViewById(R.id.tvWidthLabel)
        tvFontSizeLabel = findViewById(R.id.tvFontSizeLabel)

        val prefs = getSharedPreferences("ps5_dabing_prefs", Context.MODE_PRIVATE)
        etApiKey.setText(prefs.getString("GEMINI_API_KEY", ""))

        val savedDubbing = prefs.getBoolean("DUBBING_ENABLED", true)
        val savedX = prefs.getFloat("SUB_X", 0.50f)
        val savedY = prefs.getFloat("SUB_Y", 0.85f)
        val savedW = prefs.getFloat("SUB_W", 0.75f)
        val savedF = prefs.getFloat("SUB_F", 1.00f)
        val savedLock = prefs.getBoolean("SUB_LOCKED", false)

        swDubbing.isChecked = savedDubbing
        subtitlePreview.subCenterXRatio = savedX
        subtitlePreview.subCenterYRatio = savedY
        subtitlePreview.subWidthRatio = savedW
        subtitlePreview.isLocked = savedLock
        updateLockButtonUi(savedLock)

        val seekWidth = findViewById<SeekBar>(R.id.seekWidth)
        val seekFontSize = findViewById<SeekBar>(R.id.seekFontSize)

        val widthPercent = (savedW * 100).toInt().coerceIn(40, 100)
        seekWidth.progress = widthPercent - 40
        tvWidthLabel.text = "Šířka titulků: $widthPercent %"

        val fontPercent = (savedF * 100).toInt().coerceIn(60, 160)
        seekFontSize.progress = fontPercent - 60
        tvFontSizeLabel.text = "Velikost písma: $fontPercent %"

        swDubbing.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("DUBBING_ENABLED", isChecked).apply()
            ScreenCaptureService.dubbingEnabled = isChecked
        }

        subtitlePreview.onPositionChanged = { xRatio, yRatio ->
            prefs.edit().putFloat("SUB_X", xRatio).putFloat("SUB_Y", yRatio).apply()
            ScreenCaptureService.tvSubX = xRatio
            ScreenCaptureService.tvSubY = yRatio
        }

        btnLockPosition.setOnClickListener {
            val newLock = !subtitlePreview.isLocked
            subtitlePreview.isLocked = newLock
            subtitlePreview.invalidate()
            prefs.edit().putBoolean("SUB_LOCKED", newLock).apply()
            updateLockButtonUi(newLock)
        }

        seekWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 40 + progress
                val ratio = pct / 100f
                tvWidthLabel.text = "Šířka titulků: $pct %"
                subtitlePreview.subWidthRatio = ratio
                subtitlePreview.invalidate()
                prefs.edit().putFloat("SUB_W", ratio).apply()
                ScreenCaptureService.tvSubW = ratio
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 60 + progress
                val scale = pct / 100f
                tvFontSizeLabel.text = "Velikost písma: $pct %"
                prefs.edit().putFloat("SUB_F", scale).apply()
                ScreenCaptureService.tvSubF = scale
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val layoutApiSettings = findViewById<LinearLayout>(R.id.layoutApiSettings)
        findViewById<Button>(R.id.btnToggleSettings).setOnClickListener {
            layoutApiSettings.visibility = if (layoutApiSettings.visibility == View.GONE) View.VISIBLE else View.GONE
        }

        findViewById<Button>(R.id.btnSaveKey).setOnClickListener {
            val key = etApiKey.text.toString().trim()
            prefs.edit().putString("GEMINI_API_KEY", key).apply()
            Toast.makeText(this, "API klíč uložen", Toast.LENGTH_SHORT).show()
            layoutApiSettings.visibility = View.GONE
        }

        findViewById<Button>(R.id.btnModeTv).setOnClickListener {
            if (!checkOverlayPermission()) return@setOnClickListener
            val tvIntent = Intent(this, TvSubtitleService::class.java)
            ContextCompat.startForegroundService(this, tvIntent)
            tvConnectionState.text = "Režim: TELEVIZE TCL • Hledám telefon..."
            tvStatus.text = "Stav: Připraveno na TV. Přepni televizi na HDMI z PS5."
        }

        findViewById<Button>(R.id.btnModePhone).setOnClickListener {
            if (!checkOverlayPermission()) return@setOnClickListener
            ScreenCaptureService.dubbingEnabled = swDubbing.isChecked
            ScreenCaptureService.tvSubX = subtitlePreview.subCenterXRatio
            ScreenCaptureService.tvSubY = subtitlePreview.subCenterYRatio
            ScreenCaptureService.tvSubW = subtitlePreview.subWidthRatio
            ScreenCaptureService.tvSubF = (60 + seekFontSize.progress) / 100f
            startActivityForResult(projectionManager.createScreenCaptureIntent(), 100)
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, TvSubtitleService::class.java))
            tvConnectionState.text = "Zastaveno"
            tvStatus.text = "Stav: Služby zastaveny."
        }
    }

    private fun updateLockButtonUi(locked: Boolean) {
        if (locked) {
            btnLockPosition.text = "Zamčeno"
            btnLockPosition.setTextColor(Color.parseColor("#FFB74D"))
        } else {
            btnLockPosition.text = "Odemčeno"
            btnLockPosition.setTextColor(Color.parseColor("#4CAF50"))
        }
    }

    private fun checkOverlayPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Povolte prosím zobrazování přes jiné aplikace", Toast.LENGTH_LONG).show()
            val overlayIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(overlayIntent)
            return false
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra("RESULT_CODE", resultCode)
                putExtra("DATA", data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            tvConnectionState.text = "Režim: TELEFON • Vysílám titulky do TV + Dabing"
            tvStatus.text = "Stav: BĚŽÍ! Otevři PS Remote Play."
        }
    }
}
