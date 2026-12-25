package com.signalradar.app.gatt

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import com.signalradar.app.scan.GattReport
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One Bluetooth LE connection. Android allows a single GATT request at a time, so every request
 * waits its turn and then waits for the device's answer.
 */
@SuppressLint("MissingPermission")
class GattSession(private val ctx: Context, private val device: BluetoothDevice) {
    class Reply(val status: Int, val bytes: ByteArray? = null) {
        val ok get() = status == BluetoothGatt.GATT_SUCCESS
    }
    class Ended(message: String) : Exception(message)

    private var gatt: BluetoothGatt? = null
    private val turn = Mutex()
    private val connected = CompletableDeferred<Unit>()
    @Volatile private var ended: Ended? = null
    @Volatile private var pending: CompletableDeferred<Reply>? = null
    /** The device's own objects, in the order the report counts them. */
    private var places: List<BluetoothGattCharacteristic> = emptyList()

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected.complete(Unit)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val e = Ended(if (connected.isCompleted) "The device disconnected (code $status)." else "Couldn't connect (code $status). Check it's awake and close to you.")
                ended = e
                connected.completeExceptionally(e)
                pending?.completeExceptionally(e)
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { pending?.complete(Reply(status)) }
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(Reply(status, c.value))
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            pending?.complete(Reply(status, value))
        }
    }

    private suspend fun request(timeout: Long, start: (BluetoothGatt) -> Boolean): Reply = turn.withLock {
        ended?.let { throw it }
        val g = gatt ?: throw Ended("Not connected.")
        val reply = CompletableDeferred<Reply>()
        pending = reply
        try {
            if (!start(g)) throw Ended("Android refused the request.")
            withTimeout(timeout) { reply.await() }
        } finally {
            pending = null
        }
    }

    /** Connects and lists everything the device offers. */
    suspend fun open(): GattReport {
        gatt = device.connectGatt(ctx.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw Ended("Couldn't start a connection.")
        withTimeout(15_000L) { connected.await() }
        val found = request(15_000L) { it.discoverServices() }
        if (!found.ok) throw Ended("Couldn't list its services (code ${found.status}).")
        val services = gatt?.services.orEmpty()
        places = services.flatMap { it.characteristics }
        return GattReport.of(services.map { s -> s.uuid.toString() to s.characteristics.map { it.uuid.toString() to it.properties } })
    }

    @Suppress("DEPRECATION")
    suspend fun read(place: Int): Reply = request(5_000L) { it.readCharacteristic(places[place]) }

    fun close() {
        ended = ended ?: Ended("Closed.")
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    companion object {
        fun paired(ctx: Context, address: String): BluetoothDevice? =
            ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.firstOrNull { it.address.equals(address, true) }
    }
}
