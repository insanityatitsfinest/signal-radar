package com.signalradar.app.root

import com.signalradar.app.scan.GattCatalog
import com.signalradar.app.scan.GattStreams
import com.signalradar.app.scan.GattValues

/** One message between Android and the Bluetooth chip. The first byte of [data] is its type. */
class HciPacket(val timeMs: Long, val received: Boolean, val data: ByteArray)

/** Reads Android's Bluetooth log as it grows, in pieces of any size. */
class HciReader {
    private var buf = ByteArray(0)
    private var started = false
    var broken = false; private set

    fun feed(piece: ByteArray): List<HciPacket> {
        if (broken) return emptyList()
        buf += piece
        val out = ArrayList<HciPacket>()
        var at = 0
        if (!started) {
            if (buf.size < 16) return out
            if (String(buf, 0, 7, Charsets.ISO_8859_1) != "btsnoop" || be32(buf, 12) != 1002L) { broken = true; return out }
            started = true; at = 16
        }
        while (at + 24 <= buf.size) {
            val len = be32(buf, at + 4)
            if (len > 70_000) { broken = true; break }
            if (at + 24 + len > buf.size) break
            val us = (be32(buf, at + 16) shl 32 or be32(buf, at + 20)) - EPOCH
            out += HciPacket(us / 1000, be32(buf, at + 8) and 1L != 0L, buf.copyOfRange(at + 24, at + 24 + len.toInt()))
            at += 24 + len.toInt()
        }
        buf = buf.copyOfRange(at, buf.size)
        return out
    }

    companion object {
        /** Microseconds between the year 0, where these logs start counting, and 1970. */
        const val EPOCH = 0x00dcddb30f2f8000L
        val HEADER = byteArrayOf(0x62, 0x74, 0x73, 0x6E, 0x6F, 0x6F, 0x70, 0, 0, 0, 0, 1, 0, 0, 3, 0xEA.toByte())

        fun be32(b: ByteArray, i: Int): Long =
            ((b[i].toLong() and 0xFF) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)

        fun record(p: HciPacket): ByteArray {
            val b = java.nio.ByteBuffer.allocate(24 + p.data.size)
            val control = p.data.firstOrNull()?.toInt().let { it == 1 || it == 4 }
            b.putInt(p.data.size).putInt(p.data.size).putInt((if (p.received) 1 else 0) or (if (control) 2 else 0)).putInt(0)
            b.putLong(p.timeMs * 1000 + EPOCH).put(p.data)
            return b.array()
        }
    }
}

/** Blanks pairing keys and PINs, so a saved log can't be used to unlock or listen in on anyone's gadgets. */
object HciPrivacy {
    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    /** Commands that carry a secret, and where it starts, counted from the type byte. */
    private val commands = mapOf(
        0x040B to 10, 0x040D to 10, 0x042E to 10, 0x0430 to 10, 0x0445 to 10, 0x0C11 to 4,
        0x2017 to 4, 0x2019 to 6, 0x201A to 6, 0x2027 to 11, 0x2026 to 4, 0x205E to 4,
    )
    private val answers = setOf(0x0C0D, 0x0C57, 0x0C7D, 0x2017, 0x2018, 0x2026)

    fun blank(d: ByteArray): ByteArray {
        val from = when (d.firstOrNull()?.toInt()) {
            1 -> if (d.size >= 4) commands[u16(d, 1)] else null
            4 -> when (d.getOrNull(1)?.toInt()?.and(0xFF)) {
                0x18, 0x3B -> 9 // a new link key, or the passkey on screen
                0x15 -> 3
                0x0E -> if (d.size >= 6 && u16(d, 4) in answers) 7 else null
                0x3E -> if (d.getOrNull(3)?.toInt() in listOf(0x08, 0x09)) 4 else null // key exchange numbers
                else -> null
            }
            2 -> if (d.size >= 9) {
                val first = u16(d, 1) shr 12 and 3 != 1
                if (first && u16(d, 7) in listOf(6, 7)) 10 else null
            } else null
            else -> null
        }
        if (from == null || from >= d.size) return d
        return d.copyOf().also { it.fill(0, from, it.size) }
    }
}

