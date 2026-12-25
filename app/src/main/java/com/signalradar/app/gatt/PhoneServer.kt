package com.signalradar.app.gatt

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.signalradar.app.scan.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

/** One item the phone offers to other devices. [bits] are Android's property bits. */
data class Offer(val uuid: String, val name: String, val bits: Int, val bytes: ByteArray) {
    val readable get() = bits and 0x02 != 0
    val writable get() = bits and 0x0C != 0
    val live get() = bits and 0x30 != 0
}

/** A ready-made service the phone can pretend to have. */
data class Role(val label: String, val about: String, val service: String, val items: List<Offer>)

object Roles {
    fun full(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
    private const val READ = 0x02
    private const val QUICK = 0x04
    private const val WRITE = 0x08
    private const val LIVE = 0x10

    val ready = listOf(
        Role("Battery", "Shows a battery level.", full(0x180F), listOf(Offer(full(0x2A19), "Battery level", READ or LIVE, byteArrayOf(80)))),
        Role("Heart rate", "Acts like a chest strap.", full(0x180D), listOf(
            Offer(full(0x2A37), "Heart rate", LIVE, byteArrayOf(0, 72)), Offer(full(0x2A38), "Where it's worn", READ, byteArrayOf(1)))),
        Role("Room sensor", "Shares temperature and humidity.", full(0x181A), listOf(
            Offer(full(0x2A6E), "Temperature", READ or LIVE, byteArrayOf(0x34, 0x08)), Offer(full(0x2A6F), "Humidity", READ or LIVE, byteArrayOf(0x94.toByte(), 0x11)))),
        Role("Text link", "Sends and receives text, like many hobby boards.", "6e400001-b5a3-f393-e0a9-e50e24dcca9e", listOf(
            Offer("6e400002-b5a3-f393-e0a9-e50e24dcca9e", "Text sent to this phone", WRITE or QUICK, ByteArray(0)),
            Offer("6e400003-b5a3-f393-e0a9-e50e24dcca9e", "Text from this phone", READ or LIVE, "Hello".toByteArray()))),
    )

    /** A service of the user's own. Blank codes get fresh random ones. */
    fun custom(service: String, item: String, read: Boolean, write: Boolean, live: Boolean, value: ByteArray): Role {
        fun code(s: String) = s.trim().let { t ->
            if (t.isEmpty()) UUID.randomUUID().toString()
            else GattCatalog.number(t)?.let { full(it) } ?: requireNotNull(runCatching { UUID.fromString(t) }.getOrNull()?.toString()?.takeIf { t.length == 36 }) {
                "Use a short code like 180F, or a full 36-character one."
            }
        }
        require(read || write || live) { "Pick at least one thing others can do." }
        val bits = (if (read) READ else 0) or (if (write) WRITE or QUICK else 0) or (if (live) LIVE else 0)
        return Role("My own", "Your own service.", code(service), listOf(Offer(code(item), "My item", bits, value)))
    }
}

data class ServerState(
    val on: Boolean = false,
    val starting: Boolean = false,
    val problem: String? = null,
    val roles: List<Role> = emptyList(),
    /** Connected devices by address, with the name to show. */
    val guests: Map<String, String> = emptyMap(),
    /** Item code -> addresses that asked for live updates. */
    val watching: Map<String, Set<String>> = emptyMap(),
)

/** Makes the phone act as a Bluetooth LE device that others can connect to. Runs only while its screen is in use. */
@SuppressLint("MissingPermission")
class PhoneServer(private val app: Application) : AndroidViewModel(app) {
    private val state = MutableStateFlow(ServerState())
    val server: StateFlow<ServerState> = state
    private val lines = MutableStateFlow<List<LogLine>>(emptyList())
    val log: StateFlow<List<LogLine>> = lines

    private var gatt: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    @Volatile private var added: CompletableDeferred<Int>? = null
    @Volatile private var sent: CompletableDeferred<Unit>? = null
    private val advertised = CompletableDeferredBox()
    private val lock = Any()
    private val values = HashMap<String, ByteArray>()
    private val switches = HashMap<Pair<String, String>, ByteArray>()
    private val prepared = HashMap<Pair<String, String>, ByteArray>()
    private var idle: Job? = null
    private var start: Job? = null

    private class CompletableDeferredBox { @Volatile var now: CompletableDeferred<Int>? = null }

    private fun note(text: String) { lines.update { (it + LogLine(System.currentTimeMillis(), text)).takeLast(1000) } }
    fun clearLog() { lines.value = emptyList() }

    private fun offer(uuid: String) = state.value.roles.flatMap { it.items }.firstOrNull { it.uuid == uuid }
    private fun who(d: BluetoothDevice) = state.value.guests[d.address] ?: "A device"

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(s: AdvertiseSettings?) { advertised.now?.complete(0) }
        override fun onStartFailure(code: Int) { advertised.now?.complete(code) }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) { added?.complete(status) }

