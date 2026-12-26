package com.signalradar.app.wifi

/** One Wi-Fi frame heard in the air. Only who, how strong and what kind: the contents are never read or kept. */
data class AirFrame(
    val kind: Kind,
    val from: String?,
    val to: String?,
    /** The access point this frame belongs to. */
    val network: String?,
    /** Network name in a beacon, or the name a phone or gadget is asking for. */
    val name: String? = null,
    val hidden: Boolean = false,
    val rssi: Int? = null,
    val freq: Int? = null,
    val channel: Int? = null,
    val locked: Boolean? = null,
    val reason: Int? = null,
) {
    enum class Kind { BEACON, PROBE_ANSWER, PROBE, JOIN, LEAVE, DATA, OTHER }
}

/** Reads radiotap and 802.11 headers. Anything cut short, damaged or strange gives null, never a guess. */
object AirFrames {
    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    fun mac(b: ByteArray, i: Int): String {
        val sb = StringBuilder(17)
        for (k in 0 until 6) { if (k > 0) sb.append(':'); sb.append(HEX[u8(b, i + k) shr 4]).append(HEX[u8(b, i + k) and 15]) }
        return sb.toString()
    }

    fun isGroup(mac: String) = (mac.substring(0, 2).toIntOrNull(16) ?: 1) and 1 != 0

    private class Radio(val length: Int, val rssi: Int?, val freq: Int?, val damaged: Boolean, val checksum: Boolean)

    // Alignment and size of radiotap fields 0 to 13, in order. Nothing after those is needed.
    private val SIZES = arrayOf(8 to 8, 1 to 1, 1 to 1, 2 to 4, 1 to 2, 1 to 1, 1 to 1, 2 to 2, 2 to 2, 2 to 2, 1 to 1, 1 to 1, 1 to 1, 1 to 1)

    private fun radio(b: ByteArray): Radio? {
        if (b.size < 8 || b[0].toInt() != 0) return null
        val length = u16(b, 2)
        if (length < 8 || length > b.size) return null
        val present = u32(b, 4)
        var at = 8
        var word = present
        while (word and 0x80000000L != 0L) { // more field lists, one per antenna
            if (at + 4 > length) return null
            word = u32(b, at); at += 4
        }
        var rssi: Int? = null
        var freq: Int? = null
        var flags = 0
        for ((bit, field) in SIZES.withIndex()) {
            if (present shr bit and 1L == 0L) continue
            val (align, size) = field
            at = (at + align - 1) / align * align
            if (at + size > length) break
            when (bit) {
                1 -> flags = u8(b, at)
                3 -> freq = u16(b, at).takeIf { it in 2000..7200 }
                5 -> rssi = b[at].toInt().takeIf { it in -120..-1 }
            }
            at += size
        }
        return Radio(length, rssi, freq, flags and 0x40 != 0, flags and 0x10 != 0)
    }

    fun parse(b: ByteArray): AirFrame? {
        val r = radio(b) ?: return null
        if (r.damaged) return null
        return frame(b, r.length, b.size - r.length - if (r.checksum) 4 else 0, r.rssi, r.freq, null)
    }

    /** One frame of [size] bytes in [b], starting at [at]. [tuned] is the channel it was heard on, for frames that don't say it themselves. */
    fun frame(b: ByteArray, at: Int, size: Int, rssi: Int?, freq: Int?, tuned: Int?): AirFrame? {
        val end = at + size
        if (at < 0 || end > b.size || size < 10) return null
        val fc = u8(b, at)
        if (fc and 3 != 0) return null
        val type = fc shr 2 and 3
        val sub = fc shr 4
        fun addr(n: Int): String? = (at + 4 + 6 * n).let { if (it + 6 <= end) mac(b, it) else null }
        return when (type) {
            0 -> {
                if (end - at < 24) return null
                val from = addr(1); val to = addr(0); val net = addr(2)
                val body = at + 24
                when (sub) {
                    8, 5 -> {
                        if (body + 12 > end) return null
                        val tags = tags(b, body + 12, end)
                        AirFrame(
                            if (sub == 8) AirFrame.Kind.BEACON else AirFrame.Kind.PROBE_ANSWER, from, to, net,
                            name = tags.name, hidden = tags.name == null, rssi = rssi, freq = freq,
                            channel = tags.channel ?: tuned ?: freq?.let { channelOf(it) }, locked = u16(b, body + 10) and 0x10 != 0,
                        )
                    }
                    4 -> AirFrame(AirFrame.Kind.PROBE, from, to, null, name = tags(b, body, end).name, rssi = rssi, freq = freq)
                    0, 2 -> AirFrame(AirFrame.Kind.JOIN, from, to, net, rssi = rssi, freq = freq)
                    10, 12 -> AirFrame(AirFrame.Kind.LEAVE, from, to, net, rssi = rssi, freq = freq,
                        reason = if (u8(b, at + 1) and 0x40 == 0 && body + 2 <= end) u16(b, body) else null)
                    else -> AirFrame(AirFrame.Kind.OTHER, from, to, net, rssi = rssi, freq = freq)
                }
            }
            2 -> {
                if (end - at < 24) return null
                val from = addr(1); val to = addr(0)
                // Which address is the access point depends on the direction bits.
                val net = when (u8(b, at + 1) and 3) { 1 -> to; 2 -> from; 0 -> addr(2); else -> null }
                AirFrame(AirFrame.Kind.DATA, from, to, net, rssi = rssi, freq = freq)
            }
            else -> null
        }
    }

