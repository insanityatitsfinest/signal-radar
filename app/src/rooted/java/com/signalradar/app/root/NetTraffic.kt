package com.signalradar.app.root

import com.signalradar.app.wifi.AirFrames
import com.signalradar.app.wifi.cleanText

/** Reads the outside of the phone's own network packets: who talks to whom, and the names they give. Contents are ignored. */
class NetTraffic(private val myAddresses: () -> Set<String> = { emptySet() }) {
    /** A server or device the phone exchanged data with. */
    class Talk(val address: String) {
        var name: String? = null; var sent = 0L; var got = 0L; var last = 0L
        val ports = LinkedHashSet<Int>(); val apps = LinkedHashSet<Int>()
        var protectedLink = true
    }
    /** Something on the same network, heard because it announced itself. */
    class Neighbour(val mac: String) {
        var address: String? = null; var last = 0L
        val names = LinkedHashSet<String>(); val offers = LinkedHashSet<String>()
    }

    val talks = LinkedHashMap<String, Talk>()
    val neighbours = LinkedHashMap<String, Neighbour>()
    val lookups = LinkedHashMap<String, Long>()
    private val names = HashMap<String, String>()
    /** "6:44310" (protocol and phone-side port) to app number. */
    @Volatile var owners: Map<String, Int> = emptyMap()
    var packets = 0L; private set
    var bytes = 0L; private set

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun ip4(b: ByteArray, i: Int) = "${u8(b, i)}.${u8(b, i + 1)}.${u8(b, i + 2)}.${u8(b, i + 3)}"
    private fun ip6(b: ByteArray, i: Int) = java.net.InetAddress.getByAddress(b.copyOfRange(i, i + 16)).hostAddress.orEmpty()

    /** [ethernet] is false for mobile data, where packets have no hardware addresses. */
    @Synchronized fun add(b: ByteArray, ethernet: Boolean, now: Long) {
        packets++; bytes += b.size
        try {
            if (!ethernet) return ip(b, 0, null, now)
            if (b.size < 14) return
            val from = AirFrames.mac(b, 6)
            when (be16(b, 12)) {
                0x0800, 0x86DD -> ip(b, 14, from, now)
                0x0806 -> if (b.size >= 42 && be16(b, 16) == 0x0800) ip4(b, 28).takeIf { it != "0.0.0.0" }?.let { near(AirFrames.mac(b, 22), now)?.address = it }
            }
        } catch (_: IndexOutOfBoundsException) {
        }
    }

    private fun near(mac: String, now: Long): Neighbour? {
        if (AirFrames.isGroup(mac)) return null
        return (neighbours[mac] ?: if (neighbours.size < 400) Neighbour(mac).also { neighbours[mac] = it } else null)?.also { it.last = now }
    }

    private fun ip(b: ByteArray, at: Int, mac: String?, now: Long) {
        val v = u8(b, at) shr 4
        val proto: Int; val from: String; val to: String; val next: Int
        if (v == 4) {
            if (be16(b, at + 6) and 0x1FFF != 0) return
            proto = u8(b, at + 9); from = ip4(b, at + 12); to = ip4(b, at + 16); next = at + (u8(b, at) and 15) * 4
        } else if (v == 6) {
            proto = u8(b, at + 6); from = ip6(b, at + 8); to = ip6(b, at + 24); next = at + 40
        } else return
        if (proto != 6 && proto != 17) return
        val sp = be16(b, next); val dp = be16(b, next + 2)
        val body = if (proto == 17) next + 8 else next + (u8(b, next + 12) shr 4) * 4
        val mine = myAddresses()
        val out = from in mine

        if (proto == 17 && (sp == 5353 || dp == 5353)) { announce(b, body, if (out) null else mac, from, now); return }
        if (proto == 17 && (dp == 1900 || sp == 1900)) { ssdp(b, body, if (out) null else mac, from, now); return }
        if (proto == 17 && dp == 67 && !out) { dhcp(b, body, mac, now); return }
        if (proto == 17 && (sp == 53 || dp == 53)) { dns(b, body, now); return }

        val far = if (out) to else if (to in mine) from else return
        val t = talks[far] ?: if (talks.size < 800) Talk(far).also { talks[far] = it } else return
        t.last = now
        if (out) t.sent += b.size - at else t.got += b.size - at
        val farPort = if (out) dp else sp
        if (t.ports.size < 8) t.ports += farPort
        if (farPort == 80 || farPort == 23 || farPort == 21 || farPort == 1883) t.protectedLink = false
        owners["$proto:${if (out) sp else dp}"]?.let { if (t.apps.size < 8) t.apps += it }
        if (out && proto == 6) hello(b, body)?.let { t.name = it }
        if (t.name == null) t.name = names[far]
    }

    // ---- names

