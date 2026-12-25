package com.signalradar.app.gatt

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.*
import android.content.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.signalradar.app.scan.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class LogLine(val at: Long, val text: String)

data class Link(
    val phase: Phase = Phase.IDLE,
    val problem: String? = null,
    val doing: String? = null,
    val report: GattReport? = null,
    val messageSize: Int = 23,
    val sendPhy: Int? = null,
    val receivePhy: Int? = null,
    val signal: Int? = null,
    val pace: Int = BluetoothGatt.CONNECTION_PRIORITY_BALANCED,
    val pairing: Int = BluetoothDevice.BOND_NONE,
    /** Items sending live updates, with how many arrived. */
    val live: Map<Int, Int> = emptyMap(),
    val listChanged: Boolean = false,
) {
    enum class Phase { IDLE, CONNECTING, READY, CLOSED }
}

/** Keeps the explorer's connection while the screen turns or a file picker is open. */
@SuppressLint("MissingPermission")
class GattModel(private val app: Application) : AndroidViewModel(app) {
    private val state = MutableStateFlow(Link())
    val link: StateFlow<Link> = state
    private val lines = MutableStateFlow<List<LogLine>>(emptyList())
    val log: StateFlow<List<LogLine>> = lines

    private var session: GattSession? = null
    private var device: BluetoothDevice? = null
    private var address = ""
    private var work: Job? = null
    private var signalJob: Job? = null
    private var idleJob: Job? = null