    private class Tags(val name: String?, val channel: Int?)

    private fun tags(b: ByteArray, from: Int, end: Int): Tags {
        var i = from
        var name: String? = null
        var channel: Int? = null
        while (i + 2 <= end) {
            val id = u8(b, i); val len = u8(b, i + 1); val v = i + 2
            if (v + len > end) break
            when (id) {
                0 -> if (name == null) name = cleanName(b.copyOfRange(v, v + len))
                3 -> if (len == 1) channel = u8(b, v)
                61 -> if (len > 0 && channel == null) channel = u8(b, v)
            }
            i = v + len
        }
        return Tags(name, channel)
    }

    fun channelOf(f: Int): Int = when {
        f == 2484 -> 14
        f < 2500 -> (f - 2407) / 5
        f < 5925 -> (f - 5000) / 5
        else -> (f - 5950) / 5
    }

    /** Names come from strangers' gear, so control characters and direction tricks are dropped before anyone sees them. */
    fun cleanName(b: ByteArray): String? {
        if (b.isEmpty() || b.size > 32 || b.all { it.toInt() == 0 }) return null
        return cleanText(String(b, Charsets.UTF_8))
    }

    private const val HEX = "0123456789ABCDEF"
}

internal fun cleanText(s: String, max: Int = 80): String? =
    s.replace(Regex("[\\p{Cc}\\p{Cf}\\p{Co}\\p{Cn}]"), "").trim().take(max).ifEmpty { null }

/** What the listener has pieced together: access points, the gadgets using them, and what's going on between them. */
class AirMap(private val max: Int = 600) {
    class Net(val id: String) {
        var name: String? = null; var channel: Int? = null; var rssi: Float? = null; var locked: Boolean? = null
        var first = 0L; var last = 0L; var frames = 0
        val users = LinkedHashSet<String>()
    }
    class User(val id: String) {
        var net: String? = null; var rssi: Float? = null; var first = 0L; var last = 0L; var frames = 0
        val asks = LinkedHashSet<String>()
    }

    val nets = LinkedHashMap<String, Net>()
    val users = LinkedHashMap<String, User>()
    private val kicks = ArrayDeque<Pair<Long, String>>()
    var heard = 0L; private set

    private fun blend(old: Float?, now: Int?): Float? = if (now == null) old else if (old == null) now.toFloat() else old + 0.3f * (now - old)

    @Synchronized fun add(f: AirFrame, now: Long) {
        heard++
        val from = f.from?.takeUnless { AirFrames.isGroup(it) }
        when (f.kind) {
            AirFrame.Kind.BEACON, AirFrame.Kind.PROBE_ANSWER -> net(f.network ?: return, now)?.apply {
                f.name?.let { name = it }; f.channel?.let { channel = it }; locked = f.locked
                if (from == id) rssi = blend(rssi, f.rssi)
            }
            AirFrame.Kind.PROBE -> user(from ?: return, now)?.apply {
                rssi = blend(rssi, f.rssi)
                f.name?.let { if (asks.size < 12) asks += it }
            }
            AirFrame.Kind.LEAVE -> {
                kicks.addLast(now to (f.network ?: "?"))
                while (kicks.size > 2000) kicks.removeFirst()
            }
            AirFrame.Kind.DATA, AirFrame.Kind.JOIN -> {
                val id = f.network?.takeUnless { AirFrames.isGroup(it) } ?: return
                val n = net(id, now) ?: return
                if (from == id) n.rssi = blend(n.rssi, f.rssi)
                // Either end of the frame that isn't the access point is a gadget using it.
                val other = if (from == id) f.to?.takeUnless { AirFrames.isGroup(it) } else from
                if (other == null || other == id) return
                user(other, now)?.apply {
                    net = id
                    if (from == other) rssi = blend(rssi, f.rssi)
                    if (n.users.size < 200) n.users += other
                }
            }
            AirFrame.Kind.OTHER -> {}
        }
    }

    private fun net(id: String, now: Long): Net? = nets[id]?.also { it.last = now; it.frames++ }
        ?: if (nets.size >= max || AirFrames.isGroup(id)) null else Net(id).also { it.first = now; it.last = now; it.frames = 1; nets[id] = it; users.remove(id) }

    private fun user(id: String, now: Long): User? = if (id in nets) null else users[id]?.also { it.last = now; it.frames++ }
        ?: if (users.size >= max) null else User(id).also { it.first = now; it.last = now; it.frames = 1; users[id] = it }

    /**
     * Disconnect messages in the last 10 seconds, when there are too many to be ordinary. A flood of them is how
     * someone forces gadgets (like cameras) off Wi-Fi.
     */
    @Synchronized fun kickFlood(now: Long): Pair<String, Int>? {
        val recent = kicks.filter { now - it.first <= 10_000 }
        return recent.groupingBy { it.second }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 30 }?.toPair()
    }

    @Synchronized fun <T> read(block: AirMap.() -> T): T = block()
}
