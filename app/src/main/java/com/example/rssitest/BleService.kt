package com.example.rssitest

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.*
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@SuppressLint("MissingPermission")
class BleService : Service() {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000a11c-0000-1000-8000-00805f9b34fb")
        const val CHANNEL = "ble_guard"
        @Volatile var running = false
        @Volatile var mode = ""
        @Volatile var threshold = -75
        @Volatile var avg: Int? = null
        @Volatile var status = "Arrêté"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val samples = ArrayList<Int>()
    private var lastSeen = 0L
    private var weakCount = 0
    private var lastAlert = 0L
    private var scanner: BluetoothLeScanner? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val m = i?.getStringExtra("mode")
        if (m == null) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        mode = m
        startFg()
        val bt = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (bt == null || !bt.isEnabled) {
            status = "Bluetooth désactivé"; stopSelf(); return START_NOT_STICKY
        }
        running = true
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alerte:ble").apply { acquire(8 * 60 * 60 * 1000L) }
        if (mode == "beacon") startBeacon(bt) else startCarrier(bt)
        return START_NOT_STICKY
    }

    // ---------- Balise : émet un signal BLE ----------
    private fun startBeacon(bt: android.bluetooth.BluetoothAdapter) {
        advertiser = bt.bluetoothLeAdvertiser
        if (advertiser == null) { status = "Ce téléphone ne peut pas émettre en BLE"; return }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        advertiser?.startAdvertising(settings, data, advCb)
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartSuccess(s: AdvertiseSettings?) { status = "Balise active : signal émis" }
        override fun onStartFailure(code: Int) { status = "Échec de l'émission (code $code)" }
    }

    // ---------- Porteur : mesure le signal et parle ----------
    private fun startCarrier(bt: android.bluetooth.BluetoothAdapter) {
        tts = TextToSpeech(this) {
            if (it == TextToSpeech.SUCCESS) { tts?.language = Locale.FRENCH; ttsReady = true }
        }
        scanner = bt.bluetoothLeScanner
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        lastSeen = SystemClock.elapsedRealtime()
        status = "Recherche de la balise…"
        scanner?.startScan(listOf(filter), settings, scanCb)
        handler.postDelayed(checkLoop, 1000)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            lastSeen = SystemClock.elapsedRealtime()
            samples.add(r.rssi)
            if (samples.size > 6) samples.removeAt(0)
            avg = samples.average().roundToInt()
        }
        override fun onScanFailed(code: Int) { status = "Échec du scan (code $code)" }
    }

    private val checkLoop = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val lost = now - lastSeen > 6000
            if (lost) { samples.clear(); avg = null }
            val a = avg
            val weak = a != null && a < threshold
            if (lost || weak) weakCount++ else weakCount = 0
            status = when {
                lost -> "Balise introuvable (trop loin ou éteinte)"
                weak -> "TROP LOIN : $a dBm"
                else -> "OK : $a dBm"
            }
            if (weakCount >= 3 && now - lastAlert > 7000) {
                lastAlert = now
                speak("Attention, vous vous éloignez de votre téléphone")
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val p = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM) }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, p, "alert")
    }

    // ---------- Notification obligatoire (service au premier plan) ----------
    private fun startFg() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Surveillance", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val n = b.setContentTitle(if (mode == "beacon") "Balise active" else "Surveillance de distance active")
            .setContentText("Touchez pour ouvrir")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { scanner?.stopScan(scanCb) } catch (_: Exception) {}
        try { advertiser?.stopAdvertising(advCb) } catch (_: Exception) {}
        tts?.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        running = false; avg = null; status = "Arrêté"
        super.onDestroy()
    }
}
