package com.signalradar.app.gatt

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import com.signalradar.app.scan.FoundItem
import com.signalradar.app.scan.GattReport
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Something the device or Android did on its own, outside a request. */
sealed interface LinkEvent {
    class Changed(val place: Int, val bytes: ByteArray) : LinkEvent
    data class Mtu(val size: Int) : LinkEvent
    data class Phy(val send: Int, val receive: Int) : LinkEvent
    data object ServicesChanged : LinkEvent
    data class Down(val reason: String) : LinkEvent
}

/**
 * One Bluetooth LE connection. Android allows a single GATT request at a time, so every request
 * waits its turn and then waits for the device's answer.
 */
@SuppressLint("MissingPermission")
class GattSession(private val ctx: Context, private val device: BluetoothDevice, private val onEvent: (LinkEvent) -> Unit = {}) {
    class Reply(val status: Int, val bytes: ByteArray? = null, val a: Int = 0, val b: Int = 0) {
        val ok get() = status == BluetoothGatt.GATT_SUCCESS
    }
    class Ended(message: String) : Exception(message)
    private enum class Op { SERVICES, READ, WRITE, NOTE_READ, NOTE_WRITE, MTU, RSSI, PHY_READ, PHY_SET, RELIABLE }
    private class Pending(val op: Op, val reply: CompletableDeferred<Reply>)

    private var gatt: BluetoothGatt? = null
    private val turn = Mutex()
    private val connected = CompletableDeferred<Unit>()
    @Volatile private var ended: Ended? = null
    @Volatile private var pending: Pending? = null
    /** The device's own objects, in the order the report counts them. */
    @Volatile private var places: List<BluetoothGattCharacteristic> = emptyList()

    private fun finish(op: Op, reply: Reply) {
        pending?.takeIf { it.op == op }?.reply?.complete(reply)
    }

