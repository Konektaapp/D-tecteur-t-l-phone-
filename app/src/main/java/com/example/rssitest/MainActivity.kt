package com.example.rssitest

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var info: TextView
    private lateinit var thLabel: TextView
    private lateinit var seek: SeekBar

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        fun btn(t: String, a: () -> Unit) = Button(this).apply { text = t; setOnClickListener { a() } }

        root.addView(TextView(this).apply { text = "Alerte distance (2 téléphones)"; textSize = 20f })
        root.addView(btn("MODE BALISE : ce téléphone reste posé") { start("beacon") })
        root.addView(btn("MODE PORTEUR : ce téléphone reste sur moi") { start("carrier") })
        root.addView(btn("ARRÊTER") { stopService(Intent(this, BleService::class.java)) })

        thLabel = TextView(this).apply { textSize = 15f }
        seek = SeekBar(this).apply {
            max = 50
            progress = BleService.threshold + 95
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    BleService.threshold = p - 95; showThreshold()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(thLabel)
        root.addView(seek)
        root.addView(btn("Définir la limite ICI (distance actuelle)") {
            BleService.avg?.let { seek.progress = it + 95 }
        })
        root.addView(btn("Autoriser l'arrière-plan (batterie)") { batterie() })

        info = TextView(this).apply { textSize = 16f; setPadding(0, 24, 0, 0) }
        root.addView(info)
        setContentView(ScrollView(this).apply { addView(root) })
        showThreshold()
        refresh.run()
    }

    private fun showThreshold() {
        thLabel.text = "Limite d'alerte : ${BleService.threshold} dBm (plus bas = plus loin)"
    }

    private val refresh = object : Runnable {
        override fun run() {
            info.text = "Service : ${if (BleService.running) "ACTIF (${BleService.mode})" else "arrêté"}\n" +
                "État : ${BleService.status}\n" +
                "Signal lissé : ${BleService.avg?.toString() ?: "-"} dBm"
            h.postDelayed(this, 500)
        }
    }

    private fun start(mode: String) {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            need += Manifest.permission.BLUETOOTH_SCAN
            need += Manifest.permission.BLUETOOTH_CONNECT
            need += Manifest.permission.BLUETOOTH_ADVERTISE
        } else need += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            Toast.makeText(this, "Autorise tout, puis rappuie sur le bouton", Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, BleService::class.java).putExtra("mode", mode)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun batterie() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName))
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        else Toast.makeText(this, "Déjà autorisé", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }
}
