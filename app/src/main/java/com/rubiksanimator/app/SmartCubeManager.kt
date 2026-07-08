package com.rubiksanimator.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Manages BLE connection to smart Rubik's cubes (Giiker and GAN).
 * Based on protocols from the Zkt-Timer open-source project.
 */
class SmartCubeManager(private val context: Context) {

    companion object {
        private const val TAG = "SmartCubeManager"
        private const val SCAN_TIMEOUT_MS = 25000L

        // Giiker UUIDs
        private val GIIKER_SERVICE = UUID.fromString("0000aadb-0000-1000-8000-00805f9b34fb")
        private val GIIKER_STATE_CHAR = UUID.fromString("0000aadc-0000-1000-8000-00805f9b34fb")
        private val GIIKER_SYSTEM_SERVICE = UUID.fromString("0000aaaa-0000-1000-8000-00805f9b34fb")
        private val GIIKER_SYSTEM_READ = UUID.fromString("0000aaab-0000-1000-8000-00805f9b34fb")
        private val GIIKER_SYSTEM_WRITE = UUID.fromString("0000aaac-0000-1000-8000-00805f9b34fb")

        // GAN UUIDs
        private val GAN_GEN2_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dc4179")
        private val GAN_GEN2_STATE_CHAR = UUID.fromString("28be4cb6-cd67-11e9-a32f-2a2ae2dbcce4")
        private val GAN_GEN2_COMMAND_CHAR = UUID.fromString("28be4a4a-cd67-11e9-a32f-2a2ae2dbcce4")

        private val GAN_GEN3_SERVICE = UUID.fromString("8653000a-43e6-47b7-9cb0-5fc21d4ae340")
        private val GAN_GEN3_STATE_CHAR = UUID.fromString("8653000b-43e6-47b7-9cb0-5fc21d4ae340")
        private val GAN_GEN3_COMMAND_CHAR = UUID.fromString("8653000c-43e6-47b7-9cb0-5fc21d4ae340")

        private val GAN_GEN4_SERVICE = UUID.fromString("00000010-0000-fff7-fff6-fff5fff4fff0")
        private val GAN_GEN4_STATE_CHAR = UUID.fromString("0000fff6-0000-1000-8000-00805f9b34fb")
        private val GAN_GEN4_COMMAND_CHAR = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")

        // CCC descriptor for enabling notifications
        private val CCC_DESCRIPTOR = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        // Device name prefixes for identification
        private val GIIKER_PREFIXES = listOf("Gi", "Mi Smart Magic Cube", "Hi-", "GiiKER", "giiker", "小米", "Moyu", "MOYU", "moyu")
        private val GAN_PREFIXES = listOf(
            "GAN", "Gan", "gan", "MG", "AiCube", "aicube",
            "GAN i", "gan i", "i carry", "iCarry", "i-Carry",
            "GAN356", "gan356", "GAN12", "gan12", "GAN13", "gan13",
            "GAN14", "gan14", "Mini", "mini", "MEGA", "mega"
        )

        // All known smart cube service UUIDs (for scanning by service)
        private val ALL_CUBE_SERVICE_UUIDS = listOf(
            GIIKER_SERVICE,
            GAN_GEN2_SERVICE,
            GAN_GEN3_SERVICE,
            GAN_GEN4_SERVICE
        )

        // GAN encryption keys
        private val GAN_KEYS = arrayOf(
            Pair(
                byteArrayOf(0x01, 0x02, 0x42, 0x28, 0x31, 0x91.toByte(), 0x16, 0x07, 0x20, 0x05, 0x18, 0x54, 0x42, 0x11, 0x12, 0x53),
                byteArrayOf(0x11, 0x03, 0x32, 0x28, 0x21, 0x01, 0x76, 0x27, 0x20, 0x95.toByte(), 0x78, 0x14, 0x32, 0x12, 0x02, 0x43)
            ),
            Pair(
                byteArrayOf(0x05, 0x12, 0x02, 0x45, 0x02, 0x01, 0x29, 0x56, 0x12, 0x78, 0x12, 0x76, 0x81.toByte(), 0x01, 0x08, 0x03),
                byteArrayOf(0x01, 0x44, 0x28, 0x06, 0x86.toByte(), 0x21, 0x22, 0x28, 0x51, 0x05, 0x08, 0x31, 0x82.toByte(), 0x02, 0x21, 0x06)
            )
        )

        // Giiker decryption lookup table
        private val GIIKER_LOOKUP = intArrayOf(
            176, 81, 104, 224, 86, 137, 237, 119, 38, 26, 193, 161, 210, 126, 150, 81, 93, 13, 236, 249,
            89, 235, 88, 24, 113, 81, 214, 131, 130, 199, 2, 169, 39, 165, 171, 41
        )
    }

    enum class CubeType { GIIKER, GAN_GEN2, GAN_GEN3, GAN_GEN4, UNKNOWN }

    interface Listener {
        fun onScanResult(devices: List<ScannedDevice>)
        fun onConnected(deviceName: String, cubeType: CubeType)
        fun onDisconnected()
        fun onMove(move: String)
        fun onCubeState(facelets: String)
        fun onBatteryLevel(level: Int)
        fun onError(message: String)
        fun onLog(message: String)
        fun onRawDevicesFound(devices: List<String>) {}
    }

