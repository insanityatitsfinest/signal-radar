package com.signalradar.app.root

import com.signalradar.app.wifi.cleanText
import android.system.Os
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The only part of Signal Radar that runs as root. The app starts it for one job at a time and it understands
 * nothing but the fixed jobs below, with numbers and fixed words as options. No name, address or text heard from
 * a device ever reaches it.
 *
 * It lives as long as the app holds its input open. When the tool stops, or the app closes or crashes, the input
 * ends and the helper puts back whatever it changed.
 *
 * Output is a row of messages: one byte for the kind, four for the size, then the contents.
 */
object RootHelper {
    const val HELLO = 'H'; const val FACT = 'F'; const val PACKET = 'P'; const val BYTES = 'B'; const val NOTE = 'N'; const val FAILED = 'E'; const val KEEP = 'K'; const val DONE = 'D'

    private val out = DataOutputStream(java.io.BufferedOutputStream(System.out, 1 shl 16))
    @Volatile private var over = false

    private fun send(kind: Char, body: ByteArray) = synchronized(out) {
        try { out.writeByte(kind.code); out.writeInt(body.size); out.write(body); out.flush() } catch (_: IOException) { over = true }
    }
    private fun fact(vararg parts: Any?) = send(FACT, parts.joinToString("\t") { it.toString().replace('\t', ' ').replace('\n', ' ') }.toByteArray())
    private fun note(s: String) = send(NOTE, s.toByteArray())
    /** What to put back, remembered by the app in case this process is cut off. */
    private fun keep(what: String, value: String) = send(KEEP, "$what=$value".toByteArray())
    private fun packet(b: ByteArray, size: Int) {
        val us = System.currentTimeMillis() * 1000
        send(PACKET, java.nio.ByteBuffer.allocate(8 + size).putLong(us).put(b, 0, size).array())
    }

    @JvmStatic fun main(args: Array<String>) {
        thread(isDaemon = true) {
            try { while (System.`in`.read() >= 0) { /* nothing is ever sent */ } } catch (_: IOException) {}
            over = true
        }
        send(HELLO, "${Os.getuid()}".toByteArray())
        try {
            when (args.firstOrNull()) {
                "check" -> check()
                "scan" -> scan(number(args, 1, 5, 60), args.getOrNull(2) == "awake")
                "bluetooth" -> bluetooth()
                "pairs" -> pairs()
                "link" -> link()
                "traffic" -> traffic(args.getOrNull(1) == "mobile")
                "listen" -> listen(args.getOrNull(1) == "inside", number(args, 2, 3, 30), args.getOrNull(3) ?: "six")
                "usb" -> usb()
                "restore" -> restore(args.drop(1))
                else -> send(FAILED, "Unknown job".toByteArray())
            }
        } catch (e: Throwable) {
            send(FAILED, (e.message ?: e.javaClass.simpleName).toByteArray())
        }
        send(DONE, ByteArray(0))
        System.exit(0)
    }

    private fun number(args: Array<String>, i: Int, min: Int, max: Int) = (args.getOrNull(i)?.toIntOrNull() ?: min).coerceIn(min, max)

    // ---------------------------------------------------------------- small tools

