package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe
import java.io.IOException

/*
 * Realtek USB Wi-Fi adapters, driven straight over Android's USB port. No root and no driver in the kernel needed.
 *
 * Receive only. There is no code here that hands the adapter anything to send: the outgoing USB pipes are never opened,
 * every send queue is paused, and the adapter is given an all-zero address so it has nobody to answer for.
 *
 * What to write to which register comes from FreeBSD's rtwn(4) driver:
 *   Copyright (c) 2010 Damien Bergamini, 2014 Kevin Lo, 2015-2016 Andriy Voskoboinyk
 *   Permission to use, copy, modify, and distribute this software for any purpose with or without fee is hereby
 *   granted, provided that the above copyright notice and this permission notice appear in all copies.
 * The full terms are in resources/wifi/LICENSE.txt.
 */

/** A Wi-Fi adapter that has been switched on and listens on one channel at a time. */
interface WifiAdapter {
    val name: String
    val channels: List<Int>
    @Throws(IOException::class) fun open()
    @Throws(IOException::class) fun tune(channel: Int)
    /** Splits what came over the cable into frames. */
    fun frames(b: ByteArray, n: Int, onFrame: (AirBytes) -> Unit)
    /** Switches the radio off. Never throws: the adapter may already be gone. */
    fun close()
}

/** One frame as the adapter heard it, without its checksum. */
class AirBytes(val data: ByteArray, val from: Int, val size: Int, val rssi: Int?)

/** The long lists of start-up values, kept as text in resources/wifi. */
class ChipTables private constructor(private val rows: Map<String, List<Row>>) {
    class Row(val part: Int, val condition: IntArray, val regs: IntArray, val values: IntArray)

    /** The rows of one list, picking in each part the first one that fits this adapter. */
    fun pick(list: String, fits: (IntArray) -> Boolean): List<Row> =
        rows[list].orEmpty().groupBy { it.part }.map { (_, parts) -> parts.first { it.condition[0] == 0 || fits(it.condition) } }

    companion object {
        fun load(chip: String): ChipTables {
            val text = ChipTables::class.java.getResourceAsStream("/wifi/$chip.txt")?.use { it.readBytes().decodeToString() } ?: throw IOException("Missing data for $chip")
            val rows = LinkedHashMap<String, ArrayList<Row>>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line[0] == '#') continue
                val w = line.trim().split(' ')
                val pairs = w.drop(3).map { it.split(':') }
                rows.getOrPut(w[0]) { ArrayList() } += Row(w[1].toInt(), w[2].chunked(2).map { it.toInt(16) }.toIntArray(),
                    pairs.map { if (it.size == 2) it[0].toInt(16) else 0 }.toIntArray(), pairs.map { it.last().toLong(16).toInt() }.toIntArray())
            }
            return ChipTables(rows)
        }
    }
}

abstract class Realtek(protected val usb: UsbPipe, private val outPipes: Int) : WifiAdapter {
    protected abstract val tables: ChipTables
    protected var chains = 1
    /** The adapter reports the strength of old-style (802.11b) frames a little differently when this is set. */
    protected var strongCck = false
    protected var pages = 0
    protected var publicPages = 0
    protected var receiveBuffer = 0
    protected var filter = 0
    protected var answerTime = 0x40
    protected var romSize = 512
    protected var romLimit = 512
    protected var longHeaders = true
    private var next = 0

    // ---- registers

