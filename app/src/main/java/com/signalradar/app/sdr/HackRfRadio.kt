package com.signalradar.app.sdr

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
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Flag
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.scan.ThreatKind
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the HackRF is doing. */
sealed class Job {
    data class Look(val spans: List<Span>) : Job()
    data class Home(val hz: Long, val widthHz: Long) : Job()
    data class Listen(val place: Wait) : Job()
}

/** The HackRF One plugged into this phone: finds it, asks for permission and runs one job at a time. It only listens. */
object HackRfRadio {
    enum class Link { MISSING, NEEDS_YES, READY, RUNNING }
    data class State(
        val link: Link = Link.MISSING, val name: String = "HackRF One", val firmware: String? = null,
        /** Something the user should know or do. */
        val note: String? = null, val job: Job? = null, val spotAt: Long? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    val picture = MutableStateFlow<Picture?>(null)
    val signals = MutableStateFlow<List<Found>>(emptyList())
    val home = MutableStateFlow<HomeReading?>(null)
    val chirps = MutableStateFlow<List<Chirp>>(emptyList())
    val listened = MutableStateFlow(0.0)
    /** Goes up when the app is opened by plugging the HackRF in, so the screen can open itself. */
    val opened = MutableStateFlow(0)

    val sensitivity = MutableStateFlow(AutoGain.NORMAL)
    val booster = MutableStateFlow(false)
    val easy = MutableStateFlow(false)

    private lateinit var app: Context
    private val usb get() = app.getSystemService(UsbManager::class.java)
    private var device: UsbDevice? = null
    private var worker: Worker? = null
    private var paused: Job? = null
    private var spot: Spot? = null
    private var told = 0L
    private val alerted = HashSet<Long>()
    /** Outlives a single job, so signals are still there after walking towards one of them. */
    private val memory = SignalList()

    private const val ASK = "com.signalradar.app.HACKRF_PERMISSION"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ASK -> { refresh(); if (_state.value.link == Link.NEEDS_YES) note("Android needs your OK before the app can use the HackRF. Tap Allow and try again.") }
                else -> refresh()
            }
        }
    }

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        // Plugging in and out comes from Android itself, and the answer to the permission question from its own dialog.
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ASK).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    /** Looks at what's plugged in now. */
    @Synchronized fun refresh() {
        val all = runCatching { usb?.deviceList?.values.orEmpty() }.getOrDefault(emptyList())
        val found = all.firstOrNull { it.vendorId == HackRf.VENDOR && it.productId == HackRf.PRODUCT }
        val before = device
        device = found
        if (found == null) {
            if (before != null) { stopWorker(); paused = null }
            val hint = when {
                all.any { it.vendorId == HackRf.VENDOR && it.productId == 0x6018 } -> "A HackRF with a PortaPack is plugged in, but it's running its own menu. Pick HackRF in that menu first."
                all.any { it.vendorId == 0x1FC9 && it.productId == 0x000C } -> "A HackRF is plugged in, but it's in repair (DFU) mode. Press its RESET button."
                before != null -> "The HackRF was unplugged."
                else -> null
            }
            _state.update { State(note = hint ?: it.note.takeIf { _ -> it.link == Link.MISSING }, spotAt = it.spotAt) }
        } else if (worker == null || before?.deviceName != found.deviceName) {
            if (before != null && before.deviceName != found.deviceName) stopWorker()
            val yes = usb.hasPermission(found)
            _state.update { it.copy(link = if (yes) Link.READY else Link.NEEDS_YES, name = found.productName?.takeIf { n -> n.contains("HackRF") } ?: "HackRF One", job = null,
                note = if (before == null || before.deviceName != found.deviceName) null else it.note) }
        }
    }

    fun openedByPlug() { refresh(); opened.update { it + 1 } }

    fun allow() {
        val d = device ?: return refresh()
        if (usb.hasPermission(d)) return refresh()
        // Android fills in the answer, so this one has to be changeable. It's addressed to this app only.
        usb.requestPermission(d, PendingIntent.getBroadcast(app, 0, Intent(ASK).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    @Synchronized fun start(job: Job) {
        refresh()
        val d = device ?: return
        if (!usb.hasPermission(d)) return allow()
        stopWorker()
        if (job is Job.Look && (_state.value.job as? Job.Look)?.spans != job.spans) picture.value = null
        home.value = null
        if (job is Job.Listen) { chirps.value = emptyList(); listened.value = 0.0 }
        _state.update { it.copy(link = Link.RUNNING, job = job, note = null) }
        worker = Worker(d, job).also { it.start() }
    }

    @Synchronized fun stop() { paused = null; stopWorker(); refresh() }

    private fun stopWorker() { worker?.let { it.on = false; if (Thread.currentThread() !== it) it.join(3000) }; worker = null }

    /** Settings only take effect from a fresh start. */
    fun restart() { (_state.value.job)?.let { if (worker != null) start(it) } }

    /** The app went out of sight: let the HackRF, the battery and the phone cool down. */
    @Synchronized fun pause() { val j = _state.value.job; if (worker != null && j != null) { stopWorker(); paused = j; refresh() } }
    @Synchronized fun resume() { refresh(); paused?.let { paused = null; start(it) } }

    fun saveSpot() { worker?.engine?.saveSpot = true }
    fun forgetSpot() { spot = null; worker?.engine?.spot = null; signals.update { l -> l.map { it.copy(than = null) } }; _state.update { it.copy(spotAt = null) } }
    fun checkVideo(id: Int) { worker?.engine?.checkVideo = id }
    fun clear() { signals.value = emptyList(); memory.clearSoon = true; ScanEngine.replaceSource(Source.HACKRF, emptyList()) }
    private fun note(text: String?) = _state.update { it.copy(note = text) }

    private class Worker(private val device: UsbDevice, private val job: Job) : Thread("HackRF"), Results {
        @Volatile var on = true
        @Volatile var engine: Engine? = null
        private var checkedHeat = 0L

        private fun going(): Boolean {
            val now = System.nanoTime()
            if (on && now - checkedHeat > 5_000_000_000) {
                checkedHeat = now
                if ((app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE)
                    throw IOException("The phone is getting too hot, so I stopped. Let it cool down, then start again.")
            }
            return on
        }

        override fun run() {
            var radio: HackRf? = null
            var problem: String? = null
            try {
                val port = UsbPort.open(usb, device, UsbPort.Kind.HACKRF)
                radio = HackRf(port, port.apiVersion)
                radio.open()
                _state.update { it.copy(name = radio.board, firmware = radio.firmware) }
                val e = Engine(radio, this, memory, ::going); engine = e
                e.spot = spot
                val s = Settings(sensitivity.value, booster.value, easy.value)
                when (job) {
                    is Job.Look -> e.look(job.spans, s)
                    is Job.Home -> e.home(job.hz, job.widthHz, s)
                    is Job.Listen -> e.wait(job.place, s)
                }
            } catch (e: IOException) { problem = e.message } catch (e: SecurityException) { problem = "Android took back the permission. Tap Allow and try again."
            } catch (e: IllegalArgumentException) { problem = "The HackRF was unplugged." } // Android's answer when the device has just gone
            finally { runCatching { radio?.close() } }
            if (on) { // ended by itself
                synchronized(HackRfRadio) { if (worker === this) worker = null }
                refresh()
                if (_state.value.link != Link.MISSING) note(problem)
            }
        }

        override fun picture(p: Picture) { if (on) picture.value = p }
        override fun home(r: HomeReading) { if (on) home.value = r }
        override fun chirps(list: List<Chirp>, seconds: Double) { if (on) { chirps.value = list; listened.value = seconds } }
        override fun note(text: String?) { if (on) HackRfRadio.note(text) }
        override fun signals(list: List<Found>) {
            if (!on) return
            signals.value = list
            engine?.spot?.let { if (it !== HackRfRadio.spot) { HackRfRadio.spot = it; _state.update { s -> s.copy(spotAt = it.at) } } }
            val now = System.currentTimeMillis()
            if (now - told > 1000 || list.any { it.isVideo && it.hz / 10_000_000 !in alerted }) { told = now; share(list) }
        }
    }

    /** Puts the signals that deserve a look in the app's own lists, next to the Bluetooth and Wi-Fi devices. */
    private fun share(list: List<Found>) {
        val rows = list.mapNotNull { f -> Meaning.of(f).takeIf { it.interest > 0 }?.let { asDevice(f, it) } }
        ScanEngine.replaceSource(Source.HACKRF, rows)
        list.filter { it.isVideo && alerted.add(it.hz / 10_000_000) }.forEach { f -> rows.firstOrNull { it.key == KEY + f.id }?.let(ScanEngine::alert) }
    }

    const val KEY = "S:"
    internal fun asDevice(f: Found, m: Meaning) = Device(
        key = KEY + f.id, source = Source.HACKRF, address = "${f.place}, ${Bands.width(f.widthHz)} wide", name = m.title, vendor = null,
        category = if (f.steady) "On all the time" else "Comes and goes", rssi = null, smoothRssi = null, measuredPower = -40,
        firstSeen = f.firstSeen, lastSeen = f.lastSeen, seenCount = 1, randomizedAddress = false,
        details = listOf("Strength" to "%.0f dB over the background".format(java.util.Locale.US, f.over)),
        flags = when {
            f.isVideo -> listOf(Flag(ThreatKind.HIDDEN_CAMERA, Confidence.MEDIUM, m.text))
            m.interest == 2 -> listOf(Flag(ThreatKind.TRANSMITTER, Confidence.LOW, m.text))
            else -> emptyList()
        },
    )
}