    /** Runs a fixed system command and gives back what it printed. */
    private fun run(vararg command: String, seconds: Long = 15): String {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        p.outputStream.close()
        val sb = StringBuilder()
        val reader = thread(isDaemon = true) { try { p.inputStream.bufferedReader().forEachLine { if (sb.length < 200_000) sb.append(it).append('\n') } } catch (_: IOException) {} }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) p.destroyForcibly()
        reader.join(1000)
        return sb.toString().trim()
    }
    private fun attempt(vararg command: String): String = try { run(*command) } catch (_: Exception) { "" }
    private fun read(path: String): String? = try { File(path).readText().trim() } catch (_: Exception) { null }
    private fun prop(name: String) = attempt("getprop", name)
    private fun setting(name: String) = attempt("settings", "get", "global", name)

    /** Sleeps in short steps so a stop is noticed straight away. */
    private fun rest(ms: Long): Boolean {
        val until = System.nanoTime() + ms * 1_000_000
        while (!over && System.nanoTime() < until) Thread.sleep(minOf(200, ms))
        return !over
    }
    private fun waitFor(ms: Long, test: () -> Boolean): Boolean {
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) { if (test()) return true; Thread.sleep(250) }
        return test()
    }

    // ---------------------------------------------------------------- what this phone can do

    private const val MODE = "/sys/module/wlan/parameters/con_mode"

    private fun check() {
        fact("android", android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT)
        fact("model", android.os.Build.MODEL, android.os.Build.DEVICE)
        fact("chip", prop("ro.board.platform"))
        fact("kernel", Os.uname().release)
        fact("kernel built", Os.uname().version)
        fact("selinux", attempt("getenforce"))
        fact("context", read("/proc/self/attr/current")?.trimEnd('\u0000') ?: "")
        fact("wifi mode switch", if (File(MODE).exists()) read(MODE) ?: "locked" else "missing")
        if (File(MODE).exists()) fact("wifi listening code", listeningCode())
        val config = try { java.util.zip.GZIPInputStream(FileInputStream("/proc/config.gz")).bufferedReader().readLines() } catch (_: Exception) { null }
        if (config == null) fact("kernel options", "hidden")
        else for (o in listOf("MAC80211", "USB_ACM", "USB_SERIAL_CP210X", "USB_SERIAL_CH341", "USB_SERIAL_FTDI_SIO", "BT_HCIBTUSB")) {
            fact("option", o, if (config.any { it == "CONFIG_$o=y" || it == "CONFIG_$o=m" }) "yes" else "no")
        }
        try {
            WifiDriver().use { d ->
                val able = d.listeners()
                for (p in d.ports()) fact("wifi", p.name, driverOf(p.name), if (p.radio in able) "can listen" else "", p.radio)
            }
        } catch (e: Exception) { fact("wifi problem", e.message) }
        fact("bluetooth log", prop("persist.bluetooth.btsnooplogmode").ifEmpty { "off" })
        fact("pairing file", if (PAIR_FILES.any { File(it).canRead() }) "yes" else "no")
    }

    /** The switch is there even in drivers built without listening. The kernel's list of its own functions tells them apart. */
    private fun listeningCode(): String = try {
        var driver = false; var able = false
        File("/proc/kallsyms").useLines { l -> for (row in l) if ("wlan_hdd_" in row) { driver = true; if ("set_mon_ch" in row) { able = true; break } } }
        if (able) "yes" else if (driver) "no" else "unknown"
    } catch (_: IOException) { "unknown" }

    private fun driverOf(port: String): String = try { File("/sys/class/net/$port/device/driver").canonicalFile.name } catch (_: Exception) { "" }.let { if (it == "driver") "" else it }

    // ---------------------------------------------------------------- faster Wi-Fi scanning

    /** Android limits how often apps may scan. A scan asked for by root isn't an app's scan, so no setting has to change. */
    private fun scan(every: Int, awake: Boolean) {
        var listed = false
        try {
            if (awake && "," + PACKAGE + "," !in attempt("cmd", "deviceidle", "whitelist")) {
                keep("doze", "added"); listed = true
                attempt("cmd", "deviceidle", "whitelist", "+$PACKAGE")
            }
            var n = 0
            do {
                val said = run("cmd", "wifi", "start-scan")
                if ("xception" in said || "nknown command" in said) { send(FAILED, "This Android version doesn't take scan requests from root.".toByteArray()); return }
                fact("scan", ++n)
            } while (rest(every * 1000L))
        } finally {
            if (listed) { attempt("cmd", "deviceidle", "whitelist", "-$PACKAGE"); keep("doze", "") }
        }
    }

    // ---------------------------------------------------------------- Bluetooth log

    private const val LOG_MODE = "persist.bluetooth.btsnooplogmode"
    private val LOG_PLACES by lazy {
        // A ROM can name another place for it.
        listOfNotNull(prop("persist.bluetooth.btsnooppath").takeIf { it.startsWith("/data/") }?.let { File(it).parent }) +
            listOf("/data/misc/bluetooth/logs", "/data/misc/bluedroid", "/data/vendor/bluetooth", "/data/log/bt")
    }

    private fun logFile(): File? = LOG_PLACES.flatMap { File(it).listFiles()?.toList().orEmpty() }
        .filter { it.isFile && it.name.startsWith("btsnoop_hci") && !it.name.endsWith(".last") && "filtered" !in it.name && "btsnooz" !in it.name }
        .maxByOrNull { it.lastModified() }

    private fun restartBluetooth() {
        attempt("svc", "bluetooth", "disable")
        waitFor(8_000) { setting("bluetooth_on") == "0" }
        Thread.sleep(2_500)
        attempt("svc", "bluetooth", "enable")
        waitFor(10_000) { setting("bluetooth_on") != "0" }
    }

    private fun bluetooth() {
        for ((address, item, code) in cachedItems()) fact("item", address, item, code)
        val before = prop(LOG_MODE)
        val change = before != "full"
        try {
            if (setting("bluetooth_on") == "0") { send(FAILED, "Bluetooth is off. Turn it on and start again.".toByteArray()); return }
            if (change) {
                keep("bluetooth log", before.ifEmpty { "empty" })
                note("Turning on Android's Bluetooth log and restarting Bluetooth…")
                attempt("setprop", LOG_MODE, "full")
                if (prop(LOG_MODE) != "full") { send(FAILED, "Android wouldn't turn on its Bluetooth log.".toByteArray()); return }
                restartBluetooth()
            }
            if (!waitFor(15_000) { over || logFile() != null }) { send(FAILED, "Android didn't create a Bluetooth log. This ROM may keep it somewhere else.".toByteArray()); return }
            note("Listening")
            var file = logFile()
            var id = file?.let { inode(it) }
            var input = file?.let { RandomAccessFile(it, "r") }
            // A log that was already running can be huge. Start with its last part.
            if (!change && input != null && input.length() > 8_000_000) skipTo(input, input.length() - 4_000_000)
            else send(BYTES, ByteArray(0))
            val buf = ByteArray(1 shl 16)
            while (!over) {
                val n = input?.read(buf) ?: -1
                if (n > 0) { send(BYTES, buf.copyOf(n)); continue }
                if (!rest(250)) break
                val now = logFile()
                if (now != null && (inode(now) != id || (input != null && now.length() < input.filePointer))) { // a fresh file: Bluetooth restarted or the log filled up
                    input?.close(); file = now; id = inode(now); input = RandomAccessFile(now, "r")
                    send(BYTES, ByteArray(0))
                }
            }
            input?.close()
        } finally {
            if (change) { putBackLog(before); keep("bluetooth log", "") }
        }
    }

    /** With logging off, Android deletes the log files itself when Bluetooth restarts. */
    private fun putBackLog(before: String) {
        attempt("setprop", LOG_MODE, before)
        if (prop(LOG_MODE) == "full") attempt("setprop", LOG_MODE, "disabled")
        restartBluetooth()
    }

    private fun inode(f: File): Long = try { Os.stat(f.path).st_ino } catch (_: Exception) { 0 }

    private fun skipTo(f: RandomAccessFile, target: Long) {
        val head = ByteArray(16); f.readFully(head)
        while (f.filePointer < target) {
            val at = f.filePointer
            f.skipBytes(4); val size = f.readInt()
            if (size !in 0..70_000) { f.seek(16); break }
            f.seek(at + 24 + size)
        }
        send(BYTES, ByteArray(0)); send(BYTES, head)
    }

    /** Android's own notes on which item number is which, for devices it is paired with. */
    private fun cachedItems(): List<Triple<String, Int, String>> = File("/data/misc/bluetooth").listFiles().orEmpty()
        .filter { it.name.matches(Regex("gatt_cache_[0-9a-f]{12}")) && it.length() < 100_000 }.take(60)
        .flatMap { f ->
            val address = f.name.takeLast(12).uppercase().chunked(2).joinToString(":")
            try { GattCache.read(f.readBytes()).map { (h, c) -> Triple(address, h, c) } } catch (_: IOException) { emptyList() }
        }

    // ---------------------------------------------------------------- pairings

    private val PAIR_FILES = listOf("/data/misc/bluedroid/bt_config.conf", "/data/misc/bluetooth/bt_config.conf")

    private fun pairs() {
        val f = PAIR_FILES.map { File(it) }.firstOrNull { it.canRead() }
        if (f == null) { send(FAILED, "Android's pairing list isn't where it usually is on this ROM.".toByteArray()); return }
        f.bufferedReader().useLines { l -> PairedInfo.pick(l).forEach { (a, k, v) -> fact(a, k, v) } }
    }

    // ---------------------------------------------------------------- the phone's own Wi-Fi link

    private fun index(port: String) = read("/sys/class/net/$port/ifindex")?.toIntOrNull()

    private fun link() = WifiDriver().use { d ->
        do {
            val i = index("wlan0")
            if (i == null) { send(FAILED, "Wi-Fi is off.".toByteArray()); return }
            val l = try { d.link(i) } catch (e: DriverRefused) { emptyMap() }
            fact("link", l.entries.joinToString(";") { "${it.key}=${it.value}" })
            val air = try { d.air(i) } catch (_: DriverRefused) { emptyList() }
            fact("air", air.joinToString(";") { "${it.freq},${it.noise ?: ""},${if (it.inUse) 1 else 0},${it.busy ?: ""}" })
        } while (rest(2000))
    }

    // ---------------------------------------------------------------- the phone's own traffic

    private fun traffic(mobile: Boolean) {
        val port = if (!mobile) "wlan0" else File("/sys/class/net").list().orEmpty().sorted().firstOrNull { p ->
            (p.startsWith("rmnet_data") || p.startsWith("ccmni") || p.startsWith("eth")) && read("/sys/class/net/$p/operstate") in listOf("up", "unknown") && (read("/sys/class/net/$p/statistics/rx_packets")?.toLongOrNull() ?: 0) > 0
        }
        val i = port?.let { index(it) }
        if (i == null || read("/sys/class/net/$port/operstate") == "down") { send(FAILED, (if (mobile) "Mobile data isn't running." else "Wi-Fi isn't connected.").toByteArray()); return }
        fact("on", port, if (read("/sys/class/net/$port/type") == "1") "ethernet" else "plain")
        val fd = Sockets.listen(i)
        try {
            val buf = ByteArray(65536)
            var owners = 0L
            while (!over) {
                val now = System.currentTimeMillis()
                if (now - owners > 3000) { owners = now; owners() }
                if (Sockets.ready(fd, 400)) { val n = Os.read(fd, buf, 0, buf.size); if (n > 0) packet(buf, n) }
            }
        } finally { Os.close(fd) }
    }

    /** Which app holds which connection, by number. */
    private fun owners() {
        val sb = StringBuilder()
        for ((name, proto) in listOf("tcp" to 6, "tcp6" to 6, "udp" to 17, "udp6" to 17)) try {
            File("/proc/net/$name").useLines { l -> l.drop(1).forEach { row ->
                val p = row.trim().split(Regex("\\s+"))
                val at = p.getOrNull(1)?.substringAfterLast(':')?.toIntOrNull(16); val uid = p.getOrNull(7)?.toIntOrNull()
                if (at != null && uid != null && uid > 0) sb.append(proto).append(':').append(at).append('=').append(uid).append(';')
            } }
        } catch (_: IOException) {}
        fact("owners", sb)
    }

    // ---------------------------------------------------------------- passive Wi-Fi listening

    private val CHANNELS = mapOf(
        // One channel: the gentlest on a kernel that wasn't made for this. The chip hears nothing until it's given one.
        "one" to listOf(2412), "six" to listOf(2437), "eleven" to listOf(2462),
        "low" to listOf(2412, 2437, 2462, 2417, 2422, 2427, 2432, 2442, 2447, 2452, 2457),
        "high" to listOf(5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825),
        "all" to listOf(2412, 5180, 2437, 5200, 2462, 5220, 2422, 5240, 2432, 5745, 2442, 5765, 2452, 5785, 2417, 5805, 2427, 5825, 2447, 2457),
    )
    private const val PORT = "srlisten0"

    private fun radioType(port: String) = read("/sys/class/net/$port/type")?.toIntOrNull()

    /** [inside] uses the phone's own chip, which takes Wi-Fi away while it runs. Otherwise a radio that can do both. */
    private fun listen(inside: Boolean, stay: Int, plan: String) {
        val stops = CHANNELS[plan] ?: listOf(2437)
        if (inside) listenInside(stay, stops) else listenExtra(stay, stops)
    }

    private fun listenInside(stay: Int, stops: List<Int>) {
        val mode = read(MODE)
        if (mode == null) { send(FAILED, "This kernel has no switch for passive listening.".toByteArray()); return }
        val wasOn = setting("wifi_on") != "0"
        val always = setting("wifi_scan_always_enabled") == "1"
        try {
            keep("wifi", (if (wasOn) "on" else "off") + if (always) " always" else "")
            note("Turning Wi-Fi off and switching the chip to listening…")
            if (always) attempt("cmd", "wifi", "set-scan-always-available", "disabled")
            attempt("svc", "wifi", "disable")
            waitFor(6_000) { read("/sys/class/net/wlan0/operstate").let { it == null || it == "down" } }
            Thread.sleep(1_500)
            if (over) return
            try { File(MODE).writeText("4") } catch (e: IOException) {
                send(FAILED, "The Wi-Fi driver in this kernel refused to listen passively. It needs a kernel made for it.".toByteArray()); return
            }
            var port: String? = null
            waitFor(8_000) { port = File("/sys/class/net").list().orEmpty().firstOrNull { radioType(it) in 801..803 }; port != null }
            val p = port
            if (p == null) { send(FAILED, "The switch did nothing. This kernel needs a Wi-Fi driver made for passive listening.".toByteArray()); return }
            attempt("ip", "link", "set", p, "up")
            hear(p, stay, stops)
        } finally {
            putBackWifi(wasOn, always, if (mode == "4") "0" else mode)
            keep("wifi", "")
        }
    }

    private fun putBackWifi(on: Boolean, always: Boolean, mode: String) {
        if (read(MODE).let { it != null && it != mode }) {
            File("/sys/class/net").list().orEmpty().filter { radioType(it) in 801..803 }.forEach { attempt("ip", "link", "set", it, "down") }
            try { File(MODE).writeText(mode) } catch (_: IOException) { note("The chip didn't switch back. Restart the phone to get Wi-Fi back.") }
            Thread.sleep(1_000)
        }
        if (always) attempt("cmd", "wifi", "set-scan-always-available", "enabled")
        if (on) attempt("svc", "wifi", "enable")
    }

    private fun listenExtra(stay: Int, stops: List<Int>) = WifiDriver().use { d ->
        val able = d.listeners()
        val ports = d.ports()
        // Qualcomm's driver says it can do both, for every port of its chip, and can't.
        val own = if (File(MODE).exists()) ports.firstOrNull { it.name == "wlan0" }?.radio else null
        // Prefer a plugged-in adapter, so the phone's own Wi-Fi carries on.
        val port = ports.filter { it.radio in able && it.radio != own && it.type != 6 }.sortedBy { it.name == "wlan0" }.firstOrNull()
        if (port == null) { send(FAILED, "No Wi-Fi radio here can listen while Wi-Fi stays on.".toByteArray()); return }
        ports.firstOrNull { it.name == PORT }?.let { d.removePort(it.index) }
        d.addListener(port.radio, PORT)
        try {
            attempt("ip", "link", "set", PORT, "up")
            fact("using", port.name)
            hear(PORT, stay, stops)
        } finally {
            index(PORT)?.let { try { d.removePort(it) } catch (_: IOException) {} }
        }
    }

    private fun hear(port: String, stay: Int, stops: List<Int>) {
        val i = index(port) ?: throw IOException("The listening radio went away.")
        val fd = Sockets.listen(i)
        val tuner = try { WifiDriver() } catch (_: IOException) { null }
        try {
            note("Listening")
            val buf = ByteArray(65536)
            var at = 0; var next = 0L; var moves = stops.isNotEmpty() && tuner != null; var fails = 0; var worked = false
            var heard = 0L; val began = System.nanoTime(); var warned = false
            while (!over) {
                val now = System.nanoTime()
                if (moves && now >= next) {
                    val f = stops[at++ % stops.size]
                    try { tuner!!.tune(i, f); worked = true; fails = 0; fact("channel", f); if (stops.size == 1) moves = false } catch (e: IOException) {
                        if (++fails >= 4 && !worked) { moves = false; fact("channel", "stuck") }
                    }
                    next = System.nanoTime() + stay * 1_000_000_000L
                }
                if (!warned && heard == 0L && now - began > 20_000_000_000L) { warned = true; note("Nothing heard yet. If this doesn't change, the kernel accepts the switch but doesn't pass anything on.") }
                if (Sockets.ready(fd, 300)) {
                    val n = Os.read(fd, buf, 0, buf.size)
                    // Only the start goes to the app: who and how strong, never what was said.
                    if (n > 0) { heard++; packet(buf, header(buf, n)) }
                }
            }
        } finally { tuner?.close(); Os.close(fd) }
    }

    /** How much of a frame to pass on. Data frames are cut right after their addresses. */
    fun header(b: ByteArray, n: Int): Int {
        if (n < 12) return n
        val r = (b[2].toInt() and 0xFF) or ((b[3].toInt() and 0xFF) shl 8)
        if (r >= n) return n
        return if ((b[r].toInt() and 0x0C) == 0x08) minOf(n, r + 30) else n
    }

    // ---------------------------------------------------------------- USB radios

    private fun usb() {
        do {
            for (d in File("/sys/bus/usb/devices").listFiles().orEmpty().sortedBy { it.name }) {
                val vendor = read("$d/idVendor") ?: continue
                if (vendor == "1d6b") continue // the phone's own port
                val drivers = d.listFiles().orEmpty().filter { it.name.startsWith(d.name + ":") }.mapNotNull { f ->
                    try { File(f, "driver").takeIf { it.exists() }?.canonicalFile?.name } catch (_: IOException) { null }
                }.distinct()
                val ports = d.walkTopDown().maxDepth(4).map { it.name }.filter { it.matches(Regex("tty(USB|ACM)\\d+")) }.distinct().toList()
                fact("usb", vendor, read("$d/idProduct"), cleanText(read("$d/manufacturer") ?: "") ?: "", cleanText(read("$d/product") ?: "") ?: "", drivers.joinToString(","), ports.joinToString(","))
            }
            fact("usb end")
        } while (rest(3000))
    }

    // ---------------------------------------------------------------- after a crash

    /** Fixed words only, saved by the app while a tool was running. */
    private fun restore(what: List<String>) {
        for (w in what) when {
            w == "doze-added" -> attempt("cmd", "deviceidle", "whitelist", "-$PACKAGE")
            w.startsWith("log-") -> w.removePrefix("log-").let { if (it in listOf("empty", "disabled", "filtered", "kernel") && prop(LOG_MODE) == "full") putBackLog(if (it == "empty") "" else it) }
            w.startsWith("wifi-") -> putBackWifi("on" in w.split('-'), "always" in w.split('-'), "0")
        }
        fact("restored")
    }

    private const val PACKAGE = "com.signalradar.app.rooted"
}

/** Android's saved list of a paired device's items (its file version 6). */
object GattCache {
    fun read(b: ByteArray): List<Pair<Int, String>> {
        fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun code(i: Int) = (0 until 16).joinToString("") { "%02x".format(b[i + it]) }.let { "${it.take(8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
        if (b.size < 4 || u16(0) != 6) return emptyList()
        val count = u16(2)
        if (b.size - 4 != count * 38) return emptyList()
        return (0 until count).mapNotNull { n ->
            val i = 4 + n * 38
            val type = code(i + 2)
            when {
                type.startsWith("00002803-") -> u16(i + 20) to code(i + 22)
                type.startsWith("0000290") -> u16(i) to type
                else -> null
            }
        }
    }
}
