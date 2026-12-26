package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe
import java.io.IOException

/**
 * MediaTek MT7612U adapters (Alfa AWUS036ACM and many others), driven straight over Android's USB port.
 * No root and no driver in the kernel needed. The MT7632U is the same chip with Bluetooth added.
 *
 * Receive only. There is no code here that hands the adapter a frame to send: the only outgoing pipe the app opens is
 * the one for the chip's own commands. Its automatic answers are switched off, it has an all-zero address, and the
 * tuning steps that are only about sending are left out.
 *
 * What to write to which register comes from the Linux mt76 driver (BSD-3-Clause-Clear):
 *   Copyright (C) 2016 Felix Fietkau, 2018 Lorenzo Bianconi, 2018 Stanislaw Gruszka
 * The program that runs inside the chip is MediaTek's, unchanged. Both licences are in resources/wifi/LICENSE.txt.
 */
class Mt7612u(private val usb: UsbPipe) : WifiAdapter {
    override var name = "MT7612U"; private set
    override var channels = Realtek.LOW + Realtek.HIGH; private set
    private var chip = 0
    private var revision = 0
    private val rom = ByteArray(512)
    private var sequence = 0
    private val answer = ByteArray(1024)
    private val drain = ByteArray(16384)
    private var settled = false
    private val offset = IntArray(2)
    private var amplifier = 0

    // ---- registers. Those with CFG added belong to the chip's outer part.

    private fun w(reg: Int, v: Int) = write(if (reg and CFG != 0) 0x46 else 0x06, reg and CFG.inv(), le(v))
    private fun write(request: Int, reg: Int, b: ByteArray) {
        for (i in 0 until 10) { if (usb.send(request, reg ushr 16, reg and 0xFFFF, b)) return; Thread.sleep(5) }
        throw IOException(SILENT)
    }
    private fun r(reg: Int) = read(if (reg and CFG != 0) 0x47 else 0x07, reg and CFG.inv())
    private fun read(request: Int, reg: Int): Int {
        for (i in 0 until 10) {
            val b = usb.ask(request, reg ushr 16, reg and 0xFFFF, 4)
            if (b != null && b.size == 4) return Realtek.le(b, 0)
            Thread.sleep(5)
        }
        throw IOException(SILENT)
    }
    /** Clears some bits, then sets some, and leaves the rest alone. */
    private fun set(reg: Int, clear: Int, set: Int) = w(reg, r(reg) and clear.inv() or set)
    private fun half(request: Int, reg: Int, v: Int) {
        for ((at, part) in listOf(reg to (v and 0xFFFF), reg + 2 to (v ushr 16))) {
            var ok = false
            for (i in 0 until 10) { ok = usb.send(request, part, at); if (ok) break; Thread.sleep(5) }
            if (!ok) throw IOException(SILENT)
        }
    }
    private fun until(ms: Int, done: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000L
        while (true) { if (done()) return true; if (System.nanoTime() > end) return false; Thread.sleep(1) }
    }
    private fun need(ok: Boolean, what: String) { if (!ok) throw IOException("The adapter didn't $what. Unplug it and plug it back in.") }

    // ---- what the maker stored in the adapter

    private fun word(at: Int) = (rom[at].toInt() and 0xFF) or (rom[at + 1].toInt() and 0xFF shl 8)
    private fun known(b: Int) = b and 0xFF != 0 && b and 0xFF != 0xFF
    /** In this chip's data a set top bit means plus. */
    private fun signed(v: Int, bits: Int) = (v and (1 shl bits - 1) - 1).let { if (v and (1 shl bits - 1) != 0) it else -it }

