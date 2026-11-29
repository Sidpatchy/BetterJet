// SPDX-License-Identifier: GPL-3.0-only
package com.sidpatchy.betterjet

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import betterjet.core.BedJetProtocol
import betterjet.core.BedJetSession
import betterjet.core.BedJetStatus
import betterjet.core.Temperature
import betterjet.core.TemperatureQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime
import java.util.UUID

data class JetDevice(val address: String, val name: String)

data class JetState(
    val ready: Boolean = false,
    val demo: Boolean = false,
    val connection: String = "Not connected",
    val activeAddress: String? = null,
    val name: String = "BetterJet",
    val scanning: Boolean = false,
    val nearby: List<JetDevice> = emptyList(),
    val remembered: List<JetDevice> = emptyList(),
    val status: BedJetStatus? = null,
    val lastStatusMillis: Long = 0,
    val pendingTarget: Int? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val selectedMemory: Int? = null,
    val selectedBiorhythm: Int? = null,
    val memoryNames: List<String?> = List(3) { null },
    val biorhythmNames: List<String?> = List(3) { null },
    val firmware: String? = null,
    val metadataLoading: Boolean = false,
    val metadataMessage: String? = null,
    val clockMessage: String? = null,
    val lastClockSyncMillis: Long = 0,
    val diagnostics: String = "",
    val packetHex: String = "",
    val celsius: Boolean = false,
    val truncate: Boolean = true,
    val autoClock: Boolean = true,
    val casinoUnlocked: Boolean = false,
    val casinoMode: Boolean = false,
    val targetConfirmationCount: Long = 0,
)

