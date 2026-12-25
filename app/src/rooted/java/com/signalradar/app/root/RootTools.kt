package com.signalradar.app.root

import android.content.Context
import com.signalradar.app.scan.Classifier
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.scan.Vendors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

enum class Tool(val title: String) {
    SCAN("Faster Wi-Fi scanning"),
    BLUETOOTH("Bluetooth traffic"),
    PAIRS("Everything your phone has paired with"),
    LISTEN("Listen to Wi-Fi around you"),
    TRAFFIC("This phone's network traffic"),
    LINK("Your Wi-Fi link"),
    USB("Plugged-in radios"),
}

data class ToolState(val running: Boolean = false, val stopping: Boolean = false, val note: String? = null, val problem: String? = null, val since: Long = 0)

/** Everything the root tools have found, and the switches that run them. One copy of each tool runs at a time. */
object RootTools {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = HashMap<Tool, Root.Job>()
    private val _states = MutableStateFlow(Tool.entries.associateWith { ToolState() })
    val states: StateFlow<Map<Tool, ToolState>> = _states

    private fun change(t: Tool, how: (ToolState) -> ToolState) = synchronized(_states) { _states.value = _states.value + (t to how(_states.value.getValue(t))) }
    fun running(t: Tool) = _states.value.getValue(t).running
    val anyRunning get() = _states.value.values.any { it.running }

    /** Bumped when a tool's findings change, a few times a second at most. */
    val tick = MutableStateFlow(0L)
    @Volatile private var dirty = false
    init { scope.launch { while (true) { delay(400); if (dirty) { dirty = false; tick.value++ } } } }

    private fun begin(ctx: Context, t: Tool, job: List<String>, to: Root.Listener) {
        synchronized(jobs) {
            if (running(t)) return
            change(t) { ToolState(running = true, note = "Starting…", since = System.currentTimeMillis()) }
        }
        KeepRunning.update(ctx)
        val app = ctx.applicationContext
        scope.launch(Dispatchers.IO) {
            Undo.load(app)
            val started = Root.start(app, job, object : Root.Listener by to {
                override fun note(text: String) { change(t) { it.copy(note = text) }; to.note(text) }
                override fun fact(parts: List<String>) { if (_states.value.getValue(t).note == "Starting…") change(t) { it.copy(note = null) }; to.fact(parts); dirty = true }
                override fun packet(timeUs: Long, data: ByteArray) { to.packet(timeUs, data); dirty = true }
                override fun bytes(data: ByteArray) { to.bytes(data); dirty = true }
                override fun ended(problem: String?) {
                    synchronized(jobs) { jobs.remove(t) }
                    change(t) { it.copy(running = false, stopping = false, note = null, problem = problem) }
                    to.ended(problem); dirty = true
                    KeepRunning.update(app)
                }
            })
            if (started != null) synchronized(jobs) {
                if (running(t)) jobs[t] = started
                if (_states.value.getValue(t).stopping) started.stop() // stopped before it was up
            }
        }
    }

    fun stop(t: Tool) {
        if (!running(t)) return
        change(t) { it.copy(stopping = true, note = "Stopping and putting things back…") }
        synchronized(jobs) { jobs[t] }?.stop()
    }

    fun stopAll() = Tool.entries.forEach { stop(it) }

    fun tidyUp(ctx: Context) {
        val left = Undo.left.value.ifEmpty { return }
        Root.start(ctx, listOf("restore") + left, object : Root.Listener {
            private var done = false
            override fun fact(parts: List<String>) { if (parts[0] == "restored") done = true }
            override fun ended(problem: String?) { if (done) Undo.clear(ctx.applicationContext) }
        })
    }

    // ---- what this phone can do

    val facts = MutableStateFlow<List<List<String>>?>(null)
    val checking = MutableStateFlow(false)
    val checkProblem = MutableStateFlow<String?>(null)

    fun check(ctx: Context) {
        if (checking.value) return
        checking.value = true; checkProblem.value = null
        scope.launch(Dispatchers.IO) {
            val got = ArrayList<List<String>>()
            Root.start(ctx, listOf("check"), object : Root.Listener {
                override fun fact(parts: List<String>) { got += parts }
                override fun ended(problem: String?) { if (got.isNotEmpty()) facts.value = got.toList(); checkProblem.value = problem; checking.value = false }
            })
        }
    }

    // ---- faster scanning

