package hu.nexaforge.btpair

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private var btAdapter: BluetoothAdapter? = null
    private var socket: BluetoothSocket? = null
    private var outStream: OutputStream? = null
    private var readerThread: Thread? = null
    @Volatile private var listening = false

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var etMessage: EditText
    private lateinit var listAdapter: ArrayAdapter<String>

    private val devices = mutableListOf<BluetoothDevice>()
    private val labels = mutableListOf<String>()

    private val enableBt =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            loadDevices()
        }

    private val requestPerms =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.all { it }) {
                setStatus("Engedélyek rendben. Koppints a Keresésre.")
                loadDevices()
            } else {
                setStatus("Hiányzó Bluetooth / helymeghatározási engedély!")
            }
        }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    dev?.let { addDevice(it) }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    setStatus("Keresés kész (${devices.size} eszköz).")
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    if (dev != null && state == BluetoothDevice.BOND_BONDED) {
                        log("Sikeres párosítás: ${deviceName(dev)}")
                        loadDevices()
                        connectDevice(dev)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btAdapter = btManager.adapter

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        tvStatus = TextView(this).apply {
            text = "Állapot: indítás..."
            textSize = 15f
            setPadding(0, 0, 0, 16)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btnScan = Button(this).apply {
            text = "Keresés"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { startDiscoveryFlow() }
        }

        val btnDisconnect = Button(this).apply {
            text = "Bontás"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { disconnect("Kapcsolat bontva.") }
        }

        btnRow.addView(btnScan)
        btnRow.addView(btnDisconnect)

        val lvDevices = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                320
            )
        }
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        lvDevices.adapter = listAdapter

        lvDevices.setOnItemClickListener { _, _, index, _ ->
            devices.getOrNull(index)?.let { onDeviceSelected(it) }
        }

        val sendRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 12)
        }

        etMessage = EditText(this).apply {
            hint = "Üzenet..."
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnSend = Button(this).apply {
            text = "Küldés"
            setOnClickListener { sendMessage() }
        }

        sendRow.addView(etMessage)
        sendRow.addView(btnSend)

        tvLog = TextView(this).apply {
            text = "--- Napló ---\n"
            textSize = 13f
            setBackgroundColor(Color.parseColor("#1E293B"))
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(20, 20, 20, 20)
        }

        scrollLog = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(tvLog)
        }

        root.addView(tvStatus)
        root.addView(btnRow)
        root.addView(lvDevices)
        root.addView(sendRow)
        root.addView(scrollLog)
        setContentView(root)

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        registerReceiver(btReceiver, filter)

        ensurePermissions()
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
    }

    private fun hasPermissions(): Boolean {
        return requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun ensurePermissions() {
        if (hasPermissions()) {
            loadDevices()
        } else {
            requestPerms.launch(requiredPermissions())
        }
    }

    private fun startDiscoveryFlow() {
        if (!hasPermissions()) {
            ensurePermissions()
            return
        }
        val adapter = btAdapter ?: run {
            setStatus("Nincs Bluetooth adapter ezen a készüléken.")
            return
        }
        if (!adapter.isEnabled) {
            enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        loadDevices()
        try {
            if (adapter.isDiscovering) adapter.cancelDiscovery()
            setStatus("Eszközök keresése...")
            adapter.startDiscovery()
        } catch (e: SecurityException) {
            setStatus("Keresési hiba: ${e.message}")
        }
    }

    private fun loadDevices() {
        devices.clear()
        labels.clear()
        listAdapter.notifyDataSetChanged()

        val adapter = btAdapter ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) return

            adapter.bondedDevices?.forEach { addDevice(it) }
            setStatus("Eszközök: ${devices.size} (koppints a párosításhoz/csatlakozáshoz)")
        } catch (e: SecurityException) {
            setStatus("Nem sikerült betölteni az eszközöket: ${e.message}")
        }
    }

    private fun addDevice(device: BluetoothDevice) {
        if (devices.any { it.address == device.address }) return
        devices.add(device)
        val bonded = isBonded(device)
        val prefix = if (bonded) "[PÁROS]" else "[ÚJ]"
        labels.add("$prefix ${deviceName(device)} (${device.address})")
        listAdapter.notifyDataSetChanged()
    }

    private fun onDeviceSelected(device: BluetoothDevice) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                ensurePermissions()
                return
            }
            btAdapter?.cancelDiscovery()
            if (device.bondState == BluetoothDevice.BOND_BONDED) {
                connectDevice(device)
            } else {
                val ok = device.createBond()
                val msg = if (ok) "Párosítás indítva: ${deviceName(device)}" else "Párosítás sikertelen"
                setStatus(msg)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        } catch (e: SecurityException) {
            setStatus("Jogosultsági hiba: ${e.message}")
        }
    }

    private fun connectDevice(device: BluetoothDevice) {
        disconnect(null)
        setStatus("Csatlakozás: ${deviceName(device)}...")

        Thread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) {
                    runOnUiThread { setStatus("Hiányzik a BLUETOOTH_CONNECT engedély.") }
                    return@Thread
                }

                val btSocket = device.createRfcommSocketToServiceRecord(sppUuid)
                btSocket.connect()
                val out = btSocket.outputStream
                val reader = BufferedReader(InputStreamReader(btSocket.inputStream))

                socket = btSocket
                outStream = out
                listening = true

                runOnUiThread {
                    setStatus("Csatlakozva: ${deviceName(device)}")
                    log("Kapcsolódva: ${device.address}")
                }

                readerThread = Thread {
                    try {
                        while (listening) {
                            val line = reader.readLine() ?: break
                            runOnUiThread { log("Bejövő: $line") }
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (listening) {
                            runOnUiThread { disconnect("Kapcsolat megszakadt.") }
                        }
                    }
                }.apply { start() }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("Csatlakozási hiba: ${e.message ?: "ismeretlen"}")
                    log("Hiba: ${e.message ?: e.toString()}")
                }
            }
        }.start()
    }

    private fun sendMessage() {
        val msg = etMessage.text.toString().trim()
        if (msg.isEmpty()) return
        val out = outStream
        if (out == null || socket?.isConnected != true) {
            Toast.makeText(this, "Előbb csatlakozz egy eszközhöz!", Toast.LENGTH_SHORT).show()
            return
        }

        Thread {
            try {
                out.write((msg + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
                runOnUiThread {
                    log("Küldve: $msg")
                    etMessage.setText("")
                }
            } catch (e: Exception) {
                runOnUiThread { log("Küldési hiba: ${e.message ?: e.toString()}") }
            }
        }.start()
    }

    private fun disconnect(reason: String?) {
        listening = false
        try { outStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        outStream = null
        socket = null
        if (reason != null) {
            setStatus(reason)
            log(reason)
        }
    }

    private fun deviceName(device: BluetoothDevice): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) device.address else (device.name ?: "Névtelen eszköz")
        } catch (_: SecurityException) {
            device.address
        }
    }

    private fun isBonded(device: BluetoothDevice): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) false else device.bondState == BluetoothDevice.BOND_BONDED
        } catch (_: SecurityException) {
            false
        }
    }

    private fun setStatus(text: String) {
        tvStatus.text = "Állapot: $text"
    }

    private fun log(line: String) {
        tvLog.append("$line\n")
        scrollLog.post { scrollLog.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        disconnect(null)
        try {
            unregisterReceiver(btReceiver)
        } catch (_: Exception) {
        }
    }
}