enum class BtKind(val label: String) { LINK("Connections"), VALUE("Values"), SETUP("Setup"), PROBLEM("Problems") }

/** One line of the Bluetooth story, in plain words. */
data class BtLine(
    val timeMs: Long, val kind: BtKind, val who: String?, val text: String, val more: String? = null,
    val value: String? = null, val sent: Boolean = false,
)

/** Turns chip messages into [BtLine]s and learns connections, names and item codes along the way. */
class HciStory(private val nameOf: (String) -> String? = { null }, private val known: Map<String, Map<Int, String>> = emptyMap()) {
    private inner class Link(val address: String?) {
        var pending = ByteArray(0); var want = 0; var cid = 0; var pendingIn = false
        /** Item number to its Bluetooth code. */
        val codes = HashMap<Int, String>(known[address].orEmpty())
        var asked: Int? = null
        var writing: Int? = null
    }

    private val links = HashMap<Int, Link>()
    val broadcasters = LinkedHashMap<String, Int>()
    var broadcasts = 0L; private set
    var packets = 0L; private set
    val connected: List<String> get() = links.values.mapNotNull { it.address }.distinct()

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun address(b: ByteArray, i: Int) = (5 downTo 0).joinToString(":") { "%02X".format(b[i + it]) }
    private fun who(l: Link?): String? = l?.address?.let { a -> nameOf(a) ?: a }

    fun read(p: HciPacket): List<BtLine> {
        packets++
        val d = p.data
        return try {
            when (d.firstOrNull()?.toInt()) {
                1 -> command(p, d)
                2 -> listOfNotNull(data(p, d))
                4 -> listOfNotNull(event(p, d))
                else -> emptyList()
            }
        } catch (_: IndexOutOfBoundsException) {
            emptyList() // cut short: skip it
        }
    }

    private fun command(p: HciPacket, d: ByteArray): List<BtLine> {
        fun line(kind: BtKind, text: String, who: String? = null) = listOf(BtLine(p.timeMs, kind, who, text, sent = true))
        return when (u16(d, 1)) {
            0x0405 -> line(BtKind.LINK, "Your phone asked to connect", address(d, 4).let { nameOf(it) ?: it })
            0x0406 -> line(BtKind.LINK, "Your phone ended the connection", who(links[u16(d, 4)]))
            0x200D, 0x2043, 0x2085 -> line(BtKind.LINK, "Your phone is waiting for a device to connect to")
            0x2013 -> line(BtKind.SETUP, "Your phone asked for a different connection pace", who(links[u16(d, 4)]))
            0x2032 -> line(BtKind.SETUP, "Your phone asked for a different radio mode", who(links[u16(d, 4)]))
            0x2019 -> line(BtKind.SETUP, "Your phone turned on encryption", who(links[u16(d, 4)]))
            0x0C03 -> line(BtKind.SETUP, "Bluetooth chip restarted")
            0x2039, 0x200A -> line(BtKind.SETUP, if (d.getOrNull(4)?.toInt() == 1) "Your phone started broadcasting" else "Your phone stopped broadcasting")
            else -> emptyList()
        }
    }