    private fun low(channel: Int) = channel <= 14
    private fun readGain(channel: Int): Int {
        val near = word(0x44) ushr 8
        val lna = intArrayOf(near, (word(0x48) ushr 8).let { if (known(it)) it else near }, (word(0x4C) ushr 8).let { if (known(it)) it else near })
        val offsets = word(if (low(channel)) 0x46 else 0x4A)
        for (i in 0..1) { val b = offsets ushr 8 * i and 0xFF; offset[i] = if (known(b) && b and 0x80 != 0) signed(b, 7) else 0 }
        val ownBooster = word(0x36) and (if (low(channel)) 0x04 else 0x08) == 0
        val gain = when { !ownBooster -> 0; low(channel) -> word(0x44) and 0xFF; channel <= 64 -> lna[0]; channel <= 128 -> lna[1]; else -> lna[2] }
        amplifier = signed(if (gain == 0xFF) 0 else gain, 8)
        return (word(0x44) and 0xFF) or (lna[0] shl 8) or (lna[1] shl 16) or (lna[2] shl 24)
    }

    // ---- the program inside the chip

    private fun upload(b: ByteArray, from: Int, size: Int, piece: Int, address: Int) {
        var at = 0
        while (at < size) {
            val n = minOf(size - at, piece - 8)
            val padded = (n + 3) / 4 * 4
            val packet = ByteArray(padded + 8)
            le(n or (2 shl 27) or (1 shl 30)).copyInto(packet)
            b.copyInto(packet, 4, from + at, from + at + n)
            half(0x42, 0x230, address + at)
            half(0x42, 0x234, padded shl 16)
            if (!usb.command(packet, 1000)) throw IOException(STUCK)
            w(0x09A8, r(0x09A8) + 1)
            at += n
            Thread.sleep(5)
        }
    }
    private fun prepareUpload(first: Boolean) {
        val pipes = { w(CFG or 0x9018, 0x00C00020) }
        if (first) pipes()
        usb.send(0x01, 0x01, 0) // restarts the chip's own processor
        Thread.sleep(5)
        if (!first) pipes()
        w(0x0800, 1); w(0x09A0, 0x400230); w(0x09A4, 1); w(0x09C4, 0x44); w(0x0A6C, 3)
    }
    private fun loadPatch() {
        val shared = chip != 0x7612
        if (shared) need(until(600) { r(0x07BC) and 1 == 1 }, "get ready")
        val (reg, bit) = if (revision >= 0x22) 0x0708 to 1 else 0x0730 to 2
        if (shared && r(reg) and bit != 0) return
        try {
            val b = file("mt7662_rom_patch.bin")
            prepareUpload(true)
            upload(b, 30, b.size - 30, 2048, 0x90000)
            usb.sendClass(0x01, 0x12, 0, hex("6ffc080120040000000900"))
            usb.sendClass(0x01, 0x12, 0, hex("6ffc050107010004"))
            Thread.sleep(20)
            if (!until(100) { r(reg) and bit != 0 }) throw IOException(STUCK)
        } finally { if (shared) w(0x07BC, 1) }
    }
    private fun loadProgram() {
        val b = file("mt7662.bin")
        val code = Realtek.le(b, 0); val data = Realtek.le(b, 4)
        if (b.size != 32 + code + data) throw IOException("The app's copy of the adapter's program is damaged. Install the app again.")
        prepareUpload(false)
        upload(b, 32, code, 0x3900, 0x80000)
        upload(b, 32 + code, data, 0x3900, if (revision >= 0x22) 0x110800 else 0x110000)
        usb.send(0x01, 0x12, 0) // starts it
        if (!until(200) { r(0x0730) and 1 == 1 }) throw IOException(STUCK)
        set(0x0730, 0, 2)
        w(0x0800, 1)
    }
    private fun loadAll() {
        for (attempt in 1..3) try { loadPatch(); loadProgram(); return } catch (e: IOException) {
            if (e.message != STUCK || attempt == 3) throw e
            // An app that was stopped halfway can leave the adapter's command pipe full. Emptying it, or just a few seconds, gets it going again.
            set(CFG or 0x9018, 0, 1 shl 19); set(CFG or 0x9018, 1 shl 19, 0)
            Thread.sleep(3000)
        }
    }
    private fun file(name: String) = Mt7612u::class.java.getResourceAsStream("/wifi/firmware/$name")?.use { it.readBytes() } ?: throw IOException("The app's copy of the adapter's program is missing. Install the app again.")

