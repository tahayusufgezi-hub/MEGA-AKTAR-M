package com.mega.aktarim

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.*
import java.util.UUID

@Suppress("DEPRECATION", "MissingPermission")
class MainActivity : Activity() {
    private val files = mutableListOf<Uri>()
    private var gatt: BluetoothGatt? = null
    private var chr: BluetoothGattCharacteristic? = null
    private val svcId = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    private val chrId = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    private lateinit var info: TextView
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val blue = Color.parseColor("#1428A0")
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        root.addView(TextView(this).apply { text = "Mega Aktarım"; textSize = 30f; setTextColor(blue) })
        info = TextView(this).apply { text = "Henüz dosya seçilmedi"; setPadding(0, 24, 0, 24) }
        root.addView(info)
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }.also { root.addView(it) }
        btn("Dosya seç") { pick() }
        btn("Paylaş (Bluetooth / Quick Share)") { share() }
        btn("BLE cihaz bul ve bağlan") { scanWithPermission() }
        btn("BLE ile gönder") { sendBle() }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(bar)
        status = TextView(this).apply { text = "Bağlı cihaz yok"; gravity = Gravity.START; setPadding(0, 24, 0, 0) }
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun say(t: String) = ui.post { status.text = t }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, 1)
    }

    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        super.onActivityResult(rc, res, d)
        if (rc != 1 || res != RESULT_OK || d == null) return
        files.clear()
        d.clipData?.let { c -> for (k in 0 until c.itemCount) files.add(c.getItemAt(k).uri) } ?: d.data?.let { files.add(it) }
        info.text = "${files.size} dosya seçildi"
    }

    private fun share() {
        if (files.isEmpty()) { say("Önce dosya seçin."); return }
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Gönder"))
    }

    private fun scanWithPermission() {
        val need = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) scan()
        else requestPermissions(need, 2)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (rc == 2 && r.isNotEmpty() && r.all { it == PackageManager.PERMISSION_GRANTED }) scan() else say("Bluetooth izni gerekli.")
    }

    private fun scan() {
        val ad = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (ad == null || !ad.isEnabled) { say("Bluetooth'u açın."); return }
        val found = LinkedHashMap<String, BluetoothDevice>()
        val sc = ad.bluetoothLeScanner
        val cb = object : ScanCallback() {
            override fun onScanResult(t: Int, r: ScanResult) { found[r.device.address] = r.device }
        }
        sc.startScan(cb); say("Aranıyor…")
        ui.postDelayed({
            sc.stopScan(cb)
            val list = found.values.toList()
            val names = list.map { (it.name ?: "Adsız") + "  " + it.address }.toTypedArray()
            if (list.isEmpty()) say("Cihaz bulunamadı.")
            else AlertDialog.Builder(this).setTitle("Cihaz seçin").setItems(names) { _, k -> connect(list[k]) }.show()
        }, 6000)
    }

    private fun connect(d: BluetoothDevice) {
        say("Bağlanılıyor…")
        gatt = d.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, s: Int, n: Int) {
                if (n == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
                else { chr = null; say("Bağlantı koptu") }
            }
            override fun onServicesDiscovered(g: BluetoothGatt, s: Int) {
                chr = g.getService(svcId)?.getCharacteristic(chrId)
                say(if (chr != null) "Bağlandı: ${d.name ?: d.address}" else "Cihazda gerekli servis yok (FFE0/FFE1).")
            }
        })
    }

    private fun sendBle() {
        val g = gatt; val c = chr
        if (g == null || c == null) { say("Önce bir cihaza bağlanın."); return }
        if (files.isEmpty()) { say("Önce dosya seçin."); return }
        Thread {
            try {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                fun put(x: ByteArray) { c.value = x; g.writeCharacteristic(c); Thread.sleep(15) }
                for ((n, u) in files.withIndex()) {
                    var name = "dosya"; var size = 0L
                    contentResolver.query(u, null, null, null, null)?.use { q ->
                        if (q.moveToFirst()) {
                            name = q.getString(q.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                            size = q.getLong(q.getColumnIndexOrThrow(OpenableColumns.SIZE))
                        }
                    }
                    say("Gönderiliyor (${n + 1}/${files.size}): $name")
                    put("MEGA|$name|$size|${contentResolver.getType(u) ?: "application/octet-stream"}".toByteArray())
                    var done = 0L
                    contentResolver.openInputStream(u)?.use { s ->
                        val buf = ByteArray(180)
                        while (true) {
                            val r = s.read(buf); if (r < 0) break
                            put(buf.copyOf(r)); done += r
                            if (size > 0) ui.post { bar.progress = (done * 100 / size).toInt() }
                        }
                    }
                    put("END".toByteArray())
                }
                say("Tüm dosyalar gönderildi.")
            } catch (e: Exception) { say("Hata: ${e.message}") }
        }.start()
    }

    override fun onDestroy() { gatt?.close(); super.onDestroy() }
}
