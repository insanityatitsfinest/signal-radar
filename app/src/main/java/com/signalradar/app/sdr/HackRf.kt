package com.signalradar.app.sdr

import java.io.IOException

/** The USB cable, as the code for each gadget sees it. Tests put a pretend gadget on the other end. */
interface UsbPipe {
    /** Hands the device a setting. False when it refuses. */
    fun send(request: Int, value: Int, index: Int, data: ByteArray? = null): Boolean
    /** Asks the device for something. Null when it refuses. */
    fun ask(request: Int, value: Int, index: Int, length: Int): ByteArray?
    fun startReading()
    /** Fills [into] with radio data and returns how many bytes came. 0 means nothing came in time. */
    @Throws(IOException::class) fun read(into: ByteArray, timeoutMs: Int): Int
    fun stopReading()
    fun close()

    // Only some Wi-Fi adapters need these: they run a small program of their own, which has to be handed over and spoken to.
    /** Like [send], with the other kind of request that a USB device can know. */
    fun sendClass(request: Int, value: Int, index: Int, data: ByteArray): Boolean = false
    fun command(data: ByteArray, timeoutMs: Int): Boolean = false
    /** The adapter's answer to a command. 0 means none came in time. */
    @Throws(IOException::class) fun answer(into: ByteArray, timeoutMs: Int): Int = 0
}

/**
 * Talks to a HackRF One. It can only listen: the modes it knows are off, receive and sweep.
 *
 * Request numbers and layouts come from Great Scott Gadgets' libhackrf (BSD licence); this is a separate
 * implementation and holds none of its code.
 */
class HackRf(private val usb: UsbPipe, private val apiVersion: Int) {
    var firmware = "unknown"; private set
    var board = "HackRF"; private set
    val canSweep get() = apiVersion >= 0x0104
    /** Total gain in dB, so levels stay comparable when the sensitivity changes. */
    var gain = 0; private set

    @Throws(IOException::class) fun open() {
        val id = usb.ask(BOARD_ID, 0, 0, 1)?.firstOrNull()?.toInt()?.and(0xFF) ?: throw IOException("It didn't answer")
        board = BOARDS[id] ?: "HackRF"
        firmware = usb.ask(VERSION, 0, 0, 255)?.toString(Charsets.US_ASCII)?.trimEnd('\u0000')?.trim()?.ifEmpty { null } ?: "unknown"
        need(usb.send(MODE, OFF, 0), "switch to standby")
        // The antenna socket can carry power for special antennas, which would harm some ordinary ones. Always off.
        usb.send(ANTENNA_POWER, 0, 0)
    }

    /** [lna] 0 to 40 in steps of 8, [vga] 0 to 62 in steps of 2, [amp] is the extra booster at the antenna. */
    @Throws(IOException::class) fun setGain(lna: Int, vga: Int, amp: Boolean) {
        val l = lna.coerceIn(0, 40) / 8 * 8
        val v = vga.coerceIn(0, 62) / 2 * 2
        need(usb.send(AMP, if (amp) 1 else 0, 0), "set the booster")
        need(usb.ask(LNA_GAIN, 0, l, 1)?.firstOrNull()?.toInt() == 1, "set the sensitivity")
        need(usb.ask(VGA_GAIN, 0, v, 1)?.firstOrNull()?.toInt() == 1, "set the sensitivity")
        gain = l + v + if (amp) 11 else 0
    }

