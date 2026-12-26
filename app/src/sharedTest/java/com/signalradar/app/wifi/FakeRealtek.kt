package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe

/** A pretend Realtek adapter: remembers its registers, starts up like the real chips do, and hears [air] on the channel it's tuned to. */
class FakeRealtek(val kind: Kind, private val config: Int = 0, seed: Int = 0, private val rom: ByteArray = ByteArray(1024) { -1 }) : UsbPipe {
    enum class Kind(val vendor: Int, val product: Int, val dual: Boolean, val step: Int) {
        RTL8192CU(0x0BDA, 0x8176, false, 128), RTL8188EU(0x2357, 0x010C, false, 128), RTL8192EU(0x2357, 0x0109, false, 8),
        RTL8812AU(0x0BDA, 0x8812, true, 8), RTL8821AU(0x0BDA, 0x0811, true, 8),
    }
    /** A frame that keeps coming: on which channel, how strong, and how often in a second. */
    class OnAir(val channel: Int, val dbm: Int, val perSecond: Int, val old: Boolean, val frame: ByteArray)

    val writes = ArrayList<String>()
    @Volatile var air = listOf<OnAir>()
    @Volatile var gone = false
    private val r = IntArray(65536)
    private val radio = Array(2) { IntArray(256) }
    private val radioMask = if (kind == Kind.RTL8192CU) 0x3F else 0xFF

    init {
        var x = seed
        fun next(): Int { x = x * 1664525 + 1013904223; return x ushr 8 }
        if (seed != 0) { for (i in r.indices) r[i] = next() and 0xFF; for (c in 0..1) for (i in 0..255) radio[c][i] = next() and 0xFFFFF }
        put(0x30, 0); put(0xF0, config and 0x00800000.inv())
    }

    private fun get(a: Int) = r[a] or (r[a + 1] shl 8) or (r[a + 2] shl 16) or (r[a + 3] shl 24)
    private fun put(a: Int, v: Int) { for (i in 0..3) r[a + i] = v ushr (8 * i) and 0xFF }

    /** True once the adapter would really hear something: receiver, both radio halves and the filter are on. */
    val listening get() = r[0x100] and 0x80 != 0 && r[0x02] and 0x03 == 0x03 && get(0x608) and 0x2801 == 0x2801 && !gone
    /** Nothing may ever be sent: queues on hold and no address that could make it answer someone. */
    val silent get() = r[0x522] == 0xFF && (0..5).all { r[0x610 + it] == 0 && r[0x700 + it] == 0 }
    val channel get() = radio[0][0x18] and 0xFF

    @Synchronized override fun ask(request: Int, value: Int, index: Int, length: Int): ByteArray? {
        if (request != 5 || index != 0 || gone) return null
        r[6] = r[6] or 2; r[4] = r[4] or 2; r[5] = r[5] and 3.inv()
        for (i in 0x5F8..0x5FB) r[i] = 0
        r[0x41A] = r[0x41A] or 0x30; r[0x600] = r[0x600] and 0x7F
        if (kind == Kind.RTL8192EU) r[0x226] = r[0x226] and 1.inv()
        for (c in 0..1) {
            val v = radio[c][if (kind.dual) get(0x8B0) and 0xFF else get(0x824 + c * 8) ushr 23 and radioMask]
            if (kind.dual) { put(0xD04 + c * 0x40, v); put(0xD08 + c * 0x40, v) } else { put(0x8A0 + c * 4, v); put(0x8B8 + c * 4, v) }
        }
        return ByteArray(length) { r[value + it].toByte() }
    }

    @Synchronized override fun send(request: Int, value: Int, index: Int, data: ByteArray?): Boolean {
        if (request != 5 || index != 0 || data == null || gone) return false
        writes += "W${data.size} %04x ".format(value) + data.reversed().joinToString("") { "%02x".format(it) }
        for (i in data.indices) r[value + i] = data[i].toInt() and 0xFF
        val v = if (data.size == 4) get(value) else 0
        if (value == 0x30 && data.size == 4 && v >= 0) { r[0x30] = rom[v ushr 8 and 0x3FF].toInt() and 0xFF; r[0x33] = r[0x33] or 0x80 }
        if (value == 0x1E0) r[0x1E3] = r[0x1E3] and 0x3F
        if (data.size == 4) for (c in 0..1) if (value == (if (kind.dual) 0xC90 + c * 0x200 else 0x840 + c * 4)) radio[c][v ushr 20 and radioMask] = v and 0xFFFFF
        return true
    }

    // ---- what it hears

    private var since = 0L
    private val due = HashMap<OnAir, Double>()

    /** One bundle of frames, the way the chip packs them: a header, some bytes about the signal, then the frame. */
    fun bundle(): ByteArray {
        val now = System.nanoTime()
        val gap = if (since == 0L) 0.05 else ((now - since) / 1e9).coerceAtMost(0.2)
        since = now
        if (!listening) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        for (a in air) if (a.channel == channel) {
            var n = (due[a] ?: 1.0) + a.perSecond * gap
            while (n >= 1 && out.size() < 8000) { while (out.size() % kind.step != 0) out.write(0); out.write(pack(a)); n -= 1 }
            due[a] = n.coerceAtMost(3.0)
        }
        return out.toByteArray()
    }

    fun pack(a: OnAir): ByteArray {
        val b = ByteArray(24 + 32 + a.frame.size + 4)
        fun le(at: Int, v: Int) { for (i in 0..3) b[at + i] = (v ushr (8 * i)).toByte() }
        le(0, (a.frame.size + 4) or (4 shl 16) or 0x04000000)
        le(12, if (a.old) 0 else 4) // 1 Mbit or 6 Mbit
        if (a.old) b[24 + 5] = oldLevel(a.dbm).toByte() else b[24 + 4] = ((a.dbm + 110) shl 1).toByte()
        a.frame.copyInto(b, 56)
        return b
    }
    /** The number the chip would give for this strength, found by trying them all. */
    private fun oldLevel(dbm: Int): Int = levels.getOrPut(dbm) {
        val real = WifiAdapters.driver(kind.vendor, kind.product, this, 2, false) as Realtek
        (0..255).minBy { kotlin.math.abs(real.oldStrengthForTests(it) - dbm) }
    }
    private val levels = HashMap<Int, Int>()

    override fun startReading() {}
    override fun read(into: ByteArray, timeoutMs: Int): Int {
        if (gone) throw java.io.IOException("Unplugged")
        Thread.sleep(5)
        val b = bundle(); b.copyInto(into); return b.size
    }
    override fun stopReading() {}
    override fun close() {}
}