    private fun tell(command: Int, data: ByteArray, wait: Boolean = true) {
        var seq = 0
        if (wait) { sequence = sequence % 15 + 1; seq = sequence }
        val packet = ByteArray(data.size + 8)
        le(data.size or (seq shl 16) or (command shl 20) or (2 shl 27) or (1 shl 30)).copyInto(packet)
        data.copyInto(packet, 4)
        if (!usb.command(packet, 500)) throw IOException(SILENT)
        if (!wait) return
        for (i in 0 until 10) {
            val n = usb.answer(answer, 300)
            // An old answer that came late is skipped.
            if (n >= 4 && Realtek.le(answer, 0).let { it ushr 16 and 15 == seq && it ushr 20 and 15 == 0 }) return
        }
        throw IOException(SILENT)
    }
    private fun calibrate(what: Int, value: Int) = tell(31, le(what) + le(value))

    // ---- start-up

    override fun open() {
        revision = r(0); chip = revision ushr 16; revision = revision and 0xFFFF
        if (chip !in CHIPS) throw IOException("There's a different chip inside (%04X), which the app can't use.".format(chip))
        name = "MT%04XU".format(chip)
        for (i in rom.indices step 4) le(read(0x09, i)).copyInto(rom, i)
        channels = when (word(0x34) ushr 12 and 3) { 1 -> Realtek.LOW; 2 -> Realtek.HIGH; else -> Realtek.LOW + Realtek.HIGH }
        // Someone has to be reading before the receiver is on. Otherwise the chip locks up until it's unplugged.
        usb.startReading()

        var on = r(0x0080) and 0x20.inv()
        if (on and 1 != 0) { w(0x0080, on or 4); on = on and 4.inv() }
        w(0x0080, on)
        set(0x0080, 0, 3)
        powerOn()
        need(awake(), "wake up")
        loadAll()
        need(until(100) { r(0x0208) and 0x0A == 0 }, "get ready")
        need(awake(), "wake up")
        // One frame at a time over the cable.
        set(CFG or 0x9018, 0x00200000, 0x00C40000)
        tell(1, le(1) + le(1), false)
        tell(20, le(0x31) + le(0), false) // radio on
        setUp()
        need(until(100) { r(0x1200) and 3 == 0 }, "settle down")
        // No partners and no keys: nothing is ever decrypted.
        val zero8 = ByteArray(8); val zero32 = ByteArray(32)
        for (i in 0 until 256) { w(0xA800 + 4 * i, 0); if (i < 128) write(0x06, 0x1800 + 8 * i, zero8) }
        for (n in 0 until 16) for (k in 0 until 4) {
            val far = n >= 8
            set((if (far) 0xB3F0 else 0xB000) + n % 8 / 2 * 4, 15 shl 4 * (k + 4 * (n and 1)), 0)
            write(0x06, (if (far) 0xB400 else 0xAC00) + (4 * (n % 8) + k) * 32, zero32)
        }
        set(0x1114, 0x190000, 0); w(0x108C, 0xFFFF) // never a beacon
        set(0x02A4, 0xFF, 0x1E)
        w(0x1340, 0x583F)
        tell(2, le(2) + le(Int.MIN_VALUE or (word(0x34) ushr 8) or (word(0x36) and 0xFF shl 8)))
        set(0x2300, 0x10, 0x08) // both antennas
        halt()
        // Everything that carries an address, also when it's for someone else. Damaged frames and acknowledgements stay out.
        w(0x1400, 0x15F93)
        settled = false
    }

    private fun awake() = until(500) { val v = r(0x1000); v != 0 && v != -1 }

    private fun powerOn() {
        val power = CFG or 0x148
        set(power, 0, 1)
        until(20) { r(power) and 0x10003000 == 0x10003000 }
        set(power, 0x7F0000, 0); set(power, 0x0F000000, 0); set(power, 0, 0x0F000000); set(power, 0xFFF, 0)
        set(CFG or 0x1204, 8, 0)
        set(CFG or 0x80, 0, 1)
        set(CFG or 0x64, 0x40000, 0)
        val radio = CFG or 0x130
        for (shift in intArrayOf(0, 8)) {
            set(radio, 0, 1 shl shift); set(radio, 0, 0x3A shl shift); set(radio, 4 shl shift, 0)
            set(radio, 0, 0x10001)
            set(CFG or 0x1C, 0xFF, 0); set(CFG or 0x1C, 0, 0x30)
            w(CFG or 0x14, 0x484F)
            set(radio, 0, 0x20000)
            Thread.sleep(1)
            set(radio, 0x10000, 0)
            Thread.sleep(1)
            set(CFG or 0x14C, 0, 0x180000)
            set(0x0530, 0, 0xF)
        }
    }

