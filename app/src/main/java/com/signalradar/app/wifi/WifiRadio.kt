package com.signalradar.app.wifi

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.signalradar.app.scan.Confidence
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.sdr.UsbPort
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The USB Wi-Fi adapter plugged into this phone: finds it, asks for permission, and listens from channel to channel.
 * It only listens, and only the start of each frame is looked at: who, how strong, what kind, and network names.
 */
object WifiRadio {
    enum class Link { MISSING, CANT, NEEDS_YES, READY, RUNNING }
    enum class Band(val label: String) { ALL("Everything"), LOW("2.4 GHz"), HIGH("5 GHz") }
    data class State(
        val link: Link = Link.MISSING, val name: String = "Wi-Fi adapter", val chip: String? = null,
        /** Something the user should know or do. */
        val note: String? = null, val channel: Int? = null, val starting: Boolean = false, val hasHigh: Boolean = true,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    val band = MutableStateFlow(Band.ALL)
    @Volatile var air = AirMap(); private set
    /** Goes up when there's something new to show, a few times a second at most. */
    val tick = MutableStateFlow(0L)
    /** Goes up when the app is opened by plugging the adapter in, so the screen can open itself. */
    val opened = MutableStateFlow(0)

    private lateinit var app: Context
    private val usb get() = app.getSystemService(UsbManager::class.java)
    private var device: UsbDevice? = null
    private var worker: Worker? = null
    private var paused = false
    private val alerted = HashSet<String>()

    private const val ASK = "com.signalradar.app.WIFI_ADAPTER_PERMISSION"
    const val KEY = "U:"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refresh()
            if (intent.action == ASK && _state.value.link == Link.NEEDS_YES) note("Android needs your OK before the app can use the adapter. Tap Allow and try again.")
        }
    }

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ASK).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    private fun known(d: UsbDevice) = WifiAdapters.look(d.vendorId, d.productId, listOfNotNull(d.manufacturerName, d.productName).joinToString(" "))
    fun isAdapter(d: UsbDevice) = known(d) != null

    /** Looks at what's plugged in now. */
    @Synchronized fun refresh() {
        val all = runCatching { usb?.deviceList?.values.orEmpty() }.getOrDefault(emptyList()).mapNotNull { d -> known(d)?.let { d to it } }
        val (found, info) = all.firstOrNull { it.second.works } ?: all.firstOrNull() ?: (null to null)
        val before = device
        device = found
        if (found == null || info == null) {
            if (before != null) { stopWorker(); paused = false }
            _state.update { State(note = if (before != null) "The adapter was unplugged." else it.note.takeIf { _ -> it.link == Link.MISSING }) }
            return
        }
        if (worker != null && before?.deviceName == found.deviceName) return
        if (before != null && before.deviceName != found.deviceName) stopWorker()
        val fresh = before?.deviceName != found.deviceName
        val name = found.productName?.let { cleanText(it, 40) } ?: "Wi-Fi adapter"
        val link = when { !info.works -> Link.CANT; usb.hasPermission(found) -> Link.READY; else -> Link.NEEDS_YES }
        _state.update { State(link, name, info.chip.takeIf { c -> c != "unknown" }, info.why ?: it.note.takeIf { _ -> !fresh }) }
    }

    fun openedByPlug() { refresh(); opened.update { it + 1 } }

    fun allow() {
        val d = device ?: return refresh()
        if (usb.hasPermission(d)) return refresh()
        // Android fills in the answer, so this one has to be changeable. It's addressed to this app only.
        usb.requestPermission(d, PendingIntent.getBroadcast(app, 1, Intent(ASK).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    @Synchronized fun start() {
        refresh()
        val d = device ?: return
        if (_state.value.link == Link.CANT) return
        if (!usb.hasPermission(d)) return allow()
        stopWorker()
        _state.update { it.copy(link = Link.RUNNING, note = null, channel = null, starting = true) }
        worker = Worker(d).also { it.start() }
    }

    @Synchronized fun stop() { paused = false; stopWorker(); refresh() }
    private fun stopWorker() { worker?.let { it.on = false; if (Thread.currentThread() !== it) it.join(4000) }; worker = null }

    /** The app went out of sight: let the adapter, the battery and the phone cool down. */
    @Synchronized fun pause() { if (worker != null) { stopWorker(); paused = true; refresh() } }
    @Synchronized fun resume() { refresh(); if (paused) { paused = false; start() } }

    /** Whose page is open. The adapter stays on that one's channel, so the reading there is live, and goes looking when it falls silent. */
    @Volatile private var following: Pair<String, Long>? = null
    fun follow(address: String?) { if (following?.first != address) following = address?.let { it to System.currentTimeMillis() } }
    private fun followed(now: Long): Int? = following?.let { (id, since) ->
        air.read {
            val u = users[id]; val n = nets[id] ?: u?.net?.let { nets[it] }
            n?.channel?.takeIf { now - maxOf(since, nets[id]?.last ?: 0, u?.last ?: 0) < 20_000 }
        }
    }

    fun clear() { air = AirMap(); ScanEngine.replaceSource(Source.ADAPTER, emptyList()); tick.value++ }
    private fun note(text: String?) = _state.update { it.copy(note = text) }

    private class Worker(private val device: UsbDevice) : Thread("Wi-Fi adapter") {
        @Volatile var on = true
        private var checkedHeat = 0L
        private var shown = 0L
        private var shared = 0L

        private fun checkHeat(now: Long) {
            if (now - checkedHeat < 5000) return
            checkedHeat = now
            if ((app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE)
                throw IOException("The phone is getting too hot, so I stopped. Let it cool down, then start again.")
        }

        override fun run() {
            var port: UsbPort? = null
            var radio: WifiAdapter? = null
            var problem: String? = null
            try {
                port = UsbPort.open(usb, device, UsbPort.Kind.WIFI)
                radio = WifiAdapters.driver(device.vendorId, device.productId, port, port.outPipes, port.fast) ?: throw IOException("The app can't use this adapter.")
                radio.open()
                val high = radio.channels.any { it > 14 }
                _state.update { it.copy(chip = radio.name, starting = false, hasHigh = high) }
                listen(radio, port)
            } catch (e: IOException) { problem = e.message } catch (e: SecurityException) { problem = "Android took back the permission. Tap Allow and try again."
            } catch (e: IllegalArgumentException) { problem = "The adapter was unplugged." } // Android's answer when the device has just gone
            finally { runCatching { radio?.close() }; runCatching { port?.close() } }
            if (on) { // ended by itself
                synchronized(WifiRadio) { if (worker === this) worker = null }
                refresh()
                if (_state.value.link != Link.MISSING) note(problem)
            }
        }

        private fun listen(radio: WifiAdapter, port: UsbPort) {
            val b = ByteArray(32768)
            val busy = HashMap<Int, Boolean>()
            var tuned = 0
            while (on) {
                val wanted = band.value
                val stayOn = followed(System.currentTimeMillis())?.takeIf { it in radio.channels }
                val plan = if (stayOn != null) listOf(stayOn) else radio.channels.filter { wanted == Band.ALL || (it > 14) == (wanted == Band.HIGH) }.ifEmpty { radio.channels }
                for (channel in plan) {
                    if (!on || band.value != wanted || followed(System.currentTimeMillis())?.let { it != channel && it in radio.channels } == true) break
                    if (tuned != channel) { radio.tune(channel); tuned = channel }
                    _state.update { it.copy(channel = channel) }
                    val from = System.currentTimeMillis()
                    // Every network calls out about ten times a second. Quiet channels get one chance per round, busy ones more time.
                    val stay = if (busy[channel] != false) 300 else 130
                    var heard = 0
                    while (on) {
                        val now = System.currentTimeMillis()
                        if (now - from > stay) break
                        checkHeat(now); show(now)
                        val n = port.read(b, 40)
                        val map = air
                        // Just after changing, what comes in may still be from the channel before.
                        radio.frames(b, n) { f ->
                            AirFrames.frame(f.data, f.from, f.size, f.rssi, null, channel.takeIf { now - from > 20 })?.let { heard++; map.add(it, now) }
                        }
                    }
                    busy[channel] = heard > 0
                }
            }
        }

        private fun show(now: Long) {
            if (now - shown > 400) { shown = now; tick.value++ }
            if (now - shared > if (following != null) 500 else 1500) { shared = now; share(now) }
        }
    }

    /** Puts everything in the app's own lists too, next to the Bluetooth and Wi-Fi devices. */
    private fun share(now: Long) {
        val rows = AirDevices.of(air, now, Source.ADAPTER, KEY, "A USB Wi-Fi adapter, listening only")
        ScanEngine.replaceSource(Source.ADAPTER, rows)
        rows.filter { it.hasThreat(Confidence.MEDIUM) && alerted.add(it.key) }.forEach(ScanEngine::alert)
    }
}