    private fun event(p: HciPacket, d: ByteArray): BtLine? {
        fun line(kind: BtKind, who: String?, text: String, more: String? = null) = BtLine(p.timeMs, kind, who, text, more)
        when (u8(d, 1)) {
            0x03 -> {
                val a = address(d, 6)
                if (u8(d, 3) != 0) return line(BtKind.PROBLEM, nameOf(a) ?: a, "Couldn't connect", reason(u8(d, 3)))
                links[u16(d, 4)] = Link(a)
                return line(BtKind.LINK, nameOf(a) ?: a, "Connected over classic Bluetooth")
            }
            0x05 -> {
                val l = links.remove(u16(d, 4))
                return line(BtKind.LINK, who(l), "Disconnected", reason(u8(d, 6)))
            }
            0x08, 0x59 -> return who(links[u16(d, 4)]).let {
                if (u8(d, 3) != 0) line(BtKind.PROBLEM, it, "Encryption failed", reason(u8(d, 3)))
                else line(BtKind.SETUP, it, if (u8(d, 6) != 0) "Encrypted" else "Encryption is off")
            }
            0x18 -> return address(d, 3).let { line(BtKind.SETUP, nameOf(it) ?: it, "Saved a new pairing key", "The key itself is never shown or saved here.") }
            0x3E -> {}
            else -> return null
        }
        when (val sub = u8(d, 3)) {
            0x01, 0x0A, 0x29 -> {
                val a = address(d, 9)
                if (u8(d, 4) != 0) return if (u8(d, 4) == 0x02) null else line(BtKind.PROBLEM, null, "A connection attempt failed", reason(u8(d, 4)))
                links[u16(d, 5) and 0xFFF] = Link(a)
                return line(BtKind.LINK, nameOf(a) ?: a, "Connected over Bluetooth LE", if (u8(d, 7) == 0) "Your phone started it." else "The device started it.")
            }
            0x02, 0x0D -> {
                // Old style reports carry the address after two bytes, new style after three.
                val a = address(d, if (sub == 0x02) 7 else 8)
                broadcasts++
                if (a in broadcasters || broadcasters.size < 2000) broadcasters[a] = (broadcasters[a] ?: 0) + 1
                return null
            }
            0x03 -> return if (u8(d, 4) != 0) null else line(BtKind.SETUP, who(links[u16(d, 5)]), "Connection pace is now every %.0f ms".format(u16(d, 7) * 1.25))
            0x0C -> return if (u8(d, 4) != 0) null else line(BtKind.SETUP, who(links[u16(d, 5)]), "Radio mode is now " + when (u8(d, 7)) { 2 -> "fast"; 3 -> "long range"; else -> "standard" })
            else -> return null
        }
    }

    private fun data(p: HciPacket, d: ByteArray): BtLine? {
        if (d.size < 5) return null
        val raw = u16(d, 1)
        val l = links.getOrPut(raw and 0xFFF) { Link(null) }
        val body = d.copyOfRange(5, d.size)
        if (raw shr 12 and 3 == 1) { // the rest of a longer message
            if (l.want == 0 || l.pendingIn != p.received) return null
            l.pending += body
        } else {
            if (body.size < 4) return null
            l.want = u16(body, 0); l.cid = u16(body, 2); l.pendingIn = p.received
            l.pending = body.copyOfRange(4, body.size)
        }
        if (l.pending.size < l.want) return null
        val whole = l.pending.copyOf(l.want)
        l.pending = ByteArray(0); l.want = 0
        return when (l.cid) {
            4 -> att(p, l, whole)
            6, 7 -> if (u8(whole, 0) == 5) BtLine(p.timeMs, BtKind.PROBLEM, who(l), "Pairing failed", sent = !p.received)
                else if (u8(whole, 0) == 1) BtLine(p.timeMs, BtKind.SETUP, who(l), "Pairing started", sent = !p.received) else null
            else -> null
        }
    }