    val scans = MutableStateFlow(0)
    fun startScan(ctx: Context, every: Int, background: Boolean) {
        scans.value = 0
        if (background) KeepRunning.background.value = true
        begin(ctx, Tool.SCAN, listOf("scan", every.toString(), if (background) "awake" else "short"), object : Root.Listener {
            override fun fact(parts: List<String>) { if (parts[0] == "scan") scans.value = parts.getOrNull(1)?.toIntOrNull() ?: 0 }
            override fun ended(problem: String?) {
                KeepRunning.background.value = false
                if (ScanEngine.background) ScanEngine.stop() // nobody is looking any more
            }
        })
    }

    // ---- Bluetooth traffic

    class Bluetooth(val file: File?) {
        val lines = ArrayDeque<BtLine>()
        var story: HciStory? = null
        var saved = 0L
        @Synchronized fun <T> read(block: Bluetooth.() -> T): T = block()
    }
    @Volatile var bluetooth = Bluetooth(null); private set

    fun startBluetooth(ctx: Context) {
        val names = ScanEngine.devicesFlow
        val file = File(ctx.cacheDir, "bluetooth.log")
        val b = Bluetooth(file); bluetooth = b
        val known = HashMap<String, HashMap<Int, String>>()
        fun fresh() = HciStory(nameOf = { a -> names.value.firstOrNull { it.address == a && it.name != null }?.displayName ?: pairedName(ctx, a) }, known = known)
        var reader = HciReader()
        b.story = fresh()
        val save = try { FileOutputStream(file).also { it.write(HciReader.HEADER) } } catch (_: java.io.IOException) { null }
        begin(ctx, Tool.BLUETOOTH, listOf("bluetooth"), object : Root.Listener {
            override fun fact(parts: List<String>) { if (parts[0] == "item" && parts.size == 4) known.getOrPut(parts[1]) { HashMap() }[parts[2].toIntOrNull() ?: return] = parts[3] }
            override fun bytes(data: ByteArray) {
                if (data.isEmpty()) { reader = HciReader(); b.read { story = fresh() }; return }
                for (p in reader.feed(data)) {
                    val lines = b.read { story!!.read(p) }
                    b.read { for (l in lines) { this.lines.addLast(l); if (this.lines.size > 3000) this.lines.removeFirst() } }
                    // Saved with every pairing key blanked. Stops growing at 60 MB.
                    if (b.saved < 60_000_000) HciReader.record(HciPacket(p.timeMs, p.received, HciPrivacy.blank(p.data))).let { r ->
                        try { save?.write(r); b.saved += r.size } catch (_: java.io.IOException) { b.saved = Long.MAX_VALUE }
                    }
                }
            }
            override fun ended(problem: String?) { try { save?.close() } catch (_: java.io.IOException) {} }
        })
    }

    private fun pairedName(ctx: Context, address: String): String? = runCatching {
        com.signalradar.app.gatt.GattSession.adapter(ctx)?.bondedDevices.orEmpty().firstOrNull { it.address == address }?.let { it.alias ?: it.name }
    }.getOrNull()

    // ---- pairings

    val pairs = MutableStateFlow<List<PairedInfo>?>(null)
    fun loadPairs(ctx: Context) {
        val rows = ArrayList<Triple<String, String, String>>()
        begin(ctx, Tool.PAIRS, listOf("pairs"), object : Root.Listener {
            override fun fact(parts: List<String>) { if (parts.size >= 3) rows += Triple(parts[0], parts[1], parts[2]) }
            override fun ended(problem: String?) { if (problem == null) pairs.value = PairedInfo.gather(rows) }
        })
    }

    // ---- listening to the air

    @Volatile var air = AirMap(); private set
    val channel = MutableStateFlow<String?>(null)

    fun startListening(ctx: Context, inside: Boolean, stay: Int, plan: String) {
        val map = AirMap(); air = map; channel.value = null
        begin(ctx, Tool.LISTEN, listOf("listen", if (inside) "inside" else "extra", stay.toString(), plan), object : Root.Listener {
            private var shown = 0L
            override fun fact(parts: List<String>) { if (parts[0] == "channel") channel.value = parts.getOrNull(1) }
            override fun packet(timeUs: Long, data: ByteArray) {
                AirFrames.parse(data)?.let { map.add(it, timeUs / 1000) }
                val now = System.currentTimeMillis()
                if (now - shown > 1500) { shown = now; ScanEngine.replaceSource(Source.MONITOR, devices(map, now)) }
            }
            override fun ended(problem: String?) { channel.value = null }
        })
    }

    fun clearAir() { air = AirMap(); ScanEngine.replaceSource(Source.MONITOR, emptyList()); tick.value++ }

