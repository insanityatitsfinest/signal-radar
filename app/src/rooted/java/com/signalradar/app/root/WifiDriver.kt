package com.signalradar.app.root

import android.system.ErrnoException
import android.system.Os
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Building and reading the tagged values the Linux Wi-Fi drivers speak. No Android here, so it can be tested anywhere. */
object NetTags {
    fun u16(v: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder()).putShort(v.toShort()).array()
    fun u32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(v).array()

    fun tag(type: Int, value: ByteArray): ByteArray {
        val b = ByteBuffer.allocate((4 + value.size + 3) / 4 * 4).order(ByteOrder.nativeOrder())
        b.putShort((4 + value.size).toShort()).putShort(type.toShort()).put(value)
        return b.array()
    }

    fun text(s: String): ByteArray = s.toByteArray() + 0

    fun message(family: Int, flags: Int, sequence: Int, command: Int, version: Int, tags: List<ByteArray>): ByteArray {
        val size = 20 + tags.sumOf { it.size }
        val b = ByteBuffer.allocate(size).order(ByteOrder.nativeOrder())
        b.putInt(size).putShort(family.toShort()).putShort(flags.toShort()).putInt(sequence).putInt(0)
        b.put(command.toByte()).put(version.toByte()).putShort(0)
        tags.forEach { b.put(it) }
        return b.array()
    }

    /** Tags inside [b], by number. The top bits of a tag number are flags. */
    fun read(b: ByteArray, from: Int = 0, end: Int = b.size): Map<Int, ByteArray> {
        val out = LinkedHashMap<Int, ByteArray>()
        val n = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder())
        var i = from
        while (i + 4 <= end) {
            val len = n.getShort(i).toInt() and 0xFFFF
            if (len < 4 || i + len > end) break
            out[n.getShort(i + 2).toInt() and 0x3FFF] = b.copyOfRange(i + 4, i + len)
            i += (len + 3) / 4 * 4
        }
        return out
    }

    fun int(b: ByteArray?): Int? = when (b?.size) {
        null -> null
        1 -> b[0].toInt() and 0xFF
        2 -> ByteBuffer.wrap(b).order(ByteOrder.nativeOrder()).short.toInt() and 0xFFFF
        4 -> ByteBuffer.wrap(b).order(ByteOrder.nativeOrder()).int
        else -> null
    }

    fun long(b: ByteArray?): Long? = if (b?.size == 8) ByteBuffer.wrap(b).order(ByteOrder.nativeOrder()).long else int(b)?.toLong()

    class Message(val type: Int, val body: ByteArray)

    fun messages(b: ByteArray, size: Int): List<Message> {
        val out = ArrayList<Message>()
        val n = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder())
        var i = 0
        while (i + 16 <= size) {
            val len = n.getInt(i)
            if (len < 16 || i + len > size) break
            out += Message(n.getShort(i + 4).toInt() and 0xFFFF, b.copyOfRange(i + 16, i + len))
            i += (len + 3) / 4 * 4
        }
        return out
    }
}

class DriverRefused(val code: Int) : IOException("The driver said no ($code)")

/** Talks to the Wi-Fi driver directly, the way the `iw` tool does. Phones rarely ship `iw`. Needs root. */
class WifiDriver : Closeable {
    private val fd: FileDescriptor = Os.socket(16, 3, 16) // netlink, raw, generic
    private var sequence = 1
    private val family: Int

    init {
        val tags = ask(0x10, 0, 3, listOf(NetTags.tag(2, NetTags.text("nl80211")))).firstOrNull()
        family = NetTags.int(tags?.get(1)) ?: run { close(); throw IOException("No Wi-Fi driver to talk to") }
    }

    override fun close() { try { Os.close(fd) } catch (_: ErrnoException) {} }

    /** Sends one request and gathers its answers. [list] asks for everything there is. */
    private fun ask(to: Int, flags: Int, command: Int, tags: List<ByteArray>, list: Boolean = false): List<Map<Int, ByteArray>> {
        val m = NetTags.message(to, 1 or 4 or flags or if (list) 0x300 else 0, ++sequence, command, 1, tags)
        Os.write(fd, m, 0, m.size)
        val out = ArrayList<Map<Int, ByteArray>>()
        val buf = ByteArray(65536)
        val until = System.nanoTime() + 6_000_000_000L
        while (System.nanoTime() < until) {
            if (!Sockets.ready(fd, 1000)) continue
            val n = Os.read(fd, buf, 0, buf.size)
            if (n <= 0) break
            for (r in NetTags.messages(buf, n)) when (r.type) {
                2 -> { val e = NetTags.int(r.body.copyOf(4)) ?: 0; if (e != 0) throw DriverRefused(-e) else return out }
                3 -> return out
                else -> if (r.body.size >= 4) out += NetTags.read(r.body, 4)
            }
        }
        throw IOException("The Wi-Fi driver didn't answer")
    }