    private fun code(u: ByteArray): String? = when (u.size) {
        2 -> "0000%02x%02x-0000-1000-8000-00805f9b34fb".format(u[1], u[0])
        16 -> u.reversedArray().joinToString("") { "%02x".format(it) }.let { "${it.take(8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
        else -> null
    }

    private fun att(p: HciPacket, l: Link, a: ByteArray): BtLine? {
        if (a.isEmpty()) return null
        fun rest(i: Int) = if (i < a.size) a.copyOfRange(i, a.size) else ByteArray(0)
        when (u8(a, 0)) {
            0x01 -> {
                val what = u8(a, 1); val why = u8(a, 4)
                if (what == 0x0A) l.asked = null
                // "Nothing more here" is how every listing ends, so it isn't a problem.
                if (why == 0x0A && what in listOf(0x04, 0x08, 0x10)) return null
                return BtLine(p.timeMs, BtKind.PROBLEM, who(l), "Said no: " + refusal(why), item(l, u16(a, 2)), sent = !p.received)
            }
            0x03 -> return BtLine(p.timeMs, BtKind.SETUP, who(l), "Largest message is now ${u16(a, 1)} bytes", sent = !p.received)
            0x05 -> { // item numbers with their codes
                val size = if (u8(a, 1) == 1) 2 else 16
                var i = 2
                while (i + 2 + size <= a.size) { code(a.copyOfRange(i + 2, i + 2 + size))?.let { c -> l.codes.putIfAbsent(u16(a, i), c) }; i += 2 + size }
            }
            0x09 -> { // a listing of items: entry size, then item, abilities, value item and code
                val size = u8(a, 1)
                if (size == 7 || size == 21) {
                    var i = 2
                    while (i + size <= a.size) { code(a.copyOfRange(i + 5, i + size))?.let { c -> l.codes[u16(a, i + 3)] = c }; i += size }
                }
            }
            0x0A, 0x0C -> l.asked = u16(a, 1)
            0x0B, 0x0D -> { val h = l.asked; l.asked = null; return value(p, l, h, rest(1), "Read") }
            0x12 -> { l.writing = u16(a, 1); return value(p, l, u16(a, 1), rest(3), "Sent") }
            0x52 -> return value(p, l, u16(a, 1), rest(3), "Sent")
            0x1B, 0x1D -> return value(p, l, u16(a, 1), rest(3), "Live update")
        }
        return null
    }

    private fun item(l: Link, handle: Int?): String {
        if (handle == null) return "Unknown item"
        val c = l.codes[handle] ?: return "Item $handle"
        if (GattCatalog.number(c) == 0x2902) return "Live updates switch"
        val i = GattCatalog.characteristic(c)
        return if (i.name.isBlank()) GattCatalog.shortCode(c) else i.name + if (i.unofficial) " (unofficial name)" else ""
    }

    private fun value(p: HciPacket, l: Link, handle: Int?, v: ByteArray, how: String): BtLine {
        val c = handle?.let { l.codes[it] }
        val secret = c != null && GattCatalog.characteristic(c).personal
        val plain = when {
            secret -> "hidden, because it identifies one exact unit"
            c == null -> GattValues.text(v)
            GattCatalog.number(c) == 0x2902 && v.isNotEmpty() -> if (v[0].toInt() == 0) "Off" else "On"
            else -> GattValues.decode(c, v) ?: GattCatalog.number(c)?.let { GattStreams.decode(it, v) }
        }
        val hex = if (secret) null else GattValues.hex(v)
        return BtLine(p.timeMs, BtKind.VALUE, who(l), "$how: ${item(l, handle)}", if (plain != null && hex != null) hex else null,
            value = plain ?: hex, sent = !p.received)
    }

    companion object {
        fun reason(code: Int): String = when (code) {
            0x05, 0x06 -> "The pairing doesn't match any more. Forget the device and pair again."
            0x08 -> "It went out of range or was turned off."
            0x13 -> "The device ended it."
            0x14, 0x15 -> "The device is turning off or low on power."
            0x16 -> "Your phone ended it."
            0x3D -> "Encryption didn't match."
            0x3E -> "The device didn't answer."
            0x04 -> "The device didn't answer."
            0x22 -> "The device stopped answering."
            0x3B -> "The connection pace wasn't accepted."
            else -> "Code 0x%02X.".format(code)
        }

        private fun refusal(code: Int): String = when (code) {
            0x01 -> "no such item"
            0x02 -> "this can't be read"
            0x03 -> "this can't be changed"
            0x05, 0x0F -> "it needs pairing first"
            0x08 -> "not allowed"
            0x0D -> "wrong length"
            in 0x80..0x9F -> "the device's own error 0x%02X".format(code)
            else -> "error 0x%02X".format(code)
        }
    }
}
