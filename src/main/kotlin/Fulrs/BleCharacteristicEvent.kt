package com.example.earbudsapp.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.util.UUID

// Szabványos BLE UUID-k (Battery Service, Battery Level, CCCD descriptor)
private val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
private val BATTERY_CHAR_UUID: UUID = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")
private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

data class BleCharacteristicEvent(
    val characteristicUuid: UUID,
    val rawBytes: ByteArray,
    val hexString: String,
    val type: EventType
) {
    enum class EventType { READ, WRITE_RESULT, NOTIFY }
}

/**
 * GATT műveletkezelő a fülhallgató karakterisztikáihoz (olvasás, írás, élő értesítések).
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleGattOperations {

    private val tag = "BleGattOperations"
    private var gatt: BluetoothGatt? = null

    private val _events = MutableSharedFlow<BleCharacteristicEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<BleCharacteristicEvent> = _events

    fun attachGatt(bluetoothGatt: BluetoothGatt?) {
        gatt = bluetoothGatt
    }

    fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Boolean {
        val currentGatt = gatt ?: return false
        val characteristic = findCharacteristic(currentGatt, serviceUuid, characteristicUuid) ?: return false

        val ok = currentGatt.readCharacteristic(characteristic)
        if (!ok) {
            Log.w(tag, "Olvasás nem indult el ($characteristicUuid)")
        }
        return ok
    }

    fun writeCommand(
        serviceUuid: UUID,
        characteristicUuid: UUID,
        payload: ByteArray,
        writeType: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    ): Boolean {
        val currentGatt = gatt ?: return false
        val characteristic = findCharacteristic(currentGatt, serviceUuid, characteristicUuid) ?: return false

        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            currentGatt.writeCharacteristic(characteristic, payload, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.writeType = writeType
            characteristic.value = payload
            currentGatt.writeCharacteristic(characteristic)
        }

        if (!ok) {
            Log.w(tag, "Írás nem indult el ($characteristicUuid)")
        }
        return ok
    }

    fun setNotificationsEnabled(
        serviceUuid: UUID,
        characteristicUuid: UUID,
        enabled: Boolean
    ): Boolean {
        val currentGatt = gatt ?: return false
        val characteristic = findCharacteristic(currentGatt, serviceUuid, characteristicUuid) ?: return false

        if (!currentGatt.setCharacteristicNotification(characteristic, enabled)) {
            Log.w(tag, "setCharacteristicNotification sikertelen: $characteristicUuid")
            return false
        }

        val descriptor = characteristic.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            Log.w(tag, "CCCD descriptor (0x2902) nem található: $characteristicUuid")
            return false
        }

        val valueToWrite = if (enabled) {
            if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
        } else {
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            currentGatt.writeDescriptor(descriptor, valueToWrite) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = valueToWrite
            currentGatt.writeDescriptor(descriptor)
        }
    }

    fun handleCharacteristicRead(characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            emitEvent(characteristic.uuid, value, BleCharacteristicEvent.EventType.READ)
        } else {
            Log.w(tag, "onCharacteristicRead hiba ($status): ${characteristic.uuid}")
        }
    }

    fun handleCharacteristicWrite(characteristic: BluetoothGattCharacteristic, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            emitEvent(characteristic.uuid, ByteArray(0), BleCharacteristicEvent.EventType.WRITE_RESULT)
        } else {
            Log.w(tag, "onCharacteristicWrite hiba ($status): ${characteristic.uuid}")
        }
    }

    fun handleCharacteristicChanged(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        emitEvent(characteristic.uuid, value, BleCharacteristicEvent.EventType.NOTIFY)
    }

    private fun emitEvent(uuid: UUID, bytes: ByteArray, type: BleCharacteristicEvent.EventType) {
        val hex = bytes.joinToString(" ") { "%02X".format(it) }
        Log.d(tag, "[$type] ${uuid}: $hex")
        _events.tryEmit(
            BleCharacteristicEvent(
                characteristicUuid = uuid,
                rawBytes = bytes,
                hexString = hex,
                type = type
            )
        )
    }

    private fun findCharacteristic(
        bluetoothGatt: BluetoothGatt,
        serviceUuid: UUID,
        characteristicUuid: UUID
    ): BluetoothGattCharacteristic? {
        val service = bluetoothGatt.getService(serviceUuid)
        if (service == null) {
            Log.w(tag, "Szolgáltatás nem található: $serviceUuid")
            return null
        }
        val characteristic = service.getCharacteristic(characteristicUuid)
        if (characteristic == null) {
            Log.w(tag, "Karakterisztika nem található: $characteristicUuid")
        }
        return characteristic
    }
}

/**
 * Főképernyő és Bluetooth-kapcsolat vezérlése.
 */