    class Port(val index: Int, val name: String, val radio: Int, val type: Int, val freq: Int?)

    fun ports(): List<Port> = ask(family, 0, 5, emptyList(), true).mapNotNull {
        Port(NetTags.int(it[3]) ?: return@mapNotNull null, it[4]?.let { b -> String(b).trimEnd('\u0000') } ?: "", NetTags.int(it[1]) ?: 0, NetTags.int(it[5]) ?: 0, NetTags.int(it[38]))
    }

    /** Radios that say they can listen passively. */
    fun listeners(): Set<Int> = ask(family, 0, 1, listOf(NetTags.tag(174, ByteArray(0))), true)
        .filter { it[32]?.let { b -> 6 in NetTags.read(b) } == true }.mapNotNull { NetTags.int(it[1]) }.toSet()

    fun addListener(radio: Int, name: String): Unit =
        ask(family, 0, 7, listOf(NetTags.tag(1, NetTags.u32(radio)), NetTags.tag(4, NetTags.text(name)), NetTags.tag(5, NetTags.u32(6)))).let {}

    fun removePort(index: Int): Unit = ask(family, 0, 8, listOf(NetTags.tag(3, NetTags.u32(index)))).let {}

    fun tune(index: Int, freq: Int): Unit =
        ask(family, 0, 2, listOf(NetTags.tag(3, NetTags.u32(index)), NetTags.tag(38, NetTags.u32(freq)), NetTags.tag(39, NetTags.u32(0)))).let {}

    /** The phone's own connection, as the driver sees it. */
    fun link(index: Int): Map<String, String> {
        val s = ask(family, 0, 17, listOf(NetTags.tag(3, NetTags.u32(index))), true).firstNotNullOfOrNull { it[21] } ?: return emptyMap()
        val t = NetTags.read(s)
        return buildMap {
            fun put(k: String, id: Int) { NetTags.long(t[id])?.let { put(k, it.toString()) } }
            t[7]?.firstOrNull()?.let { put("signal", it.toString()) }
            t[13]?.firstOrNull()?.let { put("average", it.toString()) }
            t[25]?.let { b -> NetTags.read(b).values.mapNotNull { it.firstOrNull()?.toInt() }.takeIf { it.isNotEmpty() }?.let { put("antennas", it.joinToString(",")) } }
            put("sent", 10); put("received", 9); put("retries", 11); put("failed", 12); put("lost beacons", 18); put("seconds", 16)
            rate(t[8])?.let { put("rate up", it) }; rate(t[14])?.let { put("rate down", it) }
        }
    }

    private fun rate(b: ByteArray?): String? = b?.let { NetTags.read(it) }?.let { NetTags.int(it[5]) ?: NetTags.int(it[1]) }?.takeIf { it > 0 }?.let { "%.0f".format(java.util.Locale.US, it / 10.0) }

    class Air(val freq: Int, val noise: Int?, val inUse: Boolean, val busy: Int?)

    /** Background noise and how busy each channel is, for channels the radio has listened to lately. */
    fun air(index: Int): List<Air> = ask(family, 0, 50, listOf(NetTags.tag(3, NetTags.u32(index))), true).mapNotNull { m ->
        val t = NetTags.read(m[84] ?: return@mapNotNull null)
        val total = NetTags.long(t[4]); val busy = NetTags.long(t[5])
        Air(NetTags.int(t[1]) ?: return@mapNotNull null, t[2]?.firstOrNull()?.toInt()?.takeIf { it in -120..-20 }, 3 in t,
            if (total != null && busy != null && total > 0) (busy * 100 / total).toInt().coerceIn(0, 100) else null)
    }
}

/** Listening to a network interface without tcpdump. */
object Sockets {
    private const val ALL = 3 // every kind of packet

    fun ready(fd: FileDescriptor, ms: Int): Boolean = try {
        val p = android.system.StructPollfd().apply { this.fd = fd; events = 1 }
        Os.poll(arrayOf(p), ms) > 0
    } catch (e: ErrnoException) {
        if (e.errno != 4) throw e; false // interrupted
    }

    fun listen(index: Int): FileDescriptor {
        val net = java.lang.Short.reverseBytes(ALL.toShort()).toInt() and 0xFFFF
        val fd = Os.socket(17, 3, net)
        try {
            val address = Class.forName("android.net.util.SocketUtils").getMethod("makePacketSocketAddress", Integer.TYPE, Integer.TYPE).invoke(null, ALL, index)
            Os::class.java.getMethod("bind", FileDescriptor::class.java, java.net.SocketAddress::class.java).invoke(null, fd, address)
        } catch (e: Throwable) {
            Os.close(fd)
            throw IOException("Couldn't listen: ${(e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e}")
        }
        return fd
    }
}