    private val pairReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (address.isEmpty()) return
            refreshPairing()
        }
    }

    init {
        ContextCompat.registerReceiver(app, pairReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    }

    private fun note(text: String) {
        lines.update { (it + LogLine(System.currentTimeMillis(), text)).takeLast(2000) }
    }

    fun clearLog() { lines.value = emptyList() }

    private fun refreshPairing() {
        val now = runCatching { device?.bondState }.getOrNull() ?: BluetoothDevice.BOND_NONE
        if (now != state.value.pairing) note(when (now) {
            BluetoothDevice.BOND_BONDED -> "Paired"
            BluetoothDevice.BOND_BONDING -> "Pairing…"
            else -> "Not paired"
        })
        state.update { it.copy(pairing = now) }
    }

    private fun words(e: Exception): String = when (e) {
        is TimeoutCancellationException -> "No answer in time."
        is SecurityException -> "Android blocked this. It may need the Nearby devices permission, or Android keeps this item private."
        else -> e.message ?: "Something went wrong."
    }

    /** Runs one piece of work at a time and reports problems in plain words. */
    private fun run(what: String, block: suspend (GattSession) -> Unit) {
        val s = session ?: return
        if (work?.isActive == true) return
        work = viewModelScope.launch {
            state.update { it.copy(doing = what, problem = null) }
            try {
                block(s)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                note("$what: ${words(e)}")
                state.update { it.copy(problem = words(e)) }
                // After a missed answer Android can't tell late replies apart, so start over cleanly.
                if (e is TimeoutCancellationException) down("The device stopped answering. Reconnect to go on.")
            } finally {
                state.update { it.copy(doing = null) }
            }
        }
    }

    private fun name(place: Int): String = state.value.report?.items?.getOrNull(place)?.let { title(it) } ?: "item"

    fun title(item: GattItem): String = GattNotes.all.value[item.uuid] ?: item.info.takeIf { it.origin != GattOrigin.PRIVATE }?.name ?: item.label ?: item.info.name

    private fun shown(item: GattItem?): String {
        val b = item?.bytes ?: return "nothing"
        if (item.info.personal) return "(hidden, it identifies the device)"
        val value = item.value ?: GattValues.guesses(b).firstOrNull()?.let { "maybe ${it.second}" }
        return listOfNotNull(value, "[${GattValues.hex(b)}]").joinToString(" ")
    }

    fun connect(address: String) {
        if (this.address == address && state.value.phase in listOf(Link.Phase.CONNECTING, Link.Phase.READY)) return
        close()
        this.address = address
        lines.value = emptyList()
        val d = runCatching { GattSession.paired(app, address) ?: ScanEngine.bluetoothDevice(address) }.getOrNull()
        device = d
        if (d == null) {
            state.value = Link(Link.Phase.CLOSED, problem = "Android can't find this device right now. Bring it closer and try again.")
            return
        }
        state.value = Link(Link.Phase.CONNECTING, doing = "Connecting…", pairing = runCatching { d.bondState }.getOrDefault(BluetoothDevice.BOND_NONE))
        note("Connecting")
        work = viewModelScope.launch {
            withContext(Dispatchers.IO) { Vendors.load(app) }
            val s = GattSession(app, d) { e -> viewModelScope.launch { event(e) } }
            session = s
            try {
                val report = s.open()
                note("Connected. ${report.sections.size} services, ${report.itemCount} items")
                state.update { it.copy(phase = Link.Phase.READY, report = report) }
                runCatching { s.phy() }.getOrNull()?.takeIf { it.ok }?.let { r -> state.update { it.copy(sendPhy = r.a, receivePhy = r.b) } }
                state.update { it.copy(doing = null) }
                watchSignal(s)
            } catch (e: Exception) {
                s.close()
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val why = if (e is TimeoutCancellationException) "Couldn't connect in time. Check it's awake and close to you." else words(e)
                note(why)
                state.value = Link(Link.Phase.CLOSED, problem = why, pairing = state.value.pairing)
            }
        }
    }

    /** Ends the connection but keeps what was read on screen. */
    fun disconnect() { work?.cancel(); down("Disconnected.") }

    private fun watchSignal(s: GattSession) {
        signalJob?.cancel()
        signalJob = viewModelScope.launch {
            while (isActive) {
                try {
                    val r = s.rssi()
                    if (r.ok) state.update { it.copy(signal = r.a) }
                } catch (e: CancellationException) {
                    if (e !is TimeoutCancellationException) throw e
                } catch (_: GattSession.Refused) {
                } catch (_: Exception) {
                    break
                }
                delay(2_000)
            }
        }
    }

    private fun event(e: LinkEvent) {
        when (e) {
            is LinkEvent.Changed -> {
                state.update { l ->
                    l.copy(report = l.report?.with(e.place, e.bytes, null), live = if (e.place in l.live) l.live + (e.place to l.live.getValue(e.place) + 1) else l.live)
                }
                note("Update from ${name(e.place)}: ${shown(state.value.report?.items?.getOrNull(e.place))}")
            }
            is LinkEvent.Mtu -> { state.update { it.copy(messageSize = e.size) }; note("Message size is now ${e.size} bytes") }
            is LinkEvent.Phy -> { state.update { it.copy(sendPhy = e.send, receivePhy = e.receive) }; note("Radio mode: ${phyName(e.send)}") }
            LinkEvent.ServicesChanged -> { state.update { it.copy(listChanged = true) }; note("The device changed its list of services") }
            is LinkEvent.Down -> down(e.reason)
        }
    }

    private fun down(why: String) {
        note(why)
        signalJob?.cancel()
        session?.close()
        session = null
        state.update { it.copy(phase = Link.Phase.CLOSED, problem = why, live = emptyMap(), signal = null, doing = null) }
    }

    /** Reads one item and the notes attached to it. */
    fun read(place: Int) = run("Reading ${name(place)}") { s -> readInto(s, place); note("Read ${name(place)}: ${shown(state.value.report?.items?.getOrNull(place))}") }

    fun readEverything() = run("Reading everything") { s ->
        val items = state.value.report?.items.orEmpty()
        items.forEachIndexed { i, item ->
            state.update { it.copy(doing = "Reading ${i + 1} of ${items.size}: ${title(item)}") }
            readInto(s, item.place)
        }
        note("Read everything the device allows")
        state.value.report?.let { ScanEngine.learn(address, it.learned()) }
    }

    private suspend fun readInto(s: GattSession, place: Int) {
        val item = state.value.report?.items?.getOrNull(place) ?: return
        item.notes.indices.forEach { i ->
            val (bytes, why) = answer { s.readNote(place, i) }
            state.update { it.copy(report = it.report?.withNote(place, i, bytes, why)) }
        }
        if (item.bits and BluetoothGattCharacteristic.PROPERTY_READ == 0) return
        val (bytes, why) = answer { s.read(place) }
        state.update { it.copy(report = it.report?.with(place, bytes, why)) }
    }

    /** The bytes, or why there are none. Lost connections and missed answers still stop the work. */
    private suspend fun answer(ask: suspend () -> GattSession.Reply): Pair<ByteArray?, String?> = try {
        val r = ask()
        if (r.ok) (r.bytes ?: ByteArray(0)) to null else null to GattReport.problem(r.status)
    } catch (_: SecurityException) {
        null to "Android keeps this one private"
    } catch (_: GattSession.Refused) {
        null to "Android can't read this one"
    }

    fun watch(place: Int, on: Boolean) = run(if (on) "Starting live updates" else "Stopping live updates") { s ->
        val r = s.watch(place, on)
        if (r.ok) {
            state.update { it.copy(live = if (on) it.live + (place to 0) else it.live - place) }
            note("Live updates ${if (on) "on" else "off"} for ${name(place)}")
        } else throw GattSession.Ended(GattReport.problem(r.status))
    }

    enum class Send(val label: String, val type: Int) {
        CONFIRMED("Wait for a reply", BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT),
        QUICK("Don't wait", BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE),
        SIGNED("Signed", BluetoothGattCharacteristic.WRITE_TYPE_SIGNED),
        CHECKED("Double-check first", BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT),
    }

    fun ways(item: GattItem): List<Send> = listOfNotNull(
        Send.CONFIRMED.takeIf { item.bits and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 },
        Send.QUICK.takeIf { item.bits and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 },
        Send.SIGNED.takeIf { item.bits and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0 },
        Send.CHECKED.takeIf { item.bits and BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS != 0 && item.bits and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 },
    )

    /** Only ever called from the confirm button in the app. */
    fun send(place: Int, value: ByteArray, how: Send) = run("Sending to ${name(place)}") { s ->
        note("Sending [${GattValues.hex(value)}] to ${name(place)}")
        val r = if (how == Send.CHECKED) s.writeChecked(place, value) else s.write(place, value, how.type)
        when {
            r.ok -> note(if (how == Send.QUICK) "Sent. The device doesn't confirm this kind" else "The device accepted it")
            r.status == GattSession.MISMATCH -> throw Exception("What arrived didn't match, so the device was told to ignore it.")
            else -> throw Exception(GattReport.problem(r.status))
        }
        val item = state.value.report?.items?.getOrNull(place)
        if (item != null && item.bits and BluetoothGattCharacteristic.PROPERTY_READ != 0) readInto(s, place)
    }

    /** Only ever called from the confirm button in the app. */
    fun sendNote(place: Int, index: Int, value: ByteArray) = run("Sending to a note on ${name(place)}") { s ->
        note("Sending [${GattValues.hex(value)}] to a note on ${name(place)}")
        val r = s.writeNote(place, index, value)
        if (!r.ok) throw Exception(GattReport.problem(r.status))
        note("The device accepted it")
        val (bytes, why) = answer { s.readNote(place, index) }
        state.update { it.copy(report = it.report?.withNote(place, index, bytes, why)) }
    }

    fun refreshList() = run("Asking for its list again") { s ->
        val r = s.services()
        state.update { it.copy(report = r, live = emptyMap(), listChanged = false) }
        note("${r.sections.size} services, ${r.itemCount} items")
    }

    fun largerMessages() = run("Asking for larger messages") { s ->
        val r = s.mtu(517)
        if (!r.ok) throw Exception(GattReport.problem(r.status))
    }

    fun radioMode(mask: Int) = run("Changing the radio mode") { s ->
        val r = s.setPhy(mask)
        if (!r.ok) throw Exception("The device didn't accept that radio mode.")
        s.phy().takeIf { it.ok }?.let { p -> state.update { it.copy(sendPhy = p.a, receivePhy = p.b) } }
    }

    fun pace(level: Int) {
        if (session?.priority(level) == true) {
            state.update { it.copy(pace = level) }
            note("Asked for ${paceName(level).lowercase()}")
        }
    }

    fun pair() {
        val started = runCatching { device?.createBond() }.getOrNull() == true
        note(if (started) "Asked to pair" else "Android couldn't start pairing")
        refreshPairing()
    }

    /** Leaving the app for a moment, like picking a place to save, keeps the connection for two minutes. */
    fun background(away: Boolean) {
        idleJob?.cancel()
        if (away && session != null) idleJob = viewModelScope.launch {
            delay(120_000)
            down("Disconnected after two minutes in the background.")
        }
    }

    fun logText(name: String): String {
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        return "Signal Radar GATT log for $name\n" + lines.value.joinToString("\n") { time.format(java.util.Date(it.at)) + "  " + it.text } + "\n"
    }

    fun close() {
        work?.cancel(); signalJob?.cancel(); idleJob?.cancel()
        session?.close()
        session = null
        address = ""
        state.value = Link()
    }

    override fun onCleared() {
        close()
        runCatching { app.unregisterReceiver(pairReceiver) }
    }

    companion object {
        fun phyName(p: Int?) = when (p) {
            BluetoothDevice.PHY_LE_1M -> "Standard"
            BluetoothDevice.PHY_LE_2M -> "Fast"
            BluetoothDevice.PHY_LE_CODED -> "Long range"
            else -> "Unknown"
        }
        fun paceName(p: Int) = when (p) {
            BluetoothGatt.CONNECTION_PRIORITY_HIGH -> "Fastest updates"
            BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER -> "Battery saving"
            else -> "Balanced"
        }
    }
}