/** One connection and one serialized GATT operation lane, owned by the main dispatcher. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class BedJetAndroidClient(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("betterjet", Context.MODE_PRIVATE)
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val session = BedJetSession()
    private val temperatures = TemperatureQueue()
    private val lane = Mutex()
    private val _state = MutableStateFlow(
        JetState(
            remembered = loadDevices(),
            celsius = prefs.getBoolean("celsius", false),
            truncate = prefs.getBoolean("truncate", true),
            autoClock = prefs.getBoolean("autoClock", true),
            casinoUnlocked = prefs.getBoolean("casinoUnlocked", false),
            casinoMode = prefs.getBoolean("casinoMode", false),
        )
    )
    val state = _state.asStateFlow()
    private var gatt: BluetoothGatt? = null
    private var command: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null
    private var biodata: BluetoothGattCharacteristic? = null
    private var targetJob: Job? = null
    private var controlJob: Job? = null
    private var readJob: Job? = null
    private var scanJob: Job? = null
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var metadataJob: Job? = null
    private var generation = 0
    private var revision = 0
    private var pending: Pending? = null
    private var autoReconnect = true
    private class SupersededTarget : Exception()
    private val serviceUuid = UUID.fromString(BedJetProtocol.serviceUuid)
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private data class Pending(
        val gatt: BluetoothGatt,
        val uuid: UUID,
        val kind: String,
        val result: CompletableDeferred<ByteArray>,
    )

    fun hasPermissions(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun loadDevices(): List<JetDevice> = runCatching {
        val list = JSONArray(prefs.getString("devices", "[]"))
        (0 until list.length()).map {
            val item = list.getJSONObject(it)
            JetDevice(item.getString("address"), item.getString("name"))
        }
    }.getOrDefault(emptyList())

    private fun saveDevices(devices: List<JetDevice>) {
        val json = JSONArray()
        devices.forEach { json.put(JSONObject().put("address", it.address).put("name", it.name)) }
        prefs.edit().putString("devices", json.toString()).apply()
        _state.update { it.copy(remembered = devices) }
    }

    fun rename(address: String, name: String) {
        if (name.isBlank()) return
        saveDevices(state.value.remembered.map { if (it.address == address) it.copy(name = name.trim()) else it })
        _state.update { if (it.activeAddress == address) it.copy(name = name.trim()) else it }
    }

    fun forget(address: String) {
        if (state.value.activeAddress == address) disconnect()
        if (prefs.getString("lastDevice", null) == address) prefs.edit().remove("lastDevice").apply()
        saveDevices(state.value.remembered.filterNot { it.address == address })
    }

    fun setCelsius(value: Boolean) {
        prefs.edit().putBoolean("celsius", value).apply()
        _state.update { it.copy(celsius = value) }
    }

    fun setTruncate(value: Boolean) {
        prefs.edit().putBoolean("truncate", value).apply()
        _state.update { it.copy(truncate = value) }
    }

    fun setAutoClock(value: Boolean) {
        prefs.edit().putBoolean("autoClock", value).apply()
        _state.update { it.copy(autoClock = value) }
    }

    fun unlockCasino() {
        prefs.edit().putBoolean("casinoUnlocked", true).apply()
        _state.update { it.copy(casinoUnlocked = true) }
    }

    fun setCasinoMode(value: Boolean) {
        if (!state.value.casinoUnlocked) return
        prefs.edit().putBoolean("casinoMode", value).apply()
        _state.update { it.copy(casinoMode = value) }
    }

    fun clearError() { _state.update { it.copy(error = null) } }

    fun start() {
        if (state.value.demo) return
        if (!hasPermissions()) {
            if (gatt != null) disconnect()
            return
        }
        if (!autoReconnect) return
        if (gatt != null) {
            if (state.value.ready && state.value.autoClock && !state.value.busy &&
                System.currentTimeMillis() - state.value.lastClockSyncMillis > 300_000) syncClock()
            return
        }
        val address = prefs.getString("lastDevice", null)
        val saved = state.value.remembered.firstOrNull { it.address == address }
        if (saved != null) connect(saved) else scan()
    }

    fun scan() {
        if (!hasPermissions()) {
            _state.update { it.copy(error = "Allow Nearby devices to find your BedJet.") }
            return
        }
        if (adapter?.isEnabled != true) {
            _state.update { it.copy(connection = "Bluetooth is off", error = "Turn on Bluetooth to connect.") }
            return
        }
        stopScan()
        _state.update { it.copy(scanning = true, nearby = emptyList(),
            connection = if (it.ready || it.activeAddress != null) it.connection else "Looking for BedJets…", error = null) }
        runCatching { adapter?.bluetoothLeScanner?.startScan(scanCallback) ?: error("Scanner unavailable") }
            .onFailure { failScan(it.message ?: "Scan failed"); return }
        scanJob = scope.launch { delay(12_000); stopScan() }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (hasPermissions()) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        _state.update {
            it.copy(scanning = false, connection = if (it.scanning && !it.ready &&
                it.activeAddress == null) "Not connected" else it.connection)
        }
    }

    private fun failScan(message: String) {
        stopScan()
        _state.update { it.copy(error = message) }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            scope.launch {
                if (!state.value.scanning || !hasPermissions()) return@launch
                val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                val services = result.scanRecord?.serviceUuids.orEmpty()
                if (name?.contains("bedjet", ignoreCase = true) != true &&
                    services.none { it.uuid == serviceUuid }) return@launch
                val device = JetDevice(result.device.address, name ?: "BedJet")
                _state.update { s ->
                    if (s.nearby.any { it.address == device.address }) s else s.copy(nearby = s.nearby + device)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scope.launch { failScan("Bluetooth scan failed ($errorCode)") }
        }
    }

    fun connect(device: JetDevice) {
        if (!hasPermissions()) { _state.update { it.copy(error = "Nearby devices permission is required.") }; return }
        if (adapter?.isEnabled != true) { _state.update { it.copy(error = "Bluetooth is off.") }; return }
        if (state.value.ready && state.value.activeAddress == device.address) return
        autoReconnect = true
        stopScan()
        closeConnection()
        _state.update { it.copy(demo = false, activeAddress = device.address, name = device.name,
            connection = "Connecting…", error = null, diagnostics = "") }
        try {
            gatt = adapter.getRemoteDevice(device.address).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            val current = gatt
            connectJob = scope.launch {
                delay(12_000)
                if (gatt === current && !state.value.ready) {
                    closeConnection()
                    _state.update { it.copy(connection = "Connection timed out") }
                }
            }
        } catch (e: Exception) {
            closeConnection()
            _state.update { it.copy(connection = "Unable to connect", error = e.message) }
        }
    }

    fun disconnect() {
        autoReconnect = false
        stopScan()
        closeConnection()
        _state.update { it.copy(connection = "Disconnected", demo = false) }
    }

    private fun closeConnection() {
        generation++
        connectJob?.cancel()
        reconnectJob?.cancel()
        temperatures.cancel()
        targetJob?.cancel()
        controlJob?.cancel()
        readJob?.cancel()
        metadataJob?.cancel()
        metadataJob = null
        pending?.result?.cancel()
        pending = null
        val old = gatt
        gatt = null
        command = null
        statusChar = null
        biodata = null
        runCatching { old?.disconnect() }
        runCatching { old?.close() }
        session.reset()
        _state.update {
            it.copy(ready = false, activeAddress = null, status = null, lastStatusMillis = 0,
                pendingTarget = null, busy = false, selectedMemory = null, selectedBiorhythm = null,
                memoryNames = List(3) { null }, biorhythmNames = List(3) { null },
                firmware = null, metadataLoading = false, metadataMessage = null,
                clockMessage = null, lastClockSyncMillis = 0, packetHex = "")
        }
    }

    fun close() {
        stopScan()
        closeConnection()
        scope.cancel()
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                if (gatt !== g) return@launch
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    _state.update { it.copy(connection = "Discovering controls…") }
                    if (!g.discoverServices()) connectionFailed("Service discovery failed")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    val wasReady = state.value.ready
                    val device = state.value.remembered.firstOrNull { it.address == state.value.activeAddress }
                    closeConnection()
                    _state.update { it.copy(connection = "Connection lost") }
                    if (wasReady && device != null) reconnectJob = scope.launch {
                        delay(1500)
                        if (gatt == null && !state.value.demo) connect(device)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, result: Int) {
            scope.launch {
                if (gatt !== g) return@launch
                if (result != BluetoothGatt.GATT_SUCCESS) { connectionFailed("Service discovery failed"); return@launch }
                val service = g.getService(serviceUuid)
                command = service?.getCharacteristic(UUID.fromString(BedJetProtocol.commandUuid))
                statusChar = service?.getCharacteristic(UUID.fromString(BedJetProtocol.statusUuid))
                biodata = service?.getCharacteristic(UUID.fromString(BedJetProtocol.biodataFullUuid))
                _state.update { s -> s.copy(diagnostics = service?.characteristics?.joinToString("\n") {
                    "${it.uuid}: 0x${it.properties.toString(16)}"
                } ?: "BedJet 3 service not found") }
                val cmd = command
                val status = statusChar
                if (cmd == null || status == null ||
                    cmd.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0 ||
                    status.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) == 0
                ) { connectionFailed("Unsupported Bluetooth controls"); return@launch }
                try {
                    if (!g.setCharacteristicNotification(status, true)) error("Could not subscribe to status")
                    val descriptor = status.getDescriptor(cccdUuid) ?: error("Missing status configuration")
                    val value = if (status.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    operation(g, descriptor.uuid, "descriptor") {
                        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
                        else { descriptor.value = value; g.writeDescriptor(descriptor) }
                    }
                    if (gatt !== g) return@launch
                    connectJob?.cancel()
                    val address = state.value.activeAddress ?: return@launch
                    val named = JetDevice(address, state.value.name)
                    if (state.value.remembered.none { it.address == address }) saveDevices(state.value.remembered + named)
                    prefs.edit().putString("lastDevice", address).apply()
                    _state.update { it.copy(ready = true, connection = "Connected") }
                    if (state.value.autoClock) syncClock()
                    // Some units only begin reporting after an explicit initial read.
                    if (state.value.status == null && status.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                        val before = revision
                        try {
                            val bytes = read(g, status)
                            if (gatt === g && revision == before) notifyStatus(g, status, bytes)
                        } catch (_: Exception) { /* Notifications can still supply status. */ }
                    }
                    if (gatt === g) refreshMetadata(automatic = true)
                } catch (e: Exception) {
                    if (gatt === g) connectionFailed(e.message ?: "Status subscription failed")
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            scope.launch { complete(g, descriptor.uuid, "descriptor", status, byteArrayOf()) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            scope.launch { complete(g, characteristic.uuid, "write", status, byteArrayOf()) }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            val bytes = value.copyOf()
            scope.launch { complete(g, characteristic.uuid, "read", status, bytes) }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            val bytes = characteristic.value?.copyOf() ?: byteArrayOf()
            scope.launch { complete(g, characteristic.uuid, "read", status, bytes) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val bytes = value.copyOf()
            scope.launch { notifyStatus(g, characteristic, bytes) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val bytes = characteristic.value?.copyOf() ?: byteArrayOf()
            scope.launch { notifyStatus(g, characteristic, bytes) }
        }
    }

    private fun connectionFailed(message: String) {
        closeConnection()
        _state.update { it.copy(connection = message, error = message) }
    }

    private fun complete(g: BluetoothGatt, uuid: UUID, kind: String, status: Int, value: ByteArray) {
        val op = pending ?: return
        if (gatt !== g || op.gatt !== g || op.uuid != uuid || op.kind != kind) return
        if (status == BluetoothGatt.GATT_SUCCESS) op.result.complete(value)
        else op.result.completeExceptionally(IllegalStateException("Bluetooth operation failed ($status)"))
    }

    private suspend fun operation(g: BluetoothGatt, uuid: UUID, kind: String, start: () -> Boolean): ByteArray =
        lane.withLock { operationLocked(g, uuid, kind, start) }

    // The caller owns the GATT lane, including across a metadata request/read pair.
    private suspend fun operationLocked(g: BluetoothGatt, uuid: UUID, kind: String, start: () -> Boolean): ByteArray {
        check(gatt === g) { "BedJet disconnected" }
        val result = CompletableDeferred<ByteArray>()
        val op = Pending(g, uuid, kind, result)
        pending = op
        try {
            check(start()) { "Bluetooth operation was not accepted" }
            return withTimeout(3000) { result.await() }
        } catch (e: CancellationException) {
            // Closing a timed-out operation prevents a late callback from
            // completing a different command on the same connection.
            if (gatt === g) connectionFailed("Bluetooth operation interrupted")
            throw e
        } finally {
            if (pending === op) pending = null
        }
    }

    private suspend fun read(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic): ByteArray =
        operation(g, characteristic.uuid, "read") { g.readCharacteristic(characteristic) }

    private suspend fun write(packet: ByteArray?, requireResponse: Boolean = false,
                              stillWanted: () -> Boolean = { true }) {
        requireNotNull(packet) { "Setting is unavailable in this mode" }
        check(state.value.ready) { "BedJet is not connected" }
        if (!stillWanted()) throw SupersededTarget()
        if (state.value.demo) return
        val g = gatt ?: error("BedJet disconnected")
        val cmd = command ?: error("Command characteristic unavailable")
        lane.withLock { writeLocked(g, cmd, packet, requireResponse, stillWanted) }
    }

    private suspend fun writeLocked(g: BluetoothGatt, cmd: BluetoothGattCharacteristic, packet: ByteArray,
                                    requireResponse: Boolean = false, stillWanted: () -> Boolean = { true }) {
        val type = when {
            requireResponse && cmd.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            requireResponse -> error("Acknowledged writes unavailable")
            cmd.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            cmd.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> error("Command characteristic unavailable")
        }
        operationLocked(g, cmd.uuid, "write") {
            // Recheck after waiting for the GATT lane: a mode change or a newer
            // tap may have cancelled this target while a read was in progress.
            if (!stillWanted()) throw SupersededTarget()
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(cmd, packet, type) == BluetoothStatusCodes.SUCCESS
            else { cmd.writeType = type; cmd.value = packet; g.writeCharacteristic(cmd) }
        }
    }

    private fun notifyStatus(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (gatt !== g || characteristic.uuid != statusChar?.uuid) return
        if (readJob?.isActive == true) return
        if (BedJetProtocol.decodeStatus(bytes) == null) return
        val more = session.receive(bytes)
        // Avoid a Formatter allocation per byte and a separate UI emission.
        val hex = bytes.joinToString(" ") { b -> (b.toInt() and 255).toString(16).padStart(2, '0').uppercase() }
        publish(hex)
        if (more && characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 && readJob?.isActive != true) {
            readJob = scope.launch {
                try {
                    val extra = read(g, characteristic)
                    if (gatt === g) {
                        if (BedJetProtocol.decodeStatus(extra) != null) {
                            session.receive(extra)
                            publish()
                        } else if (session.receiveContinuation(extra)) publish()
                    }
                } catch (_: CancellationException) { }
                catch (_: Exception) { /* Base status remains usable. */ }
            }
        }
    }

    private fun publish(packetHex: String? = null) {
        val value = session.status ?: return
        val previous = state.value.status
        val changedMode = previous != null && previous.modeCode != value.modeCode
        if (changedMode) temperatures.cancel()
        revision++
        _state.update {
            it.copy(status = value, lastStatusMillis = System.currentTimeMillis(),
                packetHex = packetHex ?: it.packetHex,
                pendingTarget = if (changedMode) null else it.pendingTarget,
                selectedMemory = if (value.modeCode == 0) null else it.selectedMemory,
                selectedBiorhythm = if (value.modeCode == 0) null else it.selectedBiorhythm)
        }
    }

    fun demo() {
        stopScan()
        closeConnection()
        _state.update { it.copy(demo = true, ready = true, name = "Demo BedJet", connection = "Simulation",
            memoryNames = listOf("Sleep", "Warm up", "Cool down"), biorhythmNames = listOf("Night", null, null), firmware = "Demo", error = null) }
        simulate(1, 52, 35, 7200)
    }

    private fun simulate(mode: Int, target: Int, fan: Int, seconds: Int, led: Boolean? = null, muted: Boolean? = null) {
        val old = state.value.status
        val maximum = when (mode) { 2 -> 10; 1 -> 240; else -> 600 }
        val remaining = if (mode == 0) 0 else seconds.coerceIn(0, maximum * 60)
        val bytes = ByteArray(32)
        val fields = mapOf(1 to 0x56, 2 to 32, 3 to 1, 4 to remaining / 3600,
            5 to remaining / 60 % 60, 6 to remaining % 60, 7 to 51, 8 to target, 9 to mode,
            10 to fan / 5 - 1, 11 to maximum / 60, 12 to maximum % 60, 13 to 38, 14 to 86,
            17 to 44, 27 to ((if (led ?: old?.ledEnabled ?: true) 16 else 0) or (if (muted ?: old?.beepsMuted ?: false) 1 else 0)))
        fields.forEach { (index, value) -> bytes[index] = value.toByte() }
        session.receive(bytes)
        publish()
    }

    private fun recent() {
        check(state.value.demo || System.currentTimeMillis() - state.value.lastStatusMillis < 15_000) {
            "Waiting for fresh BedJet status"
        }
    }

    fun adjacent(direction: Int): Int? {
        val s = state.value
        val r = s.status ?: return null
        if (!s.ready || s.busy || r.modeCode !in listOf(1, 3, 4, 5)) return null
        return Temperature.adjacentStep(s.pendingTarget ?: r.targetStep, direction, r.minTargetStep,
            r.maxTargetStep, s.celsius, s.truncate)
    }

    fun adjust(direction: Int): Boolean {
        val step = adjacent(direction) ?: return false
        try {
            recent()
        } catch (e: IllegalStateException) {
            _state.update { it.copy(error = e.message) }
            return false
        }
        temperatures.request(step)
        _state.update { it.copy(pendingTarget = step, selectedMemory = null, selectedBiorhythm = null, error = null) }
        if (targetJob?.isActive == true) return true
        val epoch = generation
        targetJob = scope.launch {
            try {
                while (generation == epoch && state.value.ready && temperatures.desiredStep != null) {
                    // Briefly coalesce taps without delaying the visible setpoint.
                    delay(75)
                    if (generation != epoch || temperatures.desiredStep == null) break
                    val mode = state.value.status?.modeCode ?: break
                    val target = temperatures.takeAttempt() ?: error("BedJet did not confirm the temperature")
                    recent()
                    val before = revision
                    try {
                        write(session.targetCommand(target)) {
                            generation == epoch && temperatures.desiredStep == target &&
                                state.value.status?.modeCode == mode && session.targetCommand(target) != null
                        }
                    } catch (_: SupersededTarget) {
                        continue
                    }
                    state.value.status?.let { if (state.value.demo) simulate(it.modeCode, target, it.fanPercent, it.remainingSeconds) }
                    // React immediately to new taps or status notifications,
                    // instead of waiting for a polling interval to expire.
                    withTimeoutOrNull(1500) {
                        state.first {
                            generation != epoch || it.pendingTarget != target ||
                                it.status?.modeCode != mode ||
                                (revision > before && it.status.targetStep == target)
                        }
                    }
                    if (generation == epoch && state.value.status?.modeCode == mode &&
                        revision > before && state.value.status?.targetStep == target &&
                        temperatures.confirm(target)) {
                        _state.update { it.copy(pendingTarget = null, targetConfirmationCount = it.targetConfirmationCount + 1) }
                    }
                }
            } catch (_: CancellationException) { }
            catch (e: Exception) { if (generation == epoch) _state.update { it.copy(error = e.message) } }
            finally {
                if (generation == epoch) {
                    temperatures.cancel()
                    _state.update { it.copy(pendingTarget = null) }
                }
            }
        }
        return true
    }

    private fun control(cancelTemperature: Boolean = false, block: suspend () -> Unit) {
        if (!state.value.ready || state.value.busy) return
        val epoch = generation
        _state.update { it.copy(busy = true, error = null) }
        controlJob = scope.launch {
            try {
                if (cancelTemperature) {
                    temperatures.cancel()
                    _state.update { it.copy(pendingTarget = null) }
                }
                targetJob?.join()
                check(generation == epoch && state.value.ready) { "BedJet disconnected" }
                block()
            } catch (_: CancellationException) { }
            catch (e: Exception) { if (generation == epoch) _state.update { it.copy(error = e.message ?: "Command failed") } }
            finally { if (generation == epoch) _state.update { it.copy(busy = false) } }
        }
    }

    private suspend fun confirmed(packet: ByteArray?, matches: (BedJetStatus) -> Boolean, demoChange: () -> Unit) {
        val epoch = generation
        val before = revision
        write(packet)
        if (state.value.demo) { demoChange(); return }
        val until = System.currentTimeMillis() + 6000
        while (generation == epoch && System.currentTimeMillis() < until) {
            if (revision > before && state.value.status?.let(matches) == true) return
            delay(100)
        }
        error("BedJet did not confirm the change")
    }

    fun mode(code: Int) = control(cancelTemperature = true) {
        _state.update { it.copy(selectedMemory = null, selectedBiorhythm = null) }
        confirmed(BedJetProtocol.modeCommand(code), { it.modeCode == code }) {
            simulate(code, state.value.status?.targetStep ?: 52, state.value.status?.fanPercent ?: 35, 7200)
        }
    }

    fun fan(percent: Int) = control {
        recent()
        _state.update { it.copy(selectedMemory = null, selectedBiorhythm = null) }
        confirmed(session.fanCommand(percent), { it.fanPercent == percent }) {
            state.value.status?.let { simulate(it.modeCode, it.targetStep, percent, it.remainingSeconds) }
        }
    }

    fun timer(minutes: Int) = control {
        recent()
        _state.update { it.copy(selectedMemory = null, selectedBiorhythm = null) }
        confirmed(session.timerCommand(minutes), { kotlin.math.abs(it.remainingSeconds - minutes * 60) <= 10 }) {
            state.value.status?.let { simulate(it.modeCode, it.targetStep, it.fanPercent, minutes * 60) }
        }
    }

    private suspend fun sendClock() {
        val now = LocalTime.now()
        write(session.clockCommand(now.hour, now.minute))
        _state.update { it.copy(clockMessage = "Clock update sent", lastClockSyncMillis = System.currentTimeMillis()) }
    }

    fun syncClock() = control { sendClock() }

    fun preset(slot: Int, bio: Boolean = false) = control(cancelTemperature = true) {
        val packet = if (bio) BedJetProtocol.biorhythmCommand(slot) else BedJetProtocol.memoryCommand(slot)
        requireNotNull(packet)
        sendClock()
        write(packet)
        if (state.value.demo) simulate(1, 50 + slot, 25 + 5 * slot, 3600)
        _state.update { it.copy(selectedMemory = if (bio) null else slot, selectedBiorhythm = if (bio) slot else null) }
    }

    fun led(enabled: Boolean) = control {
        confirmed(BedJetProtocol.ledCommand(enabled), { it.ledEnabled == enabled }) {
            state.value.status?.let { simulate(it.modeCode, it.targetStep, it.fanPercent, it.remainingSeconds, led = enabled) }
        }
    }

    fun mute(muted: Boolean) = control {
        confirmed(BedJetProtocol.muteCommand(muted), { it.beepsMuted == muted }) {
            state.value.status?.let { simulate(it.modeCode, it.targetStep, it.fanPercent, it.remainingSeconds, muted = muted) }
        }
    }

    fun refreshMetadata() = refreshMetadata(automatic = false)

    private fun refreshMetadata(automatic: Boolean) {
        if (!state.value.ready || state.value.demo || metadataJob?.isActive == true) return
        val g = gatt ?: return
        val cmd = command
        val data = biodata
        if (cmd == null || cmd.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0 ||
            data == null || data.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) {
            _state.update { it.copy(metadataMessage = "Device information unavailable on this connection") }
            return
        }
        val epoch = generation
        _state.update { it.copy(metadataLoading = true, metadataMessage = null) }
        metadataJob = scope.launch {
            var received = 0
            try {
                // Memories are the most useful dashboard metadata; fetch them first.
                for (type in listOf(1, 4, 0x20)) {
                    try {
                        for (tag in 0..1) {
                            val bytes = readMetadata(g, cmd, data, type, tag)
                            if (generation != epoch) return@launch
                            val slots = (1..3).map { BedJetProtocol.metadataSlot(bytes, type, tag, it) }
                            if (slots.any { it != null }) {
                                _state.update {
                                    when (type) {
                                        0x20 -> it.copy(firmware = slots[0])
                                        1 -> it.copy(memoryNames = slots)
                                        else -> it.copy(biorhythmNames = slots)
                                    }
                                }
                                received++
                                break
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (generation != epoch) return@launch
                        // An unsupported metadata type should not prevent the others.
                    }
                    delay(100)
                }
            } finally {
                if (generation == epoch) {
                    _state.update {
                        it.copy(metadataLoading = false, metadataMessage = when {
                            received == 0 -> "Device information unavailable"
                            received < 3 -> "Some device information unavailable"
                            !automatic -> "Device information refreshed"
                            else -> null
                        })
                    }
                }
            }
        }
    }

    private suspend fun readMetadata(g: BluetoothGatt, cmd: BluetoothGattCharacteristic,
                                     data: BluetoothGattCharacteristic, type: Int, tag: Int): ByteArray {
        while (gatt === g && state.value.ready) {
            // Let pending setpoints and explicit controls go first. Once started,
            // keep the request and read together so another write can't replace
            // the biodata response before it is read.
            if (!state.value.busy && targetJob?.isActive != true) {
                val bytes = lane.withLock {
                    check(gatt === g) { "BedJet disconnected" }
                    if (state.value.busy || targetJob?.isActive == true) return@withLock null
                    writeLocked(g, cmd, requireNotNull(BedJetProtocol.metadataCommand(type, tag)), requireResponse = true)
                    operationLocked(g, data.uuid, "read") { g.readCharacteristic(data) }
                }
                if (bytes != null) return bytes
            }
            delay(100)
        }
        error("BedJet disconnected")
    }
}