        override fun onConnectionStateChange(d: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val n = runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Unnamed device"
                state.update { it.copy(guests = it.guests + (d.address to n)) }
                note("$n connected")
            } else if (d.address in state.value.guests) {
                note("${who(d)} disconnected")
                synchronized(lock) { switches.keys.removeAll { it.first == d.address }; prepared.keys.removeAll { it.first == d.address } }
                state.update { s -> s.copy(guests = s.guests - d.address, watching = s.watching.mapValues { it.value - d.address }) }
            }
        }

        private fun answer(d: BluetoothDevice, id: Int, status: Int, offset: Int, value: ByteArray?) {
            runCatching { gatt?.sendResponse(d, id, status, offset, value) }
        }

        override fun onCharacteristicReadRequest(d: BluetoothDevice, id: Int, offset: Int, c: BluetoothGattCharacteristic) {
            val uuid = c.uuid.toString()
            val v = synchronized(lock) { values[uuid] } ?: ByteArray(0)
            if (offset > v.size) { answer(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); return }
            answer(d, id, BluetoothGatt.GATT_SUCCESS, offset, v.copyOfRange(offset, v.size))
            if (offset == 0) note("${who(d)} read ${offer(uuid)?.name ?: "an item"}")
        }

        override fun onCharacteristicWriteRequest(
            d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val uuid = c.uuid.toString()
            val v = value ?: ByteArray(0)
            var status = BluetoothGatt.GATT_SUCCESS
            if (offer(uuid)?.writable != true) status = BluetoothGatt.GATT_WRITE_NOT_PERMITTED
            else if (preparedWrite) synchronized(lock) {
                val old = prepared[d.address to uuid] ?: ByteArray(0)
                if (offset != old.size) status = BluetoothGatt.GATT_INVALID_OFFSET
                else if (old.size + v.size > 512) status = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                else prepared[d.address to uuid] = old + v
            } else received(d, uuid, v)
            if (responseNeeded) answer(d, id, status, offset, v)
        }

        override fun onExecuteWrite(d: BluetoothDevice, id: Int, execute: Boolean) {
            val waiting = synchronized(lock) {
                prepared.filterKeys { it.first == d.address }.toMap().also { m -> prepared.keys.removeAll(m.keys) }
            }
            if (execute) waiting.forEach { (k, v) -> received(d, k.second, v) }
            answer(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onDescriptorReadRequest(d: BluetoothDevice, id: Int, offset: Int, n: BluetoothGattDescriptor) {
            val v = synchronized(lock) { switches[d.address to n.characteristic.uuid.toString()] } ?: byteArrayOf(0, 0)
            if (offset > v.size) answer(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else answer(d, id, BluetoothGatt.GATT_SUCCESS, offset, v.copyOfRange(offset, v.size))
        }

        override fun onDescriptorWriteRequest(
            d: BluetoothDevice, id: Int, n: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val uuid = n.characteristic.uuid.toString()
            val v = value ?: ByteArray(0)
            val ok = n.uuid == SWITCH && v.size == 2 && offset == 0
            if (ok) {
                val on = v[0].toInt() and 3 != 0
                synchronized(lock) { switches[d.address to uuid] = v }
                state.update { s ->
                    val now = s.watching[uuid].orEmpty()
                    s.copy(watching = s.watching + (uuid to if (on) now + d.address else now - d.address))
                }
                note("${who(d)} turned live updates ${if (on) "on" else "off"} for ${offer(uuid)?.name ?: "an item"}")
            }
            if (responseNeeded) answer(d, id, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, v)
        }

        override fun onNotificationSent(d: BluetoothDevice, status: Int) { sent?.complete(Unit) }
        override fun onMtuChanged(d: BluetoothDevice, mtu: Int) = note("${who(d)} asked for messages of $mtu bytes")
    }

    private fun received(d: BluetoothDevice, uuid: String, v: ByteArray) {
        store(uuid, v)
        val text = GattValues.decode(uuid, v) ?: GattValues.text(v)
        note("${who(d)} sent ${offer(uuid)?.name ?: "a value"}: ${listOfNotNull(text, "[${GattValues.hex(v)}]").joinToString(" ")}")
    }

    private fun store(uuid: String, v: ByteArray) {
        synchronized(lock) { values[uuid] = v }
        state.update { s -> s.copy(roles = s.roles.map { r -> r.copy(items = r.items.map { if (it.uuid == uuid) it.copy(bytes = v) else it }) }) }
    }

    /** Starts only from the user's tap. [showName] also broadcasts the phone's Bluetooth name. */
    fun start(roles: List<Role>, showName: Boolean) {
        if (state.value.on || state.value.starting) return
        state.value = ServerState(starting = true, roles = roles)
        start = viewModelScope.launch {
            try {
                open(roles, showName)
                state.update { it.copy(on = true, starting = false) }
                note("Your phone is now a Bluetooth device")
            } catch (e: Exception) {
                shut()
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val why = when (e) {
                    is SecurityException -> "Android needs the Nearby devices permission for this."
                    is TimeoutCancellationException -> "Bluetooth didn't answer. Turn it off and on, then try again."
                    else -> e.message ?: "Couldn't start."
                }
                note(why)
                state.value = ServerState(problem = why)
            }
        }
    }

    private suspend fun open(roles: List<Role>, showName: Boolean) {
        val manager = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: error("This phone has no Bluetooth.")
        check(adapter.isEnabled) { "Turn Bluetooth on first." }
        val ad = adapter.bluetoothLeAdvertiser ?: error("This phone can't act as a Bluetooth device.")
        val g = manager.openGattServer(app, callback) ?: error("Android couldn't open this feature. Try again.")
        gatt = g
        synchronized(lock) { values.clear(); switches.clear(); prepared.clear(); roles.forEach { r -> r.items.forEach { values[it.uuid] = it.bytes } } }
        for (r in roles) {
            val s = BluetoothGattService(UUID.fromString(r.service), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            for (o in r.items) {
                val access = (if (o.readable) BluetoothGattCharacteristic.PERMISSION_READ else 0) or (if (o.writable) BluetoothGattCharacteristic.PERMISSION_WRITE else 0)
                val c = BluetoothGattCharacteristic(UUID.fromString(o.uuid), o.bits, access)
                if (o.live) c.addDescriptor(BluetoothGattDescriptor(SWITCH, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
                s.addCharacteristic(c)
            }
            val done = CompletableDeferred<Int>().also { added = it }
            check(g.addService(s)) { "Android refused the ${r.label} service." }
            check(withTimeout(5_000) { done.await() } == BluetoothGatt.GATT_SUCCESS) { "Android refused the ${r.label} service." }
        }
        val settings = AdvertiseSettings.Builder().setConnectable(true).setTimeout(0)
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).build()
        // A broadcast only has room for a few codes: every short one, or a single long one.
        val short = roles.filter { GattCatalog.number(it.service) != null }
        val data = AdvertiseData.Builder().setIncludeDeviceName(false)
        (short.ifEmpty { roles.take(1) }).forEach { data.addServiceUuid(ParcelUuid.fromString(it.service)) }
        val reply = AdvertiseData.Builder().setIncludeDeviceName(showName)
        if (!showName) roles.firstOrNull { short.isNotEmpty() && it !in short }?.let { reply.addServiceUuid(ParcelUuid.fromString(it.service)) }
        val started = CompletableDeferred<Int>().also { advertised.now = it }
        advertiser = ad
        ad.startAdvertising(settings, data.build(), reply.build(), advertiseCallback)
        when (val code = withTimeout(5_000) { started.await() }) {
            0 -> {}
            AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> error("That's too much to broadcast. Hide the phone's name or pick fewer services.")
            AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> error("This phone can't act as a Bluetooth device.")
            AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> error("Other apps are broadcasting already. Close one and try again.")
            else -> error("Broadcasting failed (code $code).")
        }
    }

    /** Changes a value and sends it to everyone who asked for live updates. */
    @Suppress("DEPRECATION")
    fun change(uuid: String, v: ByteArray) {
        store(uuid, v)
        val name = offer(uuid)?.name ?: "item"
        note("$name is now ${GattValues.decode(uuid, v) ?: GattValues.text(v) ?: "[${GattValues.hex(v)}]"}")
        val g = gatt ?: return
        val to = state.value.watching[uuid].orEmpty()
        val c = g.services.flatMap { it.characteristics }.firstOrNull { it.uuid.toString() == uuid } ?: return
        viewModelScope.launch {
            for (d in runCatching { app.getSystemService(BluetoothManager::class.java).getConnectedDevices(BluetoothProfile.GATT_SERVER) }.getOrDefault(emptyList())) {
                if (d.address !in to) continue
                val done = CompletableDeferred<Unit>().also { sent = it }
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= 33) g.notifyCharacteristicChanged(d, c, false, v) == BluetoothStatusCodes.SUCCESS
                    else { c.value = v; g.notifyCharacteristicChanged(d, c, false) }
                }.getOrDefault(false)
                if (ok) withTimeoutOrNull(2_000) { done.await() }
                note(if (ok) "Sent the update to ${who(d)}" else "Couldn't reach ${who(d)}")
            }
        }
    }

    fun drop(address: String) {
        runCatching { GattSession.adapter(app)?.getRemoteDevice(address)?.let { gatt?.cancelConnection(it) } }
    }

    private fun shut() {
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        runCatching { gatt?.clearServices() }
        runCatching { gatt?.close() }
        advertiser = null
        gatt = null
    }

    fun stop() {
        start?.cancel(); idle?.cancel()
        if (state.value.on) note("Stopped")
        shut()
        state.value = ServerState()
    }

    fun background(away: Boolean) {
        idle?.cancel()
        if (away && state.value.on) idle = viewModelScope.launch { delay(120_000); stop(); note("Stopped after two minutes in the background") }
    }

    fun logText(): String {
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        return "Signal Radar log, phone as a Bluetooth device\n" + lines.value.joinToString("\n") { time.format(java.util.Date(it.at)) + "  " + it.text } + "\n"
    }

    override fun onCleared() = stop()

    companion object {
        private val SWITCH: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