    private fun setUp() {
        w(0x0208, 0x30); w(0x0408, 0xEFEF3F1F.toInt()); w(0x040C, 0xFEBF)
        for (i in START.indices step 2) w(START[i], START[i + 1])
        w(0x1350, 0x1020)
        w(0x1404, 0x12) // no automatic answers
        w(0x1018, 0x2F00); w(0x0214, 0x2273); w(0x0218, 0x2344); w(0x021C, 0x34AA)
        set(0x1004, 3, 0)
        if (chip == 0x7612) set(0x0040, 1, 0)
        set(0x141C, 0, 0xF000)
        set(0x13C0, Int.MIN_VALUE, 0)
        // How far the crystal of this very adapter is off
        val fine = word(0x9E)
        val shift = when { fine and 0xFF == 0xFF -> 0; fine and 0x80 != 0 -> -(fine and 0x7F); else -> fine and 0x7F }
        val crystal = (fine ushr 8).let { if (known(it)) it else (word(0x3A) and 0xFF).let { b -> if (known(b)) b else 0x14 } } and 0x7F
        set(CFG or 0x114, 0x7F00, (crystal + shift shl 8) and 0x7F00)
        set(CFG or 0x118, 0, 0x7F00)
        w(0x0504, 0x06000000); w(0x050C, 0x08800000); Thread.sleep(5); w(0x0504, 0)
        set(0x1100, 0xFF00, 0x0D00); set(0x1104, 0x0F00, 0x0100)
        set(0x080C, 0x10, 0)
        when (word(0x42) ushr 9 and 3) { 0 -> w(0x011C, 0x5C1FEE80); 1 -> w(0x011C, 0x5C1FEED0) }
        w(0x1008, 0); w(0x100C, 0x00FF0000) // no address of its own
        w(0x1010, 0); w(0x1014, 0)
        for (i in 0 until 16) w(0x1090 + 4 * i, 0)
    }

    /** Receiver off, then waits until the chip is really quiet. */
    private fun halt() {
        set(0x1340, 0x100000, 0); set(0x1608, 2, 0)
        w(0x1004, 0)
        until(20) { r(0x1200) and 3 == 0 && r(0x2130) == 0 }
    }

    override fun tune(channel: Int) {
        halt()
        // What still came in belongs to the last channel.
        while (usb.read(drain, 1) > 0) Unit
        val gain = readGain(channel)
        set(0x132C, if (low(channel)) 2 else 4, if (low(channel)) 4 else 2); set(0x132C, 1, 0)
        // 20 MHz wide: every network announces itself in that width.
        set(0x2004, 0x18, 0); set(0x2300, 0x7000, 0x1000); set(0x2300, 0x300, 0); set(0x2700, 3, 0)
        set(0x141C, 0xFFF, 0x1E4)
        val to = byteArrayOf(channel.toByte(), 1, 0, 0, 2, 2, 0, 0)
        tell(30, to)
        Thread.sleep(5)
        tell(30, to.also { it[6] = 0xE0.toByte() })
        tell(3, le(Int.MIN_VALUE or channel) + le(gain))
        if (revision >= 0x22) set(0x2934, 0, 0x400)
        if (!settled && rom[0x138] != 0xFF.toByte()) calibrate(1, 0)
        calibrate(3, channel)
        if (!settled) calibrate(4, 0)
        w(0x23F4, 0xFF64A4E2.toInt()); w(0x231C, 0x08081010); w(0x232C, 0x404); w(0x2308, 0x7070)
        w(0x1340, 0x04101B3F)
        set(0x2610, 0, 0x2000000); set(0x2934, 0, 0x100)
        settled = true
        w(0x1004, 0x0C)
    }