    private fun label(b: ByteArray, base: Int, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start; var end = -1; var hops = 0
        while (true) {
            val n = u8(b, i)
            if (n == 0) { if (end < 0) end = i + 1; break }
            if (n and 0xC0 == 0xC0) {
                if (end < 0) end = i + 2
                if (++hops > 20) break
                i = base + (n and 0x3F shl 8 or u8(b, i + 1)); continue
            }
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(b, i + 1, minOf(n, b.size - i - 1), Charsets.UTF_8))
            if (sb.length > 255) break
            i += n + 1
        }
        return (cleanText(sb.toString(), 255) ?: "") to (if (end < 0) i else end)
    }

    private fun answers(b: ByteArray, at: Int, each: (name: String, type: Int, data: Int, size: Int) -> Unit, asked: (String) -> Unit) {
        val questions = be16(b, at + 4)
        val total = be16(b, at + 6) + be16(b, at + 8) + be16(b, at + 10)
        var i = at + 12
        repeat(minOf(questions, 20)) { val (n, e) = label(b, at, i); asked(n); i = e + 4 }
        repeat(minOf(total, 60)) {
            val (n, e) = label(b, at, i)
            val size = be16(b, e + 8)
            if (e + 10 + size > b.size) return
            each(n, be16(b, e), e + 10, size)
            i = e + 10 + size
        }
    }

    private fun dns(b: ByteArray, at: Int, now: Long) {
        var first: String? = null
        answers(b, at, { _, type, d, size ->
            if (type == 1 && size == 4) first?.let { remember(ip4(b, d), it) }
            if (type == 28 && size == 16) first?.let { remember(ip6(b, d), it) }
        }) { q ->
            if (first == null) first = q
            if (q.isNotEmpty()) { lookups.remove(q); lookups[q] = now; if (lookups.size > 400) lookups.remove(lookups.keys.first()) }
        }
    }

    private fun remember(address: String, name: String) { if (names.size < 4000) names[address] = name; talks[address]?.let { if (it.name == null) it.name = name } }

    private fun announce(b: ByteArray, at: Int, mac: String?, from: String, now: Long) {
        if (u8(b, at + 2) and 0x80 == 0) return // a question, not an answer
        val n = near(mac ?: return, now) ?: return
        if (n.address == null || ':' in n.address!!) n.address = from
        answers(b, at, { name, type, d, _ ->
            when (type) {
                12 -> if (name.startsWith("_") && !name.startsWith("_services.")) {
                    if (n.offers.size < 20) n.offers += service(name)
                    label(b, at, d).first.substringBefore("._").takeIf { it.isNotBlank() && !it.startsWith("_") }?.let { if (n.names.size < 6) n.names += it }
                }
                1, 28 -> name.removeSuffix(".local").takeIf { it.isNotBlank() }?.let { if (n.names.size < 6) n.names += it }
            }
        }) {}
    }

    private fun ssdp(b: ByteArray, at: Int, mac: String?, from: String, now: Long) {
        val s = String(b, at, b.size - at, Charsets.UTF_8)
        if (!s.startsWith("NOTIFY") && !s.startsWith("HTTP/")) return
        val n = near(mac ?: return, now) ?: return
        n.address = from
        s.lineSequence().firstOrNull { it.startsWith("server:", true) }?.substringAfter(':')?.let { cleanText(it, 60) }?.let { if (n.offers.size < 20) n.offers += it }
    }

    /** A gadget joining the network says what it's called. */
    private fun dhcp(b: ByteArray, at: Int, mac: String?, now: Long) {
        val n = near(mac ?: return, now) ?: return
        var i = at + 240
        while (i + 1 < b.size) {
            val code = u8(b, i)
            if (code == 255) break
            if (code == 0) { i++; continue }
            val len = u8(b, i + 1)
            if (i + 2 + len > b.size) break
            if (code == 12) cleanText(String(b, i + 2, len, Charsets.UTF_8))?.let { if (n.names.size < 6) n.names += it }
            if (code == 60) cleanText(String(b, i + 2, len, Charsets.UTF_8), 40)?.let { if (n.offers.size < 20) n.offers += it }
            i += 2 + len
        }
    }

    /** The site name at the start of a secure connection. */
    private fun hello(b: ByteArray, at: Int): String? {
        if (at + 44 > b.size || u8(b, at) != 0x16 || u8(b, at + 5) != 1) return null
        var i = at + 43
        i += 1 + u8(b, i)          // session
        i += 2 + be16(b, i)        // ciphers
        i += 1 + u8(b, i)          // compression
        val end = minOf(b.size, i + 2 + be16(b, i)); i += 2
        while (i + 4 <= end) {
            val type = be16(b, i); val len = be16(b, i + 2)
            if (type == 0 && len > 5) return cleanText(String(b, i + 9, minOf(be16(b, i + 7), b.size - i - 9), Charsets.US_ASCII), 255)
            i += 4 + len
        }
        return null
    }

    @Synchronized fun <T> read(block: NetTraffic.() -> T): T = block()

    companion object {
        private val SERVICES = mapOf(
            "_googlecast" to "Chromecast or Google TV", "_airplay" to "AirPlay", "_raop" to "AirPlay audio", "_ipp" to "Printer", "_ipps" to "Printer",
            "_printer" to "Printer", "_pdl-datastream" to "Printer", "_hap" to "HomeKit gadget", "_matter" to "Matter gadget", "_matterc" to "Matter gadget waiting for setup",
            "_spotify-connect" to "Spotify speaker", "_sonos" to "Sonos speaker", "_rtsp" to "Video stream (camera?)", "_axis-video" to "Axis camera",
            "_http" to "Web page", "_https" to "Web page", "_ssh" to "Remote login", "_smb" to "File sharing", "_androidtvremote2" to "Android TV",
            "_amzn-wplay" to "Amazon device", "_esphomelib" to "ESPHome gadget", "_home-assistant" to "Home Assistant", "_shelly" to "Shelly gadget", "_companion-link" to "Apple device",
        )
        fun service(name: String): String = name.substringBefore('.').lowercase().let { SERVICES[it] ?: it.removePrefix("_") }

        /** The start of a capture file that Wireshark and similar tools open. */
        fun pcapHeader(ethernet: Boolean): ByteArray = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0xa1b2c3d4.toInt()).putShort(2).putShort(4).putInt(0).putInt(0).putInt(65535).putInt(if (ethernet) 1 else 101).array()

        fun pcapRecord(us: Long, b: ByteArray): ByteArray = java.nio.ByteBuffer.allocate(16 + b.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt((us / 1_000_000).toInt()).putInt((us % 1_000_000).toInt()).putInt(b.size).putInt(b.size).put(b).array()
    }
}