    /** The same kind of entries the rest of the app uses, so they show on the radar and in the lists. */
    fun devices(map: AirMap, now: Long): List<Device> = map.read {
        val fresh = { last: Long -> now - last < 180_000 }
        nets.values.filter { fresh(it.last) }.map { n ->
            val vendor = Vendors.ouiVendor(n.id)
            Device(
                key = "M:${n.id}", source = Source.MONITOR, address = n.id, name = n.name, vendor = vendor, category = "Access point",
                rssi = n.rssi?.toInt(), smoothRssi = n.rssi, measuredPower = if ((n.channel ?: 1) > 14) -41 else -35,
                firstSeen = n.first, lastSeen = n.last, seenCount = n.frames, randomizedAddress = Vendors.isLocallyAdministered(n.id),
                details = listOfNotNull(
                    "Address" to n.id, vendor?.let { "Maker" to it }, "Network" to (n.name ?: "Hidden"), n.channel?.let { "Channel" to "$it" },
                    n.locked?.let { "Password" to if (it) "Yes" else "No, it's open" }, "Gadgets seen using it" to "${n.users.size}", "Heard by" to "This phone, listening passively",
                ),
                flags = Classifier.merge(Classifier.textFlags(n.name), Classifier.vendorFlags(vendor), Classifier.macFlags(n.id)),
            )
        } + users.values.filter { fresh(it.last) }.map { u ->
            val hidden = Vendors.isLocallyAdministered(u.id)
            val vendor = if (hidden) null else Vendors.ouiVendor(u.id)
            val net = u.net?.let { nets[it] }
            Device(
                key = "M:${u.id}", source = Source.MONITOR, address = u.id, name = null, vendor = vendor, category = "Wi-Fi gadget",
                rssi = u.rssi?.toInt(), smoothRssi = u.rssi, measuredPower = -45,
                firstSeen = u.first, lastSeen = u.last, seenCount = u.frames, randomizedAddress = hidden,
                details = listOfNotNull(
                    "Address" to u.id + if (hidden) "  (made up by the gadget for privacy)" else "", vendor?.let { "Maker" to it },
                    u.net?.let { "Using network" to (net?.name ?: it) }, u.asks.takeIf { it.isNotEmpty() }?.let { "Looking for" to it.joinToString(", ") },
                    "Heard by" to "This phone, listening passively",
                ),
                flags = Classifier.merge(Classifier.vendorFlags(vendor), if (hidden) emptyList() else Classifier.macFlags(u.id)),
            )
        }
    }

    // ---- network traffic

    @Volatile var traffic = NetTraffic(); private set
    var trafficFile: File? = null; private set

    fun startTraffic(ctx: Context, mobile: Boolean, keepFile: Boolean) {
        val mine = java.util.Collections.synchronizedSet(HashSet<String>())
        val t = NetTraffic { mine }; traffic = t; trafficFile = null
        var ethernet = !mobile
        var save: FileOutputStream? = null
        var size = 0L; var looked = 0L
        begin(ctx, Tool.TRAFFIC, listOf("traffic", if (mobile) "mobile" else "wifi"), object : Root.Listener {
            private fun addresses() {
                looked = System.currentTimeMillis()
                runCatching { java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress?.substringBefore('%') } }.getOrNull()?.let { mine.addAll(it) }
            }
            override fun fact(parts: List<String>) {
                when (parts[0]) {
                    "on" -> {
                        ethernet = parts.getOrNull(2) == "ethernet"; addresses()
                        if (keepFile) runCatching { File(ctx.cacheDir, "traffic.pcap").let { f -> save = FileOutputStream(f).also { it.write(NetTraffic.pcapHeader(ethernet)) }; trafficFile = f } }
                    }
                    "owners" -> t.owners = parts.getOrNull(1).orEmpty().split(';').mapNotNull { e -> e.substringAfter('=', "").toIntOrNull()?.let { e.substringBefore('=') to it } }.toMap()
                }
            }
            override fun packet(timeUs: Long, data: ByteArray) {
                val now = timeUs / 1000
                if (now - looked > 10_000) addresses()
                t.add(data, ethernet, now)
                if (size < 60_000_000) save?.let { s -> runCatching { NetTraffic.pcapRecord(timeUs, data).let { s.write(it); size += it.size } } }
            }
            override fun ended(problem: String?) { runCatching { save?.close() } }
        })
    }

    // ---- Wi-Fi link

    data class Link(val own: Map<String, String> = emptyMap(), val air: List<List<String>> = emptyList())
    val link = MutableStateFlow(Link())
    val signals = MutableStateFlow<List<Int>>(emptyList())
    fun startLink(ctx: Context) {
        signals.value = emptyList()
        begin(ctx, Tool.LINK, listOf("link"), object : Root.Listener {
            override fun fact(parts: List<String>) {
                val body = parts.getOrNull(1).orEmpty()
                if (parts[0] == "link") {
                    val own = body.split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
                    link.value = link.value.copy(own = own)
                    own["signal"]?.toIntOrNull()?.let { signals.value = (signals.value + it).takeLast(90) }
                } else if (parts[0] == "air") link.value = link.value.copy(air = body.split(';').map { it.split(',') }.filter { it.size == 4 })
            }
            override fun ended(problem: String?) {}
        })
    }

    // ---- plugged-in radios

    val usb = MutableStateFlow<List<UsbRadio>>(emptyList())
    fun startUsb(ctx: Context) {
        var seen = ArrayList<UsbRadio>()
        begin(ctx, Tool.USB, listOf("usb"), object : Root.Listener {
            override fun fact(parts: List<String>) {
                if (parts[0] == "usb end") { usb.value = seen; seen = ArrayList() }
                else if (parts.size >= 7) seen += UsbRadio(parts[1], parts[2], parts[3], parts[4], parts[5], parts[6])
            }
            override fun ended(problem: String?) { usb.value = emptyList() }
        })
    }
}

