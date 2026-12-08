package com.example.rssitest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.*
import android.speech.tts.TextToSpeech
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

@SuppressLint("MissingPermission")
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var deviceLabel: TextView
    private lateinit var tts: TextToSpeech
    private val adapter: BluetoothAdapter? by lazy {
        (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private var target: BluetoothDevice? = null
    private var gatt: BluetoothGatt? = null
    private var discovering = false
    private val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // ---------- UI ----------
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        deviceLabel = TextView(this).apply { text = "Aucun casque choisi"; textSize = 16f }
        fun btn(t: String, a: () -> Unit) = Button(this).apply { text = t; setOnClickListener { a() } }
        root.addView(deviceLabel)
        root.addView(btn("1. Choisir le casque (appairé)") { pickDevice() })
        root.addView(btn("2. Test RSSI via GATT (BLE)") { toggleGatt() })
        root.addView(btn("3. Test RSSI via découverte") { toggleDiscovery() })
        root.addView(btn("Tester la voix forte") { alert("Attention, vous vous éloignez de votre téléphone") })
        root.addView(btn("Effacer le journal") { logView.text = "" })
        logView = TextView(this).apply { textSize = 13f; typeface = android.graphics.Typeface.MONOSPACE }
        scroll = ScrollView(this).apply { addView(logView) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts.language = Locale.FRENCH }

        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        registerReceiver(receiver, f)
        askPermissions()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(receiver)
        gatt?.close()
        if (adapter?.isDiscovering == true) adapter?.cancelDiscovery()
        tts.shutdown()
    }

    private fun askPermissions() {
        val p = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (p.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })
            requestPermissions(p, 1)
    }

    private fun log(m: String) = runOnUiThread {
        logView.append("${ts.format(Date())}  $m\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // ---------- Choix du casque ----------
    private fun pickDevice() {
        val list = adapter?.bondedDevices?.toList() ?: emptyList()
        if (list.isEmpty()) { log("Aucun appareil appairé. Appaire le casque dans les réglages Bluetooth."); return }
        val names = list.map { "${it.name} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Ton casque itel")
            .setItems(names) { _, i ->
                target = list[i]
                deviceLabel.text = "Casque : ${names[i]}"
                log("Choisi : ${names[i]}")
            }.show()
    }

    // ---------- Distance estimée ----------
    private fun distance(rssi: Int, txPower: Int = -59, n: Double = 2.5) =
        Math.pow(10.0, (txPower - rssi) / (10 * n))

    // ---------- Méthode 2 : GATT ----------
    private fun toggleGatt() {
        val d = target ?: return log("Choisis d'abord le casque.")
        if (gatt != null) { gatt?.close(); gatt = null; log("GATT arrêté"); return }
        log("Connexion GATT (BLE)…")
        gatt = d.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("GATT connecté"); g.readRemoteRssi()
            } else {
                log("GATT impossible/déconnecté (status=$status) -> ce casque ne se prête sans doute pas au RSSI BLE")
                g.close(); gatt = null
            }
        }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS)
                log("GATT RSSI %d dBm  ~%.1f m".format(rssi, distance(rssi)))
            handler.postDelayed({ gatt?.readRemoteRssi() }, 1000)
        }
    }

    // ---------- Méthode 3 : découverte ----------
    private val discoveryLoop = object : Runnable {
        override fun run() {
            if (!discovering) return
            adapter?.cancelDiscovery()
            adapter?.startDiscovery()
            handler.postDelayed(this, 13000)
        }
    }

    private fun toggleDiscovery() {
        if (target == null) return log("Choisis d'abord le casque.")
        discovering = !discovering
        if (discovering) { log("Découverte lancée…"); discoveryLoop.run() }
        else { adapter?.cancelDiscovery(); log("Découverte arrêtée") }
    }

    // ---------- Récepteur Bluetooth ----------
    @Suppress("DEPRECATION")
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
            val mine = d.address == target?.address
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> if (mine) {
                    val r = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    log("DECOUVERTE RSSI %d dBm  ~%.1f m".format(r, distance(r)))
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> if (mine) log("Casque CONNECTÉ")
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (mine) {
                    log("Casque DÉCONNECTÉ -> alerte")
                    alert("Attention, vous avez laissé votre téléphone")
                }
            }
        }
    }

    // ---------- Voix forte ----------
    private fun alert(text: String) {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val p = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM) }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, "alert")
    }
}