    // ---- frames

    override fun frames(b: ByteArray, n: Int, onFrame: (AirBytes) -> Unit) {
        if (n < 40) return
        val length = (b[0].toInt() and 0xFF) or (b[1].toInt() and 0xFF shl 8)
        if (length == 0 || length + 4 > n || length and 3 != 0) return
        val info = Realtek.le(b, 4)
        val size = Realtek.le(b, 8) ushr 16 and 0x3FFF
        val pad = if (info and 0x4000 != 0) 2 else 0
        if (info and 0x100 != 0 || size < 10 || size + pad > length - 32) return
        // Of a burst, only the last frame says how strong it was.
        val rssi = if (info and 0x8000 != 0 && info and 0x2000 == 0) null
            else maxOf(b[16] + offset[0], b[17] + offset[1]).minus(amplifier).takeIf { it in -110..0 }
        // After a long header the chip leaves two empty bytes. Those headers belong to data frames, of which the app only reads the header's start.
        onFrame(AirBytes(b, 36, if (pad != 0) minOf(size, 24) else size, rssi))
    }

    override fun close() {
        // First the receiver, and only then the reading: see open().
        runCatching { halt(); for (i in 0 until 50) if (usb.read(drain, 20) == 0) break }
    }

    private companion object {
        const val CFG = 1 shl 30
        const val SILENT = "The adapter stopped answering. Unplug it and plug it back in."
        const val STUCK = "The adapter didn't start. Unplug it, wait a few seconds and plug it back in."
        val CHIPS = setOf(0x7612, 0x7632, 0x7662, 0x7602)
        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        /** Register, value, register, value. */
        val START = intArrayOf(
            0x0400, 0x00080C00, 0x0404, 0x1EFEBCFF, 0x0800, 0x00000001, 0x1004, 0x00000000, 0x1018, 0x003E3F00, 0x1030, 0xAAA99887.toInt(),
            0x1034, 0x000000AA, 0x1100, 0x33A40D0A, 0x1104, 0x00000209, 0x1118, 0x00422010, 0x1204, 0x00000000, 0x1238, 0x001700C8,
            0x1330, 0x00101001, 0x1334, 0x00010000, 0x1338, 0x00000000, 0x1340, 0x0400583F, 0x1344, 0x00FFFF20, 0x1348, 0x000A2290,
            0x134C, 0x47F01F0F, 0x1380, 0x002C00DC, 0x13E0, 0xE3F42004.toInt(), 0x13E4, 0xE3F42084.toInt(), 0x13E8, 0xE3F42104.toInt(), 0x13EC, 0x00060FFF,
            0x1400, 0x00015F97, 0x1408, 0x0000017F, 0x140C, 0x00004003, 0x150C, 0x00000003, 0x1608, 0x00000002, 0x0A44, 0x00000000,
            0x0260, 0x00000000, 0x0250, 0x00000000, 0x120C, 0x00000000, 0x1264, 0x00000000, 0x13C0, 0x00000000, 0x13C8, 0x00000000,
            0x1314, 0x3A3A3A3A, 0x1318, 0x3A3A3A3A, 0x131C, 0x3A3A3A3A, 0x1320, 0x3A3A3A3A, 0x1324, 0x3A3A3A3A, 0x13D4, 0x3A3A3A3A,
            0x13D8, 0x0000003A, 0x13DC, 0x0000003A, 0x0024, 0x0000D000, 0x0A38, 0x0000000A, 0x0824, 0x60401C18, 0x0210, 0x94FF0000.toInt(),
            0x1478, 0x00000004, 0x1384, 0x00001818, 0x1358, 0xEDCBA980.toInt(), 0x1648, 0x00830083, 0x1410, 0x000001FF, 0x1350, 0x00001020,
            0x1364, 0x07F40003, 0x1368, 0x07F42004, 0x136C, 0x01752004, 0x1370, 0x03F52084, 0x1374, 0x01752004, 0x1378, 0x03F52084,
        )
    }
}