/** Something on the USB port, and whether this phone can do anything with it. */
data class UsbRadio(val vendor: String, val product: String, val maker: String, val name: String, val drivers: String, val ports: String) {
    val title get() = KNOWN["$vendor:$product"] ?: name.ifBlank { null } ?: CHIP_MAKERS[vendor]?.let { "$it device" } ?: "USB device"

    fun verdict(): String = when {
        ports.isNotBlank() -> "Working as a serial port ($ports). ESP32 boards and most sniffer sticks talk this way."
        drivers.split(',').any { it in WIFI_DRIVERS } -> "Working as a Wi-Fi adapter. It can listen without touching the phone's own Wi-Fi."
        "btusb" in drivers -> "Working as a second Bluetooth radio."
        vendor in listOf("0bda", "148f", "0e8d", "0cf3", "2357", "0b05", "7392") && !name.contains("hub", true) && !name.contains("card", true) ->
            "Your phone's kernel has no driver for this. If it's a Wi-Fi adapter, it needs a kernel made for one."
        drivers.isBlank() || drivers == "usb" -> "Plugged in, but nothing on the phone is using it."
        else -> "In use by the phone."
    }

    companion object {
        private val WIFI_DRIVERS = setOf("ath9k_htc", "carl9170", "mt7601u", "mt76x0u", "mt76x2u", "mt7921u", "rt2800usb", "rtl8187", "rtl8192cu", "rtl8xxxu", "rtl88xxau", "rtl88XXau", "rtl88x2bu", "r8188eu", "zd1211rw")
        private val KNOWN = mapOf(
            "10c4:ea60" to "ESP32 or other board (CP210x)", "1a86:7523" to "ESP32 or other board (CH340)", "1a86:55d4" to "ESP32 or other board (CH9102)",
            "303a:1001" to "ESP32 (built-in USB)", "0403:6001" to "Serial adapter (FTDI)", "0403:6015" to "Serial adapter (FTDI)",
            "1915:522a" to "nRF Sniffer for Bluetooth LE", "1915:521f" to "nRF52840 stick", "1d50:6002" to "Ubertooth One", "1d50:6089" to "HackRF One",
            "0bda:2838" to "RTL-SDR receiver", "0bda:2832" to "RTL-SDR receiver", "0bda:8812" to "Wi-Fi adapter (RTL8812AU)", "0bda:b812" to "Wi-Fi adapter (RTL8812BU)",
            "0cf3:9271" to "Wi-Fi adapter (AR9271)", "0e8d:7612" to "Wi-Fi adapter (MT7612U)", "0e8d:7961" to "Wi-Fi adapter (MT7921U)", "148f:5370" to "Wi-Fi adapter (RT5370)",
            "0483:5740" to "Flipper Zero or STM32 board", "0a12:0001" to "Bluetooth adapter (CSR)",
        )
        private val CHIP_MAKERS = mapOf("10c4" to "Silicon Labs", "1a86" to "WCH", "303a" to "Espressif", "0403" to "FTDI", "1915" to "Nordic", "0bda" to "Realtek", "148f" to "Ralink", "0e8d" to "MediaTek", "0cf3" to "Qualcomm Atheros", "18d1" to "Google")
    }
}