    private fun send(reg: Int, b: ByteArray) {
        for (i in 0 until 10) { if (usb.send(REGISTERS, reg, 0, b)) return; Thread.sleep(10) }
        throw IOException("The adapter stopped answering. Unplug it and plug it back in.")
    }
    private fun ask(reg: Int, n: Int): Int {
        for (i in 0 until 10) {
            val b = usb.ask(REGISTERS, reg, 0, n)
            if (b != null && b.size == n) { var v = 0; for (k in 0 until n) v = v or ((b[k].toInt() and 0xFF) shl (8 * k)); return v }
            Thread.sleep(10)
        }
        throw IOException("The adapter stopped answering. Unplug it and plug it back in.")
    }
    protected fun w1(reg: Int, v: Int) = send(reg, byteArrayOf(v.toByte()))
    protected fun w2(reg: Int, v: Int) = send(reg, byteArrayOf(v.toByte(), (v shr 8).toByte()))
    protected fun w4(reg: Int, v: Int) = send(reg, byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
    protected fun r1(reg: Int) = ask(reg, 1)
    protected fun r2(reg: Int) = ask(reg, 2)
    protected fun r4(reg: Int) = ask(reg, 4)
    /** Clears some bits, then sets some, and leaves the rest alone. */
    protected fun set1(reg: Int, clear: Int, set: Int) = w1(reg, r1(reg) and clear.inv() or set)
    protected fun set2(reg: Int, clear: Int, set: Int) = w2(reg, r2(reg) and clear.inv() or set)
    protected fun set4(reg: Int, clear: Int, set: Int) = w4(reg, r4(reg) and clear.inv() or set)

    protected fun waitFor(what: String, tries: Int = 5000, done: () -> Boolean) {
        for (i in 0 until tries) if (done()) return
        throw IOException("The adapter didn't $what. Unplug it and plug it back in.")
    }
    protected open fun pause(ms: Long) = Thread.sleep(ms)

    protected abstract fun readRadio(chain: Int, reg: Int): Int
    protected abstract fun writeRadio(chain: Int, reg: Int, v: Int)
    protected fun setRadio(chain: Int, reg: Int, clear: Int, set: Int) = writeRadio(chain, reg, readRadio(chain, reg) and clear.inv() or set)

    // ---- what the maker stored in the adapter

    protected fun romNext(): Int {
        if (next >= romLimit) throw IOException("The adapter's own data can't be read")
        w4(0x030, r4(0x030) and 0x7FFC00FF or (next shl 8))
        var v = 0
        waitFor("give its data", 100) { v = r4(0x030); v < 0 }
        next++
        return v and 0xFF
    }
    protected fun romAt(address: Int): Int { next = address; return romNext() }

    private fun readRom(): IntArray {
        val rom = IntArray(romSize) { 0xFF }
        w1(0x0CF, 0x69)
        try {
            r2(0x002).let { if (it and 0x1000 == 0) w2(0x002, it or 0x1000) }
            r2(0x008).let { if (it and 0x22 != 0x22) w2(0x008, it or 0x22) }
            next = 0
            // A header says which 8 bytes follow and which of them are left out. Damaged data ends the reading; what came before still counts.
            try {
                var h = romNext()
                while (h != 0xFF) {
                    var at: Int
                    if (longHeaders && h and 0x1F == 0x0F) {
                        at = h shr 5
                        h = romNext()
                        if (h and 0x0F == 0x0F) continue
                        at = (h and 0xF0 shr 1) or at
                    } else at = h shr 4
                    for (i in 0 until 4) if (h and (1 shl i) == 0) {
                        val a = at * 8 + i * 2
                        if (a + 1 >= romSize) throw IOException("Damaged data")
                        rom[a] = romNext(); rom[a + 1] = romNext()
                    }
                    h = romNext()
                }
            } finally { afterRom() }
        } finally { w1(0x0CF, 0) }
        return rom
    }
    protected open fun afterRom() {}
    protected fun IntArray.or(at: Int, default: Int) = this[at].let { if (it == 0xFF) default else it }

    // ---- start-up, in the order the chips need it

    protected abstract fun identify(config: Int)
    protected abstract fun useRom(rom: IntArray)
    protected abstract fun powerOn()
    protected abstract fun powerOff()
    protected open fun fits(condition: IntArray) = false
    protected open val macList get() = "mac"
    protected open val gainList get() = "agc"
    protected open val gainPort = 0xC78
    protected open fun pageLinks() = simplePageLinks(256)
    protected open fun morePages() {}
    protected open fun pageSize() = w1(0x104, 0x11)
    protected abstract fun interrupts()
    protected open fun timing() {
        w2(0x428, 0x100A); w2(0x63A, 0x100A); w2(0x514, 0x100A); w2(0x516, 0x100A)
        w4(0x508, 0x005EA42B); w4(0x50C, 0x0000A44F); w4(0x504, 0x005EA324); w4(0x500, 0x002FA226)
    }
    protected abstract val bundle: Int
    protected open fun bundles() = w4(0x208, r4(0x208) and 0xF0.inv() or (bundle shl 4))
    protected abstract fun receiveBundles()
    protected open fun groups() {}
    protected abstract fun baseband()
    protected abstract fun radios()
    protected open fun antenna() {}
    protected abstract fun finish()
    protected var started = false

    final override fun open() {
        usb.startReading()
        val config = r4(0x0F0)
        if (config and 0x00800000 != 0) throw IOException("This is a test version of the chip, which the app doesn't know")
        identify(config)
        useRom(readRom())
        powerOn()
        val quiet: () -> Unit = { w1(0x522, 0xFF) }
        for (r in tables.pick(macList, ::fits)) for (i in r.regs.indices) w1(r.regs[i], r.values[i])
        memory()
        set1(0x20D, 0, 0x02)
        w1(0x60F, 4) // 32 bytes about the signal come with every frame
        interrupts()
        set1(0x102, 0x03, 0); set1(0x102, 0x0C, 0) // belongs to no network
        // Everything that management frames and data frames carry in their headers. Damaged frames and acknowledgements stay out.
        w4(0x620, -1); w4(0x624, -1)
        w2(0x6A0, 0xFFFF); w2(0x6A2, 0); w2(0x6A4, 0xFFFF)
        w4(0x608, filter or 0xF000780D.toInt())
        w2(0x42A, 0x3030)
        timing()
        set1(0x420, 0, 0x80)
        w1(0x640, answerTime)
        bundles(); receiveBundles()
        w1(0x550, 0x10); w1(0x551, 0x10); w2(0x540, 0x6404); w1(0x558, 0x05); w1(0x559, 0x02); w2(0x510, 0x660F)
        groups()
        set1(0x100, 0, 0xC0)
        baseband(); radios()
        change(channels.first(), true)
        w4(0x670, 0xC0000000.toInt()) // no keys: nothing is ever decrypted
        w2(0x680, 0)
        antenna()
        w1(0x423, 0xFF); w4(0x4CC, 0x0201FFFF); w1(0x652, 0)
        set1(0x040, 0x20, 0)
        for (i in 0 until 8) { w1(0x430 + i, i + 1); w1(0x438 + i, i + 1) }
        finish()
        // From here on it only listens: no address of its own, and every send queue on hold.
        w4(0x610, 0); w2(0x614, 0); w4(0x700, 0); w2(0x704, 0)
        quiet()
        started = true
    }

    final override fun tune(channel: Int) = change(channel, false)
    protected abstract fun change(channel: Int, first: Boolean)

    final override fun close() { runCatching { powerOff() } }

    protected fun link(page: Int, next: Int) {
        w4(0x1E0, 0x40000000 or (page shl 8) or next)
        waitFor("set up its memory", 20) { r4(0x1E0) ushr 30 == 0 }
    }
    protected fun simplePageLinks(count: Int) {
        for (i in 0 until pages) link(i, i + 1)
        link(pages, 0xFF)
        for (i in pages + 1 until count - 1) link(i, i + 1)
        link(count - 1, pages + 1)
    }

    /** Divides the adapter's memory. The sending part gets its usual share, though nothing ever goes in it. */
    private fun memory() {
        pageLinks()
        val queues = outPipes.coerceIn(1, 3)
        val each = (pages - publicPages) / queues
        val high = each + (pages - publicPages) % queues
        w1(0x214, if (queues > 1) each else 0)
        w4(0x200, 0x80000000.toInt() or (publicPages shl 16) or ((if (queues > 2) each else 0) shl 8) or high)
        for (r in intArrayOf(0x424, 0x425, 0x45D, 0x114, 0x209)) w1(r, pages + 1)
        morePages()
        w2(0x10C, when (queues) { 1 -> 0xFFF0; 2 -> 0xFAF0; else -> 0xF5B0 })
        w2(0x116, receiveBuffer - 1)
        pageSize()
    }

    protected fun loadBaseband() {
        for (r in tables.pick("bb", ::fits)) for (i in r.regs.indices) w4(r.regs[i], r.values[i])
    }
    protected fun loadGain() { for (r in tables.pick(gainList, ::fits)) for (v in r.values) w4(gainPort, v) }
    protected fun loadRadio(chain: Int) {
        for (r in tables.pick("rf$chain", ::fits)) for (i in r.regs.indices)
            if (r.regs[i] > 0xF8) pause(r.values[i] / 1000L) else writeRadio(chain, r.regs[i], r.values[i])
    }

    // ---- shared by the RTL8188, RTL8192 and their relatives

    protected fun oldRead(chain: Int, reg: Int): Int {
        val first = r4(0x824)
        val own = if (chain == 0) first else r4(0x824 + chain * 8)
        w4(0x824, first and Int.MAX_VALUE)
        w4(0x824 + chain * 8, own and 0x7F800000.inv() or (reg shl 23) or Int.MIN_VALUE)
        pause(1)
        w4(0x824, first or Int.MIN_VALUE)
        return r4((if (r4(0x820 + chain * 8) and 0x100 != 0) 0x8B8 else 0x8A0) + chain * 4) and 0xFFFFF
    }

    protected fun oldRadios(channelSetting: IntArray) {
        for (c in 0 until chains) {
            val type = r4(0x870) ushr (c % 2 * 16) and 0x10
            set4(0x860 + c * 4, 0, 0x100000); set4(0x860 + c * 4, 0, 0x10)
            set4(0x824 + c * 8, 0x400, 0); set4(0x824 + c * 8, 0x800, 0)
            loadRadio(c)
            restoreRadioSwitch(c, type)
            channelSetting[c] = readRadio(c, 0x18)
        }
    }
    protected open fun restoreRadioSwitch(chain: Int, type: Int) { val off = chain % 2 * 16; set4(0x870, 0x10 shl off, type shl off) }

    /** Lets the chip find its own middle. This happens inside the chip, with sending on hold. */
    protected fun settleOscillator() {
        val mode = r1(0xD03)
        if (mode and 0x70 != 0) w1(0xD03, mode and 0x70.inv()) else w1(0x522, 0xFF)
        setRadio(0, 0x18, 0, 0x8000)
        pause(100)
        if (mode and 0x70 != 0) w1(0xD03, mode)
    }

    /** Signal strength in dBm from the RTL8188E and everything after it. */
    protected fun newStrength(b: ByteArray, at: Int, old: Boolean): Int {
        if (!old) return (b[at + 4].toInt() ushr 1 and 0x7F) - 110
        val r = b[at + 5].toInt() and 0xFF
        val fine = r and 0x1F
        return 6 - 2 * fine + when (r ushr 5) {
            7 -> return if (fine > 27) -94 else -40 - 2 * fine
            6 -> -44; 5 -> -28; 4 -> -22; 3 -> -10
            2 -> if (strongCck) -2 else 4
            1 -> 8; else -> 14
        }
    }

    // ---- frames

    protected abstract val step: Int
    protected abstract fun isReport(b: ByteArray, at: Int): Boolean
    protected abstract fun strength(b: ByteArray, at: Int, old: Boolean): Int
    protected open val rateMask = 0x7F
    internal fun oldStrengthForTests(level: Int) = strength(ByteArray(32).also { it[5] = level.toByte() }, 0, true)

    final override fun frames(b: ByteArray, n: Int, onFrame: (AirBytes) -> Unit) {
        var at = 0
        while (at + HEADER <= n) {
            val w0 = le(b, at)
            val size = w0 and 0x3FFF
            if (size == 0) return
            val info = (w0 ushr 16 and 15) * 8
            val shift = w0 ushr 24 and 3
            val total = HEADER + info + size
            if (at + total > n) return
            val damaged = w0 and 0xC000 != 0
            if (!damaged && !isReport(b, at) && size >= 14 + shift) {
                val old = le(b, at + 12) and rateMask < 4
                // The adapter says how strong it was only for the first frame of a burst.
                val rssi = if (w0 and 0x04000000 != 0 && info >= 28) strength(b, at + HEADER + shift, old).takeIf { it in -110..0 } else null
                onFrame(AirBytes(b, at + HEADER + info + shift, size - shift - 4, rssi))
            }
            at += (total + step - 1) / step * step
        }
    }

    companion object {
        private const val REGISTERS = 5
        const val HEADER = 24
        internal fun le(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or (b[i + 1].toInt() and 0xFF shl 8) or (b[i + 2].toInt() and 0xFF shl 16) or (b[i + 3].toInt() shl 24)

        // US channels first. 12 to 14 aren't used in the US, but cheap imported gear sometimes is on them.
        internal val LOW = (1..14).toList()
        internal val HIGH = listOf(36, 40, 44, 48, 52, 56, 60, 64, 100, 104, 108, 112, 116, 120, 124, 128, 132, 136, 140, 144, 149, 153, 157, 161, 165)
    }
}