class MainActivity : ComponentActivity() {

    private val gattOps = BleGattOperations()
    private var activeGatt: BluetoothGatt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    EarbudsScreen(
                        gattOps = gattOps,
                        onConnectDevice = { device, onStatusChange ->
                            connectToEarbuds(device, onStatusChange)
                        },
                        onDisconnect = { onStatusChange ->
                            disconnectEarbuds(onStatusChange)
                        }
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun connectToEarbuds(
        device: BluetoothDevice,
        onStatusChange: (status: String, connected: Boolean, servicesInfo: List<String>) -> Unit
    ) {
        activeGatt?.close()
        onStatusChange("Csatlakozás: ${device.name ?: device.address}...", false, emptyList())

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    gatt.close()
                    gattOps.attachGatt(null)
                    onStatusChange("Kapcsolódási hiba (kód: $status)", false, emptyList())
                    return
                }

                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        gattOps.attachGatt(gatt)
                        onStatusChange("Csatlakozva: ${device.name ?: device.address}", true, emptyList())
                        gatt.discoverServices()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        gattOps.attachGatt(null)
                        gatt.close()
                        onStatusChange("Kapcsolat bontva", false, emptyList())
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val foundList = gatt.services.map { service ->
                        "Service: ${service.uuid.toString().substring(4, 8).uppercase()} (${service.characteristics.size} kar.)"
                    }
                    onStatusChange(
                        "Kész! (${gatt.services.size} szolgáltatás elérhető)",
                        true,
                        foundList
                    )
                    gattOps.readCharacteristic(BATTERY_SERVICE_UUID, BATTERY_CHAR_UUID)
                }
            }

            // Android 13+ (API 33+)
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                gattOps.handleCharacteristicRead(characteristic, value, status)
            }

            // Android 12 és régebbi (API < 33)
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                gattOps.handleCharacteristicRead(characteristic, characteristic.value ?: ByteArray(0), status)
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                gattOps.handleCharacteristicWrite(characteristic, status)
            }

            // Android 13+ (API 33+)
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                gattOps.handleCharacteristicChanged(characteristic, value)
            }

            // Android 12 és régebbi (API < 33)
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                gattOps.handleCharacteristicChanged(characteristic, characteristic.value ?: ByteArray(0))
            }
        }

        activeGatt = device.connectGatt(this, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    private fun disconnectEarbuds(onStatusChange: (String, Boolean, List<String>) -> Unit) {
        activeGatt?.disconnect()
        activeGatt?.close()
        activeGatt = null
        gattOps.attachGatt(null)
        onStatusChange("Nincs csatlakoztatva", false, emptyList())
    }

    override fun onDestroy() {
        super.onDestroy()
        disconnectEarbuds { _, _, _ -> }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun EarbudsScreen(
    gattOps: BleGattOperations,
    onConnectDevice: (BluetoothDevice, (String, Boolean, List<String>) -> Unit) -> Unit,
    onDisconnect: ((String, Boolean, List<String>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val bluetoothManager = remember {
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    }
    val bluetoothAdapter = bluetoothManager.adapter

    var statusText by remember { mutableStateOf("Válassz egy fülhallgatót a listából") }
    var isConnected by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var batteryLevel by remember { mutableStateOf<Int?>(null) }
    var lastRawLog by remember { mutableStateOf("Még nincs fogadott adat") }
    var servicesSummary by remember { mutableStateOf<List<String>>(emptyList()) }
    val discoveredDevices = remember { mutableStateListOf<BluetoothDevice>() }

    LaunchedEffect(gattOps) {
        gattOps.events.collect { event ->
            lastRawLog = "[${event.type}] ${event.characteristicUuid.toString().substring(4, 8).uppercase()}: ${event.hexString}"
            if (event.characteristicUuid == BATTERY_CHAR_UUID && event.rawBytes.isNotEmpty()) {
                batteryLevel = event.rawBytes[0].toInt() and 0xFF
            }
        }
    }

    val scanCallback = remember {
        object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                if (discoveredDevices.none { it.address == device.address }) {
                    if (!device.name.isNullOrBlank()) {
                        discoveredDevices.add(device)
                    }
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val allGranted = perms.values.all { it }
        if (allGranted) {
            discoveredDevices.clear()
            bluetoothAdapter?.bluetoothLeScanner?.startScan(scanCallback)
            isScanning = true
            statusText = "Keresés folyamatban..."
        } else {
            statusText = "Bluetooth jogosultság szükséges a kereséshez!"
        }
    }

    fun startBleScanWithCheck() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            statusText = "Kapcsold be a Bluetooth-ot a telefonon!"
            return
        }
        val neededPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val hasAll = neededPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        if (hasAll) {
            discoveredDevices.clear()
            bluetoothAdapter.bluetoothLeScanner?.startScan(scanCallback)
            isScanning = true
            statusText = "Keresés folyamatban..."
        } else {
            permissionLauncher.launch(neededPermissions)
        }
    }

    fun stopBleScan() {
        if (isScanning) {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
            isScanning = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("🎧 Fülhallgató Vezérlő", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Állapot: $statusText", fontWeight = FontWeight.SemiBold)
                Text("Akkumulátor: ${batteryLevel?.let { "$it%" } ?: "Ismeretlen / nem támogatott"}")
                Text("Utolsó adat: $lastRawLog", style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (isScanning) {
                        stopBleScan()
                        statusText = "Keresés leállítva"
                    } else {
                        startBleScanWithCheck()
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isScanning) "Keresés leállítása" else "Füles keresése")
            }

            if (isConnected) {
                OutlinedButton(
                    onClick = {
                        stopBleScan()
                        batteryLevel = null
                        servicesSummary = emptyList()
                        onDisconnect { st, conn, srv ->
                            statusText = st
                            isConnected = conn
                            servicesSummary = srv
                        }
                    }
                ) {
                    Text("Leválasztás")
                }
            }
        }

        if (isConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { gattOps.readCharacteristic(BATTERY_SERVICE_UUID, BATTERY_CHAR_UUID) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Akku frissítése")
                }
                OutlinedButton(
                    onClick = {
                        val cmd = byteArrayOf(0x01, 0x02, 0x00)
                        gattOps.writeCommand(BATTERY_SERVICE_UUID, BATTERY_CHAR_UUID, cmd)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Teszt parancs")
                }
            }

            if (servicesSummary.isNotEmpty()) {
                Text("Felderített BLE szolgáltatások:", fontWeight = FontWeight.Bold)
                servicesSummary.forEach { line ->
                    Text("• $line", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        HorizontalDivider()
        Text("Talált eszközök (${discoveredDevices.size}):", fontWeight = FontWeight.Bold)

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(discoveredDevices) { device ->
                Card(
                    onClick = {
                        stopBleScan()
                        onConnectDevice(device) { st, conn, srv ->
                            statusText = st
                            isConnected = conn
                            servicesSummary = srv
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(device.name ?: "Ismeretlen eszköz", fontWeight = FontWeight.Bold)
                        Text(device.address, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}