    data class ScannedDevice(
        val device: BluetoothDevice,
        val name: String,
        val rssi: Int,
        val cubeType: CubeType
    )

    private var listener: Listener? = null
    private val handler = Handler(Looper.getMainLooper())
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var isScanning = false
    private var scanCallback: ScanCallback? = null
    private var connectedCubeType = CubeType.UNKNOWN
    private var connectedDeviceName = ""

    // Recording state
    private var isRecording = false
    private val recordedMoves = mutableListOf<String>()

    // GAN protocol state
    private var ganEncrypter: GanEncrypter? = null
    private var ganDriver: GanProtocolDriver? = null

    // Giiker protocol state
    private val giikerParser = GiikerParser()

    // Move queue for thread-safe processing
    private val moveQueue = ConcurrentLinkedQueue<String>()

    init {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = manager?.adapter
    }

    fun setListener(l: Listener) {
        listener = l
    }

    fun hasBluetoothPermission(): Boolean {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    private fun identifyCubeType(name: String, serviceUuids: List<UUID>? = null): CubeType {
        // First try to identify by service UUID (more reliable)
        if (serviceUuids != null) {
            for (uuid in serviceUuids) {
                when (uuid) {
                    GAN_GEN2_SERVICE -> return CubeType.GAN_GEN2
                    GAN_GEN3_SERVICE -> return CubeType.GAN_GEN3
                    GAN_GEN4_SERVICE -> return CubeType.GAN_GEN4
                    GIIKER_SERVICE -> return CubeType.GIIKER
                }
            }
        }

        // Then try by name prefix, case-insensitive
        val lowerName = name.lowercase()
        if (GAN_PREFIXES.any { lowerName.startsWith(it.lowercase()) }) {
            return CubeType.GAN_GEN2 // Will be refined after service discovery
        }
        if (GIIKER_PREFIXES.any { lowerName.startsWith(it.lowercase()) }) {
            return CubeType.GIIKER
        }

        // Also check if name contains any known keywords
        if (lowerName.contains("gan") || lowerName.contains("aicube") || lowerName.contains("mg_")) {
            return CubeType.GAN_GEN2
        }
        if (lowerName.contains("giiker") || lowerName.contains("moyu") || lowerName.contains("小米") || lowerName.contains("magic cube")) {
            return CubeType.GIIKER
        }

        return CubeType.UNKNOWN
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (isScanning) return
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            listener?.onError("Bluetooth is not enabled")
            return
        }
        if (!hasBluetoothPermission()) {
            listener?.onError("Bluetooth permissions not granted")
            return
        }

        isScanning = true
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            listener?.onError("BLE scanner not available")
            isScanning = false
            return
        }

        val foundDevices = mutableMapOf<String, ScannedDevice>()
        val allRawDevices = mutableMapOf<String, String>() // addr -> "name (rssi, services)"

        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val scanRecord = result.scanRecord
                val name = device.name ?: scanRecord?.deviceName ?: ""

                // Get service UUIDs from scan record
                val serviceUuids = scanRecord?.serviceUuids?.map { it.uuid }

                // Track ALL BLE devices for debugging
                val displayName = name.ifEmpty { "(无名)" }
                val svcStr = serviceUuids?.joinToString(", ") { it.toString().take(8) + "..." } ?: ""
                allRawDevices[device.address] = "$displayName (${result.rssi} dBm) [$svcStr]"

                Log.d(TAG, "BLE device found: name='$displayName', addr=${device.address}, rssi=${result.rssi}, " +
                        "services=${serviceUuids?.joinToString { it.toString() } ?: "none"}")

                val cubeType = identifyCubeType(name, serviceUuids)
                if (cubeType == CubeType.UNKNOWN) {
                    return
                }