    private fun changed(c: BluetoothGattCharacteristic, value: ByteArray?) {
        val i = places.indexOfFirst { it === c }.takeIf { it >= 0 }
            ?: places.indexOfFirst { it.uuid == c.uuid && it.instanceId == c.instanceId && it.service?.uuid == c.service?.uuid }
        if (i >= 0) onEvent(LinkEvent.Changed(i, value?.copyOf() ?: ByteArray(0)))
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected.complete(Unit)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                if (ended != null) return
                val was = connected.isCompleted
                val e = Ended(if (was) "The device disconnected (code $status)." else "Couldn't connect (code $status). Check it's awake and close to you.")
                ended = e
                connected.completeExceptionally(e)
                pending?.reply?.completeExceptionally(e)
                if (was) onEvent(LinkEvent.Down(e.message.orEmpty()))
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = finish(Op.SERVICES, Reply(status))
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(Op.READ, Reply(status, c.value))
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            finish(Op.READ, Reply(status, value))
        @Suppress("DEPRECATION")
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(Op.WRITE, Reply(status, c.value)) // the echoed bytes, used by checked sending
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) = changed(c, c.value)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = changed(c, value)
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            finish(Op.NOTE_READ, Reply(status, d.value))
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) =
            finish(Op.NOTE_READ, Reply(status, value))
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = finish(Op.NOTE_WRITE, Reply(status))
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) onEvent(LinkEvent.Mtu(mtu))
            finish(Op.MTU, Reply(status, a = mtu))
        }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) = finish(Op.RSSI, Reply(status, a = rssi))
        override fun onPhyRead(g: BluetoothGatt, tx: Int, rx: Int, status: Int) = finish(Op.PHY_READ, Reply(status, a = tx, b = rx))
        override fun onPhyUpdate(g: BluetoothGatt, tx: Int, rx: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) onEvent(LinkEvent.Phy(tx, rx))
            finish(Op.PHY_SET, Reply(status, a = tx, b = rx))
        }
        override fun onReliableWriteCompleted(g: BluetoothGatt, status: Int) = finish(Op.RELIABLE, Reply(status))
        override fun onServiceChanged(g: BluetoothGatt) = onEvent(LinkEvent.ServicesChanged)
    }

    private suspend fun request(op: Op, timeout: Long, start: (BluetoothGatt) -> Boolean): Reply = turn.withLock { ask(op, timeout, start) }

    private suspend fun ask(op: Op, timeout: Long, start: (BluetoothGatt) -> Boolean): Reply {
        ended?.let { throw it }
        val g = gatt ?: throw Ended("Not connected.")
        val reply = CompletableDeferred<Reply>()
        pending = Pending(op, reply)
        try {
            if (!start(g)) throw Refused()
            return withTimeout(timeout) { reply.await() }
        } finally {
            pending = null
        }
    }

    /** Android wouldn't start this request. The connection itself is fine. */
    class Refused : Exception("Android refused this request.")

    /** Connects and lists everything the device offers. */
    suspend fun open(): GattReport {
        gatt = device.connectGatt(ctx.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw Ended("Couldn't start a connection.")
        withTimeout(15_000L) { connected.await() }
        return services()
    }

    /** Asks the device for its list again. */
    suspend fun services(): GattReport {
        val found = request(Op.SERVICES, 15_000L) { it.discoverServices() }
        if (!found.ok) throw Ended("Couldn't list its services (code ${found.status}).")
        val list = gatt?.services.orEmpty()
        places = list.flatMap { it.characteristics }
        return GattReport.from(list.map { s ->
            s.uuid.toString() to s.characteristics.map { c -> FoundItem(c.uuid.toString(), c.properties, c.descriptors.map { it.uuid.toString() }) }
        })
    }

    @Suppress("DEPRECATION")
    suspend fun read(place: Int): Reply = request(Op.READ, 5_000L) { it.readCharacteristic(places[place]) }

    @Suppress("DEPRECATION")
    suspend fun readNote(place: Int, index: Int): Reply = request(Op.NOTE_READ, 5_000L) { it.readDescriptor(places[place].descriptors[index]) }

    @Suppress("DEPRECATION")
    private fun put(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, type: Int): Boolean =
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
        else { c.writeType = type; c.value = value; g.writeCharacteristic(c) }

    /** [type] is one of BluetoothGattCharacteristic.WRITE_TYPE_*. */
    suspend fun write(place: Int, value: ByteArray, type: Int): Reply = request(Op.WRITE, 10_000L) { put(it, places[place], value, type) }

    /** Sends, compares what the device says it received, and only then lets it take effect. */
    @Suppress("DEPRECATION")
    suspend fun writeChecked(place: Int, value: ByteArray): Reply = turn.withLock {
        val g = gatt ?: throw Ended("Not connected.")
        if (!g.beginReliableWrite()) throw Refused()
        try {
            val echo = ask(Op.WRITE, 10_000L) { put(it, places[place], value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) }
            if (!echo.ok) { g.abortReliableWrite(); return@withLock echo }
            // Android 13 and newer compare the bytes themselves and don't hand them back.
            if (Build.VERSION.SDK_INT < 33 && echo.bytes?.contentEquals(value) != true) { g.abortReliableWrite(); return@withLock Reply(MISMATCH) }
            ask(Op.RELIABLE, 10_000L) { it.executeReliableWrite() }
        } catch (e: Exception) {
            runCatching { g.abortReliableWrite() }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    suspend fun writeNote(place: Int, index: Int, value: ByteArray): Reply = request(Op.NOTE_WRITE, 5_000L) { g ->
        val d = places[place].descriptors[index]
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        else { d.value = value; g.writeDescriptor(d) }
    }

    /** Turns live updates for an item on or off, using confirmed ones only when that's all it has. */
    suspend fun watch(place: Int, on: Boolean): Reply {
        val c = places[place]
        val g = gatt ?: throw Ended("Not connected.")
        if (!g.setCharacteristicNotification(c, on)) throw Refused()
        val index = c.descriptors.indexOfFirst { it.uuid.toString().startsWith("00002902") }
        if (index < 0) return Reply(BluetoothGatt.GATT_SUCCESS) // some gadgets send updates without the switch
        val value = when {
            !on -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val r = writeNote(place, index, value)
        if (!r.ok) g.setCharacteristicNotification(c, !on)
        return r
    }

    suspend fun mtu(size: Int): Reply = request(Op.MTU, 5_000L) { it.requestMtu(size) }
    suspend fun rssi(): Reply = request(Op.RSSI, 3_000L) { it.readRemoteRssi() }
    suspend fun phy(): Reply = request(Op.PHY_READ, 3_000L) { it.readPhy(); true }
    suspend fun setPhy(mask: Int): Reply = request(Op.PHY_SET, 5_000L) { it.setPreferredPhy(mask, mask, BluetoothDevice.PHY_OPTION_NO_PREFERRED); true }
    fun priority(level: Int): Boolean = gatt?.requestConnectionPriority(level) == true

    fun close() {
        ended = ended ?: Ended("Closed.")
        pending?.reply?.completeExceptionally(ended!!)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    companion object {
        const val MISMATCH = -1

        fun adapter(ctx: Context): BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter

        fun paired(ctx: Context, address: String): BluetoothDevice? =
            adapter(ctx)?.bondedDevices?.firstOrNull { it.address.equals(address, true) }
    }
}
