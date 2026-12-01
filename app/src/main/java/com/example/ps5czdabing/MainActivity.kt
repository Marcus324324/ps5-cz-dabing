package com.example.ps5czdabing

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var tvStatus: TextView
    private lateinit var tvDeviceIp: TextView
    private lateinit var etApiKey: EditText
    private lateinit var etPhoneIp: EditText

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
        tvDeviceIp = findViewById(R.id.tvDeviceIp)
        etApiKey = findViewById(R.id.etApiKey)
        etPhoneIp = findViewById(R.id.etPhoneIp)

        tvDeviceIp.text = "Wi-Fi IP tohoto zařízení: ${getLocalIpAddress()}"

        val prefs = getSharedPreferences("ps5_dabing_prefs", Context.MODE_PRIVATE)
        etApiKey.setText(prefs.getString("GEMINI_API_KEY", ""))
        etPhoneIp.setText(prefs.getString("PHONE_IP", ""))

        findViewById<Button>(R.id.btnSaveKey).setOnClickListener {
            val key = etApiKey.text.toString().trim()
            prefs.edit().putString("GEMINI_API_KEY", key).apply()
            Toast.makeText(this, "API klíč uložen", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val key = prefs.getString("GEMINI_API_KEY", "") ?: ""
            if (key.isEmpty()) {
                Toast.makeText(this, "Nejprve vložte a uložte Gemini API klíč!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!checkOverlayPermission()) return@setOnClickListener
            startActivityForResult(projectionManager.createScreenCaptureIntent(), 100)
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, TvSubtitleService::class.java))
            tvStatus.text = "Stav: Zastaveno."
        }

        findViewById<Button>(R.id.btnStartTv).setOnClickListener {
            val phoneIp = etPhoneIp.text.toString().trim()
            if (phoneIp.isEmpty()) {
                Toast.makeText(this, "Zadejte IP adresu mobilu!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            prefs.edit().putString("PHONE_IP", phoneIp).apply()
            if (!checkOverlayPermission()) return@setOnClickListener

            val tvIntent = Intent(this, TvSubtitleService::class.java).apply {
                putExtra("PHONE_IP", phoneIp)
            }
            ContextCompat.startForegroundService(this, tvIntent)
            tvStatus.text = "Stav: TV PŘIJÍMAČ BĚŽÍ! Přepněte na HDMI s PS5."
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

    @Suppress("DEPRECATION")
    private fun getLocalIpAddress(): String {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ip = Formatter.formatIpAddress(wm.connectionInfo.ipAddress)
            if (ip == "0.0.0.0" || ip.isNullOrEmpty()) "Nepřipojeno k Wi-Fi" else ip
        } catch (e: Exception) {
            "Neznámá IP"
        }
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
            tvStatus.text = "Stav: DABING + VYSÍLÁNÍ DO TV BĚŽÍ! Otevřete PS Remote Play."
        }
    }
}