                Log.d(TAG, "  -> Identified as smart cube: $cubeType")
                val finalName = name.ifEmpty { "Smart Cube (${device.address.takeLast(8)})" }
                val scanned = ScannedDevice(device, finalName, result.rssi, cubeType)
                foundDevices[device.address] = scanned
                listener?.onScanResult(foundDevices.values.sortedByDescending { it.rssi }.toList())
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "BLE scan failed with error code: $errorCode")
                listener?.onError("蓝牙扫描失败 (错误码: $errorCode)")
                isScanning = false
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        // Phase 1: Scan with service UUID filter (more efficient, finds devices even with unknown names)
        val uuidFilters = ALL_CUBE_SERVICE_UUIDS.map { uuid ->
            ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid)).build()
        }
        scanner.startScan(uuidFilters, settings, scanCallback)

        // Phase 2: Also start an unfiltered scan after a short delay to catch devices that
        // don't advertise service UUIDs in their scan response
        handler.postDelayed({
            if (isScanning) {
                scanner.stopScan(scanCallback)
                // Restart with no filter (catches everything)
                scanner.startScan(null, settings, scanCallback)
            }
        }, 5000)

        // Stop scan after timeout
        handler.postDelayed({
            if (isScanning) {
                scanner.stopScan(scanCallback)
                isScanning = false

                // Report raw devices for debugging
                if (allRawDevices.isNotEmpty()) {
                    listener?.onRawDevicesFound(allRawDevices.values.toList())
                }

                if (foundDevices.isEmpty()) {
                    val nearbyCount = allRawDevices.size
                    val rawList = allRawDevices.values.take(10).joinToString("\n")
                    val errorMsg = "未找到智能魔方。\n\n" +
                            "附近发现 ${nearbyCount} 个BLE设备：\n$rawList\n\n" +
                            "请检查：\n" +
                            "1. 魔方是否已开机并靠近手机\n" +
                            "2. 魔方蓝牙是否处于可发现状态（关闭其他APP的连接）\n" +
                            "3. 如果你的魔方在上方列表中，请告诉我设备名称\n\n" +
                            "支持品牌：GAN / Giiker / 计客 / 魔域 / 小米"
                    listener?.onError(errorMsg)
                    Log.w(TAG, "Scan timed out with no smart cubes found. Raw devices: $rawList")
                }
            }
        }, SCAN_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    fun connect(scannedDevice: ScannedDevice) {
        stopScan()

        connectedCubeType = scannedDevice.cubeType
        connectedDeviceName = scannedDevice.name

        listener?.onLog("Connecting to ${scannedDevice.name}...")

        bluetoothGatt = scannedDevice.device.connectGatt(
            context, false, gattCallback, BluetoothDevice.TRANSPORT_LE
        )
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (isScanning) {
            scanCallback?.let { cb ->
                bluetoothAdapter?.bluetoothLeScanner?.stopScan(cb)
            }
            scanCallback = null
            isScanning = false
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        bluetoothGatt?.let { gatt ->
            try {
                gatt.disconnect()
                gatt.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error disconnecting", e)
            }
        }
        bluetoothGatt = null
        connectedCubeType = CubeType.UNKNOWN
        ganEncrypter = null
        ganDriver = null
        listener?.onDisconnected()
    }

    fun startRecording() {
        isRecording = true
        recordedMoves.clear()
    }

    fun stopRecording(): String {
        isRecording = false
        return recordedMoves.joinToString(" ")
    }

    fun getRecordedMoves(): String = recordedMoves.joinToString(" ")

    fun isRecording(): Boolean = isRecording

    fun isConnected(): Boolean = bluetoothGatt != null && connectedCubeType != CubeType.UNKNOWN

    // ---------- GATT Callback ----------
    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    listener?.onLog("GATT connected, discovering services...")
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    listener?.onLog("GATT disconnected")
                    connectedCubeType = CubeType.UNKNOWN
                    bluetoothGatt = null
                    handler.post { listener?.onDisconnected() }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener?.onError("Service discovery failed: $status")
                return
            }

            val services = gatt.services
            listener?.onLog("Discovered ${services.size} services:")
            services.forEach { service ->
                listener?.onLog("  Service: ${service.uuid}")
                service.characteristics.forEach { char ->
                    listener?.onLog("    Char: ${char.uuid} (props: ${char.properties})")
                }
            }

            val service = services.find { it.uuid == GIIKER_SERVICE }
            val ganGen2 = services.find { it.uuid == GAN_GEN2_SERVICE }
            val ganGen3 = services.find { it.uuid == GAN_GEN3_SERVICE }
            val ganGen4 = services.find { it.uuid == GAN_GEN4_SERVICE }

            when {
                service != null -> {
                    connectedCubeType = CubeType.GIIKER
                    setupGiiker(gatt, service.uuid)
                }
                ganGen2 != null -> {
                    connectedCubeType = CubeType.GAN_GEN2
                    setupGan(gatt, ganGen2.uuid, GAN_GEN2_STATE_CHAR, GAN_GEN2_COMMAND_CHAR, isGen2 = true)
                }
                ganGen3 != null -> {
                    connectedCubeType = CubeType.GAN_GEN3
                    setupGan(gatt, ganGen3.uuid, GAN_GEN3_STATE_CHAR, GAN_GEN3_COMMAND_CHAR, isGen2 = false)
                }
                ganGen4 != null -> {
                    connectedCubeType = CubeType.GAN_GEN4
                    setupGan(gatt, ganGen4.uuid, GAN_GEN4_STATE_CHAR, GAN_GEN4_COMMAND_CHAR, isGen2 = false)
                }
                else -> {
                    services.forEach { s ->
                        if (s.uuid.toString().lowercase().startsWith("0000")) {
                            val chars = s.characteristics
                            chars.forEach { c ->
                                val props = c.properties
                                if (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                                    listener?.onLog("Trying unknown service ${s.uuid}, notify char ${c.uuid}")
                                    setupUnknownGan(gatt, s.uuid, c.uuid)
                                    return
                                }
                            }
                        }
                    }
                    listener?.onError("Unrecognized cube: no matching BLE service found")
                    gatt.disconnect()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val data = characteristic.value ?: return
            processIncomingData(data)
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "Characteristic write failed: $status")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val data = characteristic.value ?: return
                when (characteristic.uuid) {
                    GIIKER_STATE_CHAR -> {
                        val move = giikerParser.parseAndExtractMove(data)
                        if (move != null) handleMove(move)
                    }
                }
            }
        }
    }

    // ---------- Giiker Setup ----------
    @SuppressLint("MissingPermission")
    private fun setupGiiker(gatt: BluetoothGatt, serviceUuid: UUID) {
        listener?.onLog("Setting up Giiker protocol...")

        val stateChar = gatt.getService(serviceUuid)?.getCharacteristic(GIIKER_STATE_CHAR)
        if (stateChar == null) {
            listener?.onError("Giiker state characteristic not found")
            return
        }

        // Enable notifications
        gatt.setCharacteristicNotification(stateChar, true)
        val descriptor = stateChar.getDescriptor(CCC_DESCRIPTOR)
        if (descriptor != null) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(descriptor)
        }

        // Read initial state
        gatt.readCharacteristic(stateChar)

        // Request battery level
        handler.postDelayed({
            requestGiikerBattery(gatt)
        }, 500)

        handler.post {
            listener?.onConnected(connectedDeviceName, CubeType.GIIKER)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestGiikerBattery(gatt: BluetoothGatt) {
        val service = gatt.getService(GIIKER_SYSTEM_SERVICE) ?: return
        val readChar = service.getCharacteristic(GIIKER_SYSTEM_READ) ?: return
        val writeChar = service.getCharacteristic(GIIKER_SYSTEM_WRITE) ?: return

        gatt.setCharacteristicNotification(readChar, true)
        val descriptor = readChar.getDescriptor(CCC_DESCRIPTOR)
        if (descriptor != null) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(descriptor)
        }

        writeChar.value = byteArrayOf(0xb5.toByte())
        gatt.writeCharacteristic(writeChar)
    }

    // ---------- GAN Setup ----------
    @SuppressLint("MissingPermission")
    private fun setupGan(
        gatt: BluetoothGatt,
        serviceUuid: UUID,
        stateCharUuid: UUID,
        commandCharUuid: UUID,
        isGen2: Boolean
    ) {
        listener?.onLog("Setting up GAN protocol (gen=${if (isGen2) 2 else "3/4"})...")

        // Get MAC address for encryption salt
        val macAddress = connectedDeviceAddress?.let { formatMacForSalt(it) }
        if (macAddress == null) {
            listener?.onError("Cannot determine MAC address for GAN encryption")
            gatt.disconnect()
            return
        }

        // Select encryption key (AiCube uses key[1], others use key[0])
        val keyIndex = if (connectedDeviceName.startsWith("AiCube")) 1 else 0
        val (key, iv) = GAN_KEYS[keyIndex]

        ganEncrypter = GanEncrypter(key, iv, macAddress)
        ganDriver = when (connectedCubeType) {
            CubeType.GAN_GEN2 -> GanGen2Driver()
            CubeType.GAN_GEN3 -> GanGen3Driver()
            CubeType.GAN_GEN4 -> GanGen4Driver()
            else -> GanGen2Driver()
        }

        val service = gatt.getService(serviceUuid)
        val stateChar = service?.getCharacteristic(stateCharUuid)
        val commandChar = service?.getCharacteristic(commandCharUuid)

        if (stateChar == null || commandChar == null) {
            listener?.onError("GAN characteristics not found")
            return
        }

        // Enable notifications on state characteristic
        gatt.setCharacteristicNotification(stateChar, true)
        val descriptor = stateChar.getDescriptor(CCC_DESCRIPTOR)
        if (descriptor != null) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(descriptor)
        }

        // Wait for descriptor write, then send initial commands
        handler.postDelayed({
            // Request battery, hardware, and facelets
            sendGanCommand(gatt, serviceUuid, commandCharUuid, ganDriver!!.createCommandMessage("REQUEST_BATTERY"))
            handler.postDelayed({
                sendGanCommand(gatt, serviceUuid, commandCharUuid, ganDriver!!.createCommandMessage("REQUEST_HARDWARE"))
                handler.postDelayed({
                    sendGanCommand(gatt, serviceUuid, commandCharUuid, ganDriver!!.createCommandMessage("REQUEST_FACELETS"))
                }, 300)
            }, 300)
        }, 500)

        handler.post {
            listener?.onConnected(connectedDeviceName, connectedCubeType)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupUnknownGan(gatt: BluetoothGatt, serviceUuid: UUID, stateCharUuid: UUID) {
        listener?.onLog("Setting up unknown GAN device...")

        val macAddress = connectedDeviceAddress?.let { formatMacForSalt(it) }
        if (macAddress == null) {
            listener?.onError("Cannot determine MAC address")
            gatt.disconnect()
            return
        }

        val keyIndex = if (connectedDeviceName.startsWith("AiCube")) 1 else 0
        val (key, iv) = GAN_KEYS[keyIndex]

        ganEncrypter = GanEncrypter(key, iv, macAddress)
        ganDriver = GanGen3Driver()
        connectedCubeType = CubeType.GAN_GEN3

        val service = gatt.getService(serviceUuid)
        val stateChar = service?.getCharacteristic(stateCharUuid)

        if (stateChar == null) {
            listener?.onError("State characteristic not found")
            return
        }

        gatt.setCharacteristicNotification(stateChar, true)
        val descriptor = stateChar.getDescriptor(CCC_DESCRIPTOR)
        if (descriptor != null) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(descriptor)
        }

        handler.postDelayed({
            val commandChars = service.characteristics.filter {
                it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
            }
            if (commandChars.isNotEmpty()) {
                val commandChar = commandChars[0]
                listener?.onLog("Found command char: ${commandChar.uuid}")
                sendGanCommand(gatt, serviceUuid, commandChar.uuid, ganDriver!!.createCommandMessage("REQUEST_BATTERY"))
                handler.postDelayed({
                    sendGanCommand(gatt, serviceUuid, commandChar.uuid, ganDriver!!.createCommandMessage("REQUEST_FACELETS"))
                }, 300)
            }
        }, 500)

        handler.post {
            listener?.onConnected(connectedDeviceName, connectedCubeType)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendGanCommand(
        gatt: BluetoothGatt,
        serviceUuid: UUID,
        commandCharUuid: UUID,
        message: ByteArray?
    ) {
        if (message == null) return
        val encrypted = ganEncrypter?.encrypt(message) ?: return
        val char = gatt.getService(serviceUuid)?.getCharacteristic(commandCharUuid) ?: return
        char.value = encrypted
        gatt.writeCharacteristic(char)
    }

    private val connectedDeviceAddress: String?
        get() = bluetoothGatt?.device?.address

    private fun formatMacForSalt(mac: String): ByteArray {
        return mac.split(":").map { it.toInt(16).toByte() }.reversed().toByteArray()
    }

    // ---------- Data Processing ----------
    private fun processIncomingData(data: ByteArray) {
        Log.d(TAG, "Received data: ${data.size} bytes, type=$connectedCubeType")
        when (connectedCubeType) {
            CubeType.GIIKER -> {
                val move = giikerParser.parseAndExtractMove(data)
                if (move != null) handleMove(move)
                else Log.d(TAG, "Giiker: no move parsed from data")
            }
            CubeType.GAN_GEN2, CubeType.GAN_GEN3, CubeType.GAN_GEN4 -> {
                Log.d(TAG, "GAN data before decrypt: ${data.joinToString(" ") { "%02x".format(it) }}")
                val decrypted = ganEncrypter?.decrypt(data) ?: return
                Log.d(TAG, "GAN data after decrypt: ${decrypted.joinToString(" ") { "%02x".format(it) }}")
                val events = ganDriver?.handleStateEvent(decrypted) ?: return
                Log.d(TAG, "GAN events parsed: ${events.size}")
                for (event in events) {
                    when (event.type) {
                        "MOVE" -> {
                            Log.d(TAG, "GAN MOVE event: ${event.move}")
                            event.move?.let { handleMove(it) }
                        }
                        "FACELETS" -> {
                            Log.d(TAG, "GAN FACELETS event: ${event.facelets?.take(20)}...")
                            event.facelets?.let { handler.post { listener?.onCubeState(it) } }
                        }
                        "BATTERY" -> {
                            Log.d(TAG, "GAN BATTERY event: ${event.batteryLevel}")
                            handler.post { listener?.onBatteryLevel(event.batteryLevel ?: -1) }
                        }
                        "DISCONNECT" -> handler.post { disconnect() }
                        else -> Log.d(TAG, "GAN unknown event type: ${event.type}")
                    }
                }
            }
            else -> {}
        }
    }

    private fun handleMove(move: String) {
        handler.post {
            Log.d(TAG, "Received move: $move (recording=${isRecording})")
            listener?.onMove(move)
            if (isRecording) {
                recordedMoves.add(move)
                Log.d(TAG, "Recorded moves so far: ${recordedMoves.size}")
            }
        }
    }

    // ========== Giiker Protocol Parser ==========
    private class GiikerParser {
        private val faces = arrayOf("?", "B", "D", "L", "U", "R", "F")

        fun parseAndExtractMove(data: ByteArray): String? {
            val decrypted = if (probablyEncrypted(data)) decryptState(data) else data
            val giikerState = IntArray(40)
            for (i in 0 until 20) {
                giikerState[i * 2] = (decrypted[i].toInt() and 0xFF) / 16
                giikerState[i * 2 + 1] = (decrypted[i].toInt() and 0xFF) % 16
            }
            val face = giikerState[32]
            val amount = giikerState[33]
            if (face < 1 || face > 6) return null

            val family = faces[face]
            val move = when (amount) {
                1 -> family
                2 -> "${family}2"
                3 -> "${family}'"
                9 -> "${family}2"
                else -> return null
            }
            return move
        }

        private fun probablyEncrypted(data: ByteArray): Boolean {
            return data.size > 18 && (data[18].toInt() and 0xFF) == 0xa7
        }

        private fun decryptState(data: ByteArray): ByteArray {
            val offset1 = getNibble(data, 38)
            val offset2 = getNibble(data, 39)
            val output = ByteArray(20)
            for (i in 0 until 20) {
                output[i] = ((data[i].toInt() and 0xFF) + GIIKER_LOOKUP[offset1 + i] + GIIKER_LOOKUP[offset2 + i]).toByte()
            }
            return output
        }

        private fun getNibble(data: ByteArray, i: Int): Int {
            val idx = i / 2
            if (idx >= data.size) return 0
            val valByte = data[idx].toInt() and 0xFF
            return if (i % 2 == 1) valByte % 16 else valByte / 16
        }
    }

    // ========== GAN AES Encryption ==========
    private class GanEncrypter(key: ByteArray, iv: ByteArray, salt: ByteArray) {
        private val keyBytes: ByteArray
        private val ivBytes: ByteArray

        init {
            keyBytes = key.copyOf(16)
            ivBytes = iv.copyOf(16)
            // GAN protocol uses % 0xff (255), NOT % 0x100 (256) — this is critical!
            for (i in 0 until 6) {
                keyBytes[i] = (((key[i].toInt() and 0xFF) + (salt[i].toInt() and 0xFF)) % 255).toByte()
                ivBytes[i] = (((iv[i].toInt() and 0xFF) + (salt[i].toInt() and 0xFF)) % 255).toByte()
            }
            Log.d("SmartCubeManager", "GAN encrypter: salt=${salt.joinToString(" ") { "%02x".format(it) }}")
            Log.d("SmartCubeManager", "GAN encrypter: key=${keyBytes.joinToString(" ") { "%02x".format(it) }}")
            Log.d("SmartCubeManager", "GAN encrypter: iv=${ivBytes.joinToString(" ") { "%02x".format(it) }}")
        }

        fun encrypt(data: ByteArray): ByteArray {
            if (data.size < 16) return data
            val res = data.copyOf()
            encryptChunk(res, 0)
            if (res.size > 16) {
                encryptChunk(res, res.size - 16)
            }
            return res
        }

        fun decrypt(data: ByteArray): ByteArray {
            if (data.size < 16) return data
            val res = data.copyOf()
            if (res.size > 16) {
                decryptChunk(res, res.size - 16)
            }
            decryptChunk(res, 0)
            return res
        }

        private fun encryptChunk(buffer: ByteArray, offset: Int) {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val chunk = cipher.doFinal(buffer.copyOfRange(offset, offset + 16))
            System.arraycopy(chunk, 0, buffer, offset, 16)
        }

        private fun decryptChunk(buffer: ByteArray, offset: Int) {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val chunk = cipher.doFinal(buffer.copyOfRange(offset, offset + 16))
            System.arraycopy(chunk, 0, buffer, offset, 16)
        }
    }

    // ========== GAN Protocol Drivers ==========
    private abstract class GanProtocolDriver {
        var lastSerial = -1
        var serial = -1

        abstract fun createCommandMessage(command: String): ByteArray?
        abstract fun handleStateEvent(data: ByteArray): List<CubeEvent>

        data class CubeEvent(
            val type: String,
            val move: String? = null,
            val facelets: String? = null,
            val batteryLevel: Int? = null
        )

        protected fun toKociembaFacelets(cp: IntArray, co: IntArray, ep: IntArray, eo: IntArray): String {
            val faces = "URFDLB"
            val facelets = CharArray(54) { faces[it / 9] }

            val cornerFaceletMap = arrayOf(
                intArrayOf(8, 9, 20), intArrayOf(6, 18, 38), intArrayOf(0, 36, 47), intArrayOf(2, 45, 11),
                intArrayOf(29, 26, 15), intArrayOf(27, 44, 24), intArrayOf(33, 53, 42), intArrayOf(35, 17, 51)
            )
            val edgeFaceletMap = arrayOf(
                intArrayOf(5, 10), intArrayOf(7, 19), intArrayOf(3, 37), intArrayOf(1, 46),
                intArrayOf(32, 16), intArrayOf(28, 25), intArrayOf(30, 43), intArrayOf(34, 52),
                intArrayOf(23, 12), intArrayOf(21, 41), intArrayOf(50, 39), intArrayOf(48, 14)
            )

            for (i in 0 until 8) {
                for (p in 0 until 3) {
                    facelets[cornerFaceletMap[i][(p + co[i]) % 3]] = faces[cornerFaceletMap[cp[i]][p] / 9]
                }
            }
            for (i in 0 until 12) {
                for (p in 0 until 2) {
                    facelets[edgeFaceletMap[i][(p + eo[i]) % 2]] = faces[edgeFaceletMap[ep[i]][p] / 9]
                }
            }
            return String(facelets)
        }

        protected fun sum(arr: IntArray): Int = arr.sum()
    }

    // GAN Gen2 Protocol Driver
    private class GanGen2Driver : GanProtocolDriver() {
        override fun createCommandMessage(command: String): ByteArray? {
            val msg = ByteArray(20)
            when (command) {
                "REQUEST_FACELETS" -> msg[0] = 0x04
                "REQUEST_HARDWARE" -> msg[0] = 0x05
                "REQUEST_BATTERY" -> msg[0] = 0x09
                "REQUEST_RESET" -> {
                    val reset = byteArrayOf(
                        0x0a, 0x05, 0x39, 0x77, 0x00, 0x00, 0x01, 0x23,
                        0x45, 0x67, 0x89.toByte(), 0xab.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
                    )
                    System.arraycopy(reset, 0, msg, 0, reset.size)
                }
                else -> return null
            }
            return msg
        }

        override fun handleStateEvent(data: ByteArray): List<CubeEvent> {
            val events = mutableListOf<CubeEvent>()
            if (data.isEmpty()) return events

            val msg = GanBitView(data)
            val eventType = msg.getBits(0, 4)

            when (eventType) {
                0x02 -> {
                    // MOVE
                    val serialVal = msg.getBits(4, 8)
                    if (lastSerial == -1) {
                        lastSerial = serialVal
                        return events
                    }
                    var diff = (serialVal - lastSerial) and 0xFF
                    // Calculate max moves that fit in the packet:
                    // header = 12 bits, each move = 5 bits
                    val maxMoves = (data.size * 8 - 12) / 5
                    if (diff > maxMoves) {
                        Log.w(TAG, "GAN Gen2 MOVE: diff=$diff exceeds maxMoves=$maxMoves, possible packet loss")
                        diff = maxMoves
                    }
                    lastSerial = serialVal
                    if (diff > 0) {
                        for (i in diff - 1 downTo 0) {
                            val face = msg.getBits(12 + 5 * i, 4)
                            val direction = msg.getBits(16 + 5 * i, 1)
                            val move = "URFDLB"[face] + if (direction == 1) "'" else ""
                            if (face in 0..5) {
                                events.add(CubeEvent("MOVE", move = move.trim()))
                            } else {
                                Log.w(TAG, "GAN Gen2 MOVE: invalid face=$face at index=$i")
                            }
                        }
                    }
                }
                0x04 -> {
                    // FACELETS
                    val serialVal = msg.getBits(4, 8)
                    if (lastSerial == -1) lastSerial = serialVal
                    val cp = IntArray(7)
                    val co = IntArray(7)
                    val ep = IntArray(11)
                    val eo = IntArray(11)
                    for (i in 0 until 7) {
                        cp[i] = msg.getBits(12 + i * 3, 3)
                        co[i] = msg.getBits(33 + i * 2, 2)
                    }
                    val cp8 = 28 - cp.sum()
                    val co8 = (3 - (co.sum() % 3)) % 3
                    for (i in 0 until 11) {
                        ep[i] = msg.getBits(47 + i * 4, 4)
                        eo[i] = msg.getBits(91 + i, 1)
                    }
                    val ep12 = 66 - ep.sum()
                    val eo12 = (2 - (eo.sum() % 2)) % 2
                    val fullCp = cp + cp8
                    val fullCo = co + co8
                    val fullEp = ep + ep12
                    val fullEo = eo + eo12
                    val facelets = toKociembaFacelets(fullCp, fullCo, fullEp, fullEo)
                    events.add(CubeEvent("FACELETS", facelets = facelets))
                }
                0x09 -> {
                    // BATTERY
                    val level = msg.getBits(8, 8)
                    events.add(CubeEvent("BATTERY", batteryLevel = minOf(level, 100)))
                }
            }
            return events
        }
    }

    // GAN Gen3 Protocol Driver
    private class GanGen3Driver : GanProtocolDriver() {
        override fun createCommandMessage(command: String): ByteArray? {
            val msg = ByteArray(16)
            when (command) {
                "REQUEST_FACELETS" -> { msg[0] = 0x68; msg[1] = 0x01 }
                "REQUEST_HARDWARE" -> { msg[0] = 0x68; msg[1] = 0x04 }
                "REQUEST_BATTERY" -> { msg[0] = 0x68; msg[1] = 0x07 }
                else -> return null
            }
            return msg
        }

        override fun handleStateEvent(data: ByteArray): List<CubeEvent> {
            val events = mutableListOf<CubeEvent>()
            if (data.size < 3) return events

            val msg = GanBitView(data)
            val magic = msg.getBits(0, 8)
            val eventType = msg.getBits(8, 8)
            val dataLength = msg.getBits(16, 8)

            if (magic != 0x55 || dataLength == 0) return events

            when (eventType) {
                0x01 -> {
                    // MOVE
                    serial = msg.getBits(56, 16, true)
                    if (lastSerial == -1) {
                        lastSerial = serial
                        return events
                    }
                    val diff = serial - lastSerial
                    if (diff > 1) {
                        Log.w(TAG, "GAN Gen3 MOVE: serial jump=$diff, possible packet loss")
                    }
                    val direction = msg.getBits(72, 2)
                    val faceBits = msg.getBits(74, 6)
                    val faceMap = intArrayOf(2, 32, 8, 1, 16, 4)
                    val faceIdx = faceMap.indexOf(faceBits)
                    if (faceIdx >= 0) {
                        val move = "URFDLB"[faceIdx] + if (direction == 1) "'" else ""
                        lastSerial = serial
                        events.add(CubeEvent("MOVE", move = move.trim()))
                    } else {
                        Log.w(TAG, "GAN Gen3 MOVE: invalid faceBits=$faceBits")
                        lastSerial = serial
                    }
                }
                0x02 -> {
                    // FACELETS
                    serial = msg.getBits(24, 16, true)
                    if (lastSerial == -1) lastSerial = serial
                    val cp = IntArray(7)
                    val co = IntArray(7)
                    val ep = IntArray(11)
                    val eo = IntArray(11)
                    for (i in 0 until 7) {
                        cp[i] = msg.getBits(40 + i * 3, 3)
                        co[i] = msg.getBits(61 + i * 2, 2)
                    }
                    val cp8 = 28 - cp.sum()
                    val co8 = (3 - (co.sum() % 3)) % 3
                    for (i in 0 until 11) {
                        ep[i] = msg.getBits(77 + i * 4, 4)
                        eo[i] = msg.getBits(121 + i, 1)
                    }
                    val ep12 = 66 - ep.sum()
                    val eo12 = (2 - (eo.sum() % 2)) % 2
                    val facelets = toKociembaFacelets(cp + cp8, co + co8, ep + ep12, eo + eo12)
                    events.add(CubeEvent("FACELETS", facelets = facelets))
                }
                0x10 -> {
                    // BATTERY
                    val level = msg.getBits(24, 8)
                    events.add(CubeEvent("BATTERY", batteryLevel = minOf(level, 100)))
                }
            }
            return events
        }
    }

    // GAN Gen4 Protocol Driver
    private class GanGen4Driver : GanProtocolDriver() {
        override fun createCommandMessage(command: String): ByteArray? {
            val msg = ByteArray(20)
            when (command) {
                "REQUEST_FACELETS" -> { msg[0] = 0xdd.toByte(); msg[2] = 0x00; msg[3] = 0xed.toByte() }
                "REQUEST_HARDWARE" -> { msg[0] = 0xdf.toByte() }
                "REQUEST_BATTERY" -> { msg[0] = 0xdd.toByte(); msg[2] = 0x00; msg[3] = 0xef.toByte() }
                else -> return null
            }
            return msg
        }

        override fun handleStateEvent(data: ByteArray): List<CubeEvent> {
            val events = mutableListOf<CubeEvent>()
            if (data.isEmpty()) return events

            val msg = GanBitView(data)
            val eventType = msg.getBits(0, 8)

            when (eventType) {
                0x01 -> {
                    // MOVE
                    serial = msg.getBits(48, 16, true)
                    if (lastSerial == -1) {
                        lastSerial = serial
                        return events
                    }
                    val diff = serial - lastSerial
                    if (diff > 1) {
                        Log.w(TAG, "GAN Gen4 MOVE: serial jump=$diff, possible packet loss")
                    }
                    val direction = msg.getBits(64, 2)
                    val faceBits = msg.getBits(66, 6)
                    val faceMap = intArrayOf(2, 32, 8, 1, 16, 4)
                    val faceIdx = faceMap.indexOf(faceBits)
                    if (faceIdx >= 0) {
                        val move = "URFDLB"[faceIdx] + if (direction == 1) "'" else ""
                        lastSerial = serial
                        events.add(CubeEvent("MOVE", move = move.trim()))
                    } else {
                        Log.w(TAG, "GAN Gen4 MOVE: invalid faceBits=$faceBits")
                        lastSerial = serial
                    }
                }
                0xed.toByte().toInt() -> {
                    // FACELETS
                    serial = msg.getBits(16, 16, true)
                    if (lastSerial == -1) lastSerial = serial
                    val cp = IntArray(7)
                    val co = IntArray(7)
                    val ep = IntArray(11)
                    val eo = IntArray(11)
                    for (i in 0 until 7) {
                        cp[i] = msg.getBits(32 + i * 3, 3)
                        co[i] = msg.getBits(53 + i * 2, 2)
                    }
                    val cp8 = 28 - cp.sum()
                    val co8 = (3 - (co.sum() % 3)) % 3
                    for (i in 0 until 11) {
                        ep[i] = msg.getBits(69 + i * 4, 4)
                        eo[i] = msg.getBits(113 + i, 1)
                    }
                    val ep12 = 66 - ep.sum()
                    val eo12 = (2 - (eo.sum() % 2)) % 2
                    val facelets = toKociembaFacelets(cp + cp8, co + co8, ep + ep12, eo + eo12)
                    events.add(CubeEvent("FACELETS", facelets = facelets))
                }
                0xef.toByte().toInt() -> {
                    // BATTERY
                    val dataLen = msg.getBits(8, 8)
                    val level = msg.getBits(8 + dataLen * 8, 8)
                    events.add(CubeEvent("BATTERY", batteryLevel = minOf(level, 100)))
                }
            }
            return events
        }
    }

    // Bit-level view of a byte array (for GAN protocol parsing)
    private class GanBitView(data: ByteArray) {
        private val bits: String

        init {
            val sb = StringBuilder(data.size * 8)
            for (b in data) {
                val unsigned = (b.toInt() and 0xFF)
                sb.append(unsigned.toString(2).padStart(8, '0'))
            }
            bits = sb.toString()
        }

        fun getBits(startBit: Int, bitLength: Int, littleEndian: Boolean = false): Int {
            if (bitLength <= 8) {
                if (startBit + bitLength > bits.length) return 0
                return bits.substring(startBit, startBit + bitLength).toInt(2)
            } else if (bitLength == 16) {
                val buf = ByteArray(2)
                for (i in 0 until 2) {
                    val s = 8 * i + startBit
                    if (s + 8 <= bits.length) {
                        buf[i] = bits.substring(s, s + 8).toInt(2).toByte()
                    }
                }
                val v = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
                return if (littleEndian) {
                    ((buf[1].toInt() and 0xFF) shl 8) or (buf[0].toInt() and 0xFF)
                } else {
                    v
                }
            } else if (bitLength == 32) {
                val buf = ByteArray(4)
                for (i in 0 until 4) {
                    val s = 8 * i + startBit
                    if (s + 8 <= bits.length) {
                        buf[i] = bits.substring(s, s + 8).toInt(2).toByte()
                    }
                }
                return if (littleEndian) {
                    (buf[0].toInt() and 0xFF) or
                    ((buf[1].toInt() and 0xFF) shl 8) or
                    ((buf[2].toInt() and 0xFF) shl 16) or
                    ((buf[3].toInt() and 0xFF) shl 24)
                } else {
                    ((buf[0].toInt() and 0xFF) shl 24) or
                    ((buf[1].toInt() and 0xFF) shl 16) or
                    ((buf[2].toInt() and 0xFF) shl 8) or
                    (buf[3].toInt() and 0xFF)
                }
            }
            return 0
        }
    }
}