    /** Runs over [ranges] (in MHz, whole numbers of 20 MHz) again and again. Read the result with [SweepReader]. */
    @Throws(IOException::class) fun sweep(ranges: List<Span>) {
        require(ranges.size in 1..10 && ranges.all { (it.to - it.from) % 20 == 0 && it.from >= 0 && it.to in it.from + 20..7250 })
        if (!canSweep) throw IOException("Its firmware is too old to sweep. Update the HackRF's firmware first.")
        rate(SWEEP_RATE)
        need(usb.send(FILTER, SWEEP_FILTER and 0xFFFF, SWEEP_FILTER ushr 16), "set the filter")
        val b = ByteArray(9 + ranges.size * 4)
        le(b, 0, SWEEP_RATE); le(b, 4, SWEEP_OFFSET); b[8] = 1 // 1 = each step is taken in two halves, which keeps the middle of the picture clean
        ranges.forEachIndexed { i, r ->
            b[9 + i * 4] = r.from.toByte(); b[10 + i * 4] = (r.from shr 8).toByte()
            b[11 + i * 4] = r.to.toByte(); b[12 + i * 4] = (r.to shr 8).toByte()
        }
        need(usb.send(SWEEP_SETUP, BLOCK and 0xFFFF, BLOCK ushr 16, b), "set up the sweep")
        need(usb.send(MODE, SWEEP, 0), "start the sweep")
        usb.startReading()
    }

    /** Stays on one frequency. */
    @Throws(IOException::class) fun listen(centreHz: Long, sampleRate: Int) {
        rate(sampleRate)
        val f = FILTERS.lastOrNull { it <= sampleRate * 3L / 4 } ?: FILTERS.first()
        need(usb.send(FILTER, f and 0xFFFF, f ushr 16), "set the filter")
        val b = ByteArray(8)
        le(b, 0, (centreHz / 1_000_000).toInt()); le(b, 4, (centreHz % 1_000_000).toInt())
        need(usb.send(FREQUENCY, 0, 0, b), "tune in")
        need(usb.send(MODE, RECEIVE, 0), "start listening")
        usb.startReading()
    }

    @Throws(IOException::class) fun read(into: ByteArray, timeoutMs: Int = 1000) = usb.read(into, timeoutMs)

    fun stop() {
        usb.stopReading()
        usb.send(MODE, OFF, 0)
    }

    fun close() {
        runCatching { stop() }
        runCatching { usb.send(AMP, 0, 0) }
        usb.close()
    }

    private fun rate(hz: Int) {
        val b = ByteArray(8); le(b, 0, hz); le(b, 4, 1)
        need(usb.send(SAMPLE_RATE, 0, 0, b), "set the speed")
    }

    private fun need(ok: Boolean, what: String) { if (!ok) throw IOException("The HackRF wouldn't $what") }
    private fun le(b: ByteArray, at: Int, v: Int) { for (i in 0..3) b[at + i] = (v ushr (8 * i)).toByte() }

    companion object {
        const val VENDOR = 0x1D50
        const val PRODUCT = 0x6089
        const val BLOCK = 16384
        const val SWEEP_RATE = 20_000_000
        const val SWEEP_OFFSET = 7_500_000
        private const val SWEEP_FILTER = 15_000_000

        internal const val MODE = 1
        internal const val SAMPLE_RATE = 6
        internal const val FILTER = 7
        internal const val BOARD_ID = 14
        internal const val VERSION = 15
        internal const val FREQUENCY = 16
        internal const val AMP = 17
        internal const val LNA_GAIN = 19
        internal const val VGA_GAIN = 20
        internal const val ANTENNA_POWER = 23
        internal const val SWEEP_SETUP = 26
        internal const val OFF = 0
        internal const val RECEIVE = 1
        internal const val SWEEP = 5

        private val BOARDS = mapOf(1 to "Jawbreaker", 2 to "HackRF One", 3 to "rad1o", 4 to "HackRF One", 5 to "HackRF Pro")
        /** The widths its built-in filter can be set to. */
        private val FILTERS = listOf(1_750_000, 2_500_000, 3_500_000, 5_000_000, 5_500_000, 6_000_000, 7_000_000, 8_000_000,
            9_000_000, 10_000_000, 12_000_000, 14_000_000, 15_000_000, 20_000_000, 24_000_000, 28_000_000)
    }
}

/** A stretch of frequencies in MHz. */
data class Span(val from: Int, val to: Int) {
    companion object {
        /** The smallest stretch the sweep can do that holds [from] to [to]. */
        fun around(from: Int, to: Int): Span {
            val steps = maxOf(1, (to - from + 19) / 20)
            val start = from.coerceIn(0, 6000 - 20)
            return Span(start, start + minOf(steps, (6000 - start) / 20) * 20)
        }
    }
}
