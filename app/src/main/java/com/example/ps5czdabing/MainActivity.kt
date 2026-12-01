        findViewById<Button>(R.id.btnStartTv).setOnClickListener {
            val phoneIp = etPhoneIp.text.toString().trim()
            if (phoneIp.isNotEmpty()) {
                prefs.edit().putString("PHONE_IP", phoneIp).apply()
            }
            if (!checkOverlayPermission()) return@setOnClickListener

            val tvIntent = Intent(this, TvSubtitleService::class.java).apply {
                putExtra("PHONE_IP", phoneIp)
            }
            ContextCompat.startForegroundService(this, tvIntent)
            tvStatus.text = "Stav: TV PŘIJÍMAČ BĚŽÍ! Automaticky hledám mobil..."
        }
