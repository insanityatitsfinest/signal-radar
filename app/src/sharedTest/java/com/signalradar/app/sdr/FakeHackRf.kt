package com.signalradar.app.sdr

import java.io.IOException
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Something on the air. [level] is the strength in dB with the HackRF's gain taken off, like the app counts it. */
class OnAir(
    val hz: Long, val level: Float, val kind: Kind = Kind.TONE, val widthHz: Int = 0,
    /** Seconds on out of every [every] seconds. */
    val on: Double = 1.0, val every: Double = 0.0, @Volatile var there: Boolean = true,
) {
    enum class Kind { TONE, NOISE, NTSC, PAL }
    fun isOn(t: Double) = there && (every == 0.0 || t % every < on)

    private val shapes = HashMap<Pair<Int, Long>, FloatArray>()
    /** Wide signals come with the HackRF's own filter already applied, so the tuned offset is part of the shape. */
    val wide get() = widthHz >= 1_000_000

    /** Its waveform as I and Q pairs. For wide ones that's as heard [off] Hz away from the tuned frequency. */
    fun wave(rate: Int, off: Long): FloatArray = shapes.getOrPut(rate to if (wide) off else 0L) {
        val r = Random(hz)
        when (kind) {
            Kind.TONE -> if (widthHz == 0) floatArrayOf(1f, 0f) else fm(rate, 1 shl 17) { t -> widthHz / 2.0 * sin(2 * PI * 1000 * t) }
            Kind.NOISE -> { // a dense digital signal: a comb of tones with random phases, flat over its width
                val n = 1 shl 14; val out = FloatArray(2 * n)
                val step = rate.toDouble() / n; val mid = Math.round(off / step).toInt(); val half = (widthHz / 2 / step).toInt()
                val tones = (-half..half step 4).map { mid + it + r.nextInt(4) to r.nextDouble() * 2 * PI }
                val s = 1f / kotlin.math.sqrt(tones.size.toFloat())
                val wave = FloatArray(n) { cos(2 * PI * it / n).toFloat() }
                for ((k, p) in tones) {
                    val g = s * filter(k * step, rate); if (abs(k) >= n / 2 || g < 0.001f) continue
                    var at = (p / (2 * PI) * n).toInt() and (n - 1)
                    for (i in 0 until n) { out[2 * i] += g * wave[at]; out[2 * i + 1] += g * wave[(at - n / 4) and (n - 1)]; at = (at + k) and (n - 1) }
                }
                out
            }
            Kind.NTSC, Kind.PAL -> {
                val line = if (kind == Kind.NTSC) 63.556e-6 else 64e-6
                val picture = FloatArray(4096) { r.nextFloat() }
                val n = (rate * line * 130).toInt()
                val more = fm(3 * rate, 3 * n) { t ->
                    val x = (t % line) / line; val row = (t / line).toInt()
                    val v = when { x < 0.074 -> 0.0; x < 0.16 -> 0.3; x > 0.975 -> 0.3; else -> 0.3 + 0.7 * picture[((x * 60).toInt() + (row / 9) * 61) and 4095] }
                    off + (v - 0.45) * widthHz * 0.6
                }
                lowPass(more, n)
            }
        }
    }

    private fun filter(f: Double, rate: Int) = (1 / kotlin.math.sqrt(1 + (abs(f) / (rate * 0.375)).pow(14))).toFloat()

    /** Keeps every third sample after cutting what the lower rate can't hold. */
    private fun lowPass(x: FloatArray, n: Int): FloatArray {
        val half = 30; val cut = 0.375 * 2 / 3
        val taps = FloatArray(2 * half + 1) { val k = it - half; ((if (k == 0) cut else sin(PI * cut * k) / (PI * k)) * (0.54 + 0.46 * cos(PI * k / half))).toFloat() }
        val m = x.size / 2; val out = FloatArray(2 * n)
        for (i in 0 until n) { var a = 0f; var b = 0f
            for (k in -half..half) { val j = Math.floorMod(3 * i + k, m); a += taps[k + half] * x[2 * j]; b += taps[k + half] * x[2 * j + 1] }
            out[2 * i] = a; out[2 * i + 1] = b }
        return out
    }

    private inline fun fm(rate: Int, n: Int, at: (Double) -> Double): FloatArray {
        val out = FloatArray(2 * n); var p = 0.0
        for (i in 0 until n) { p += 2 * PI * at(i.toDouble() / rate) / rate; out[2 * i] = cos(p).toFloat(); out[2 * i + 1] = sin(p).toFloat() }
        return out
    }
}

/**
 * Plays the part of a HackRF One's firmware: the same requests, the same order of sweep steps, the same block layout,
 * and samples with noise, a blind spot at the tuned frequency and mirror images. Used by the tests only.
 */
class FakeHackRf(private val air: List<OnAir>, private val paced: Boolean = true) {
    @Volatile var mode = 0; private set
    var lna = 0; private set
    var vga = 0; private set
    var amp = false; private set
    var rate = 10_000_000; private set
    var centre = 0L; private set
    var antennaPower = false; private set
    /** Requests that a real one would refuse, or that this app must never make. */
    val wrong = ArrayList<String>()
    val requests = ArrayList<Int>()

    private var ranges = intArrayOf()
    private var dwell = 1
    private var step = 0L
    private var offset = 0L
    private var style = 0
    private var sweepHz = 0L
    private var range = 0
    private var odd = true
    private var time = 0.0
    private var due = 0L
    private var noiseAt = 0
    private val noise = Random(7).let { r -> FloatArray(1 shl 18) { r.nextGaussian().toFloat() } }
    private val mix = FloatArray(HackRf.BLOCK)

    /** Returns the answer, an empty array for a plain yes, or null for a refusal. */
    @Synchronized fun control(input: Boolean, request: Int, value: Int, index: Int, data: ByteArray): ByteArray? {
        requests += request
        fun u32(at: Int) = (0..3).fold(0L) { a, i -> a or ((data[at + i].toLong() and 0xFF) shl (8 * i)) }
        val yes = ByteArray(0)
        val answer: ByteArray? = when (request) {
            HackRf.MODE -> when {
                value !in intArrayOf(0, 1, 5) -> { wrong += "mode $value"; null }
                value == 5 && ranges.isEmpty() -> null
                else -> { mode = value; if (value == 5) { range = 0; odd = true; sweepHz = ranges[0] * 1_000_000L }; due = System.nanoTime(); yes }
            }
            HackRf.SAMPLE_RATE -> { rate = (u32(0) / u32(4)).toInt(); if (data.size == 8 && rate in 2_000_000..20_000_000) yes else null }
            HackRf.FILTER -> if ((index shl 16) + value in 1_750_000..28_000_000) yes else null
            HackRf.BOARD_ID -> byteArrayOf(2)
            HackRf.VERSION -> "2024.02.1".toByteArray()
            HackRf.FREQUENCY -> { centre = u32(0) * 1_000_000 + u32(4); if (data.size == 8 && centre in 0..7_250_000_000L) yes else null }
            HackRf.AMP -> { amp = value == 1; if (value in 0..1) yes else null }
            HackRf.LNA_GAIN -> if (input && index in 0..40 && index % 8 == 0) { lna = index; byteArrayOf(1) } else byteArrayOf(0)
            HackRf.VGA_GAIN -> if (input && index in 0..62 && index % 2 == 0) { vga = index; byteArrayOf(1) } else byteArrayOf(0)
            HackRf.ANTENNA_POWER -> { antennaPower = value != 0; yes }
            HackRf.SWEEP_SETUP -> {
                val count = (data.size - 9) / 4
                if ((index shl 16) + value < HackRf.BLOCK || count !in 1..10 || data[8] !in 0..1) null else {
                    dwell = ((index shl 16) + value) / HackRf.BLOCK
                    step = u32(0); offset = u32(4); style = data[8].toInt()
                    ranges = IntArray(count * 2) { (data[9 + 2 * it].toInt() and 0xFF) or ((data[10 + 2 * it].toInt() and 0xFF) shl 8) }
                    yes
                }
            }
            else -> null
        }
        if (answer == null) wrong += "refused request $request value $value index $index"
        return answer
    }

    /** The next 16 KB, when it's due. Null when it isn't listening. */
    fun block(out: ByteArray, at: Int): Boolean {
        val m = mode
        if (m == 0) return false
        val sweep = m == 5
        val seconds = HackRf.BLOCK / 2 / rate.toDouble()
        val gain = lna + vga + if (amp) 11 else 0
        samples(out, at, if (sweep) sweepHz + offset else centre, gain, seconds)
        if (sweep) {
            out[at] = 0x7F; out[at + 1] = 0x7F
            for (i in 0..7) out[at + 2 + i] = (sweepHz ushr (8 * i)).toByte()
            next()
        }
        val took = if (sweep) 3 * seconds else seconds // two of every three blocks are thrown away while it retunes
        time += took
        if (paced) {
            due += (took * 1e9).toLong()
            val wait = due - System.nanoTime()
            if (wait > 1_000_000) Thread.sleep(wait / 1_000_000) else if (wait < -200_000_000) due = System.nanoTime()
        }
        return true
    }

    private fun next() { // the same steps the real firmware takes
        val end = ranges[1 + range * 2] * 1_000_000L
        if (style == 1) {
            if (!odd && sweepHz + step >= end) { range = (range + 1) % (ranges.size / 2); sweepHz = ranges[range * 2] * 1_000_000L }
            else sweepHz += if (odd) step / 4 else 3 * step / 4
            odd = !odd
        } else if (sweepHz + step >= end) { range = (range + 1) % (ranges.size / 2); sweepHz = ranges[range * 2] * 1_000_000L }
        else sweepHz += step
    }

    private fun samples(out: ByteArray, at: Int, lo: Long, gain: Int, seconds: Double) {
        val n = HackRf.BLOCK / 2
        // Noise at the antenna, plus the converter's own, which no gain helps with.
        val quiet = 127f * (10.0.pow((-86.0 + gain) / 20) + 10.0.pow(-50.0 / 20)).toFloat()
        noiseAt = (noiseAt + 7919) and (noise.size - 1)
        for (i in 0 until 2 * n) mix[i] = noise[(noiseAt + i) and (noise.size - 1)] * quiet * 0.7f
        for (e in air) {
            val off = e.hz - lo
            if (abs(off) > rate / 2 + e.widthHz / 2 || !e.isOn(time)) continue
            val slope = if (e.wide) 0.0 else (abs(off) / (rate * 0.375)).pow(14)
            val size = 127f * 10.0.pow((e.level + gain) / 20.0).toFloat() / kotlin.math.sqrt(1 + slope).toFloat()
            val turn = if (e.wide) 0L else off
            val w = e.wave(rate, off); val len = w.size / 2
            var k = ((time * rate).toLong() % len).toInt()
            var pr = cos(2 * PI * ((turn * time) % 1.0)).toFloat(); var pi = sin(2 * PI * ((turn * time) % 1.0)).toFloat()
            val dr = cos(2 * PI * turn / rate).toFloat(); val di = sin(2 * PI * turn / rate).toFloat()
            for (i in 0 until n) {
                val a = w[2 * k]; val b = w[2 * k + 1]
                val x = (a * pr - b * pi) * size; val y = (a * pi + b * pr) * size
                mix[2 * i] += x * 1.01f; mix[2 * i + 1] += y * 0.99f // slightly uneven halves make the mirror image
                val t = pr * dr - pi * di; pi = pr * di + pi * dr; pr = t
                if (++k == len) k = 0
            }
        }
        for (i in 0 until n) { // the blind spot in the middle
            out[at + 2 * i] = Math.round(mix[2 * i] + 3f).coerceIn(-128, 127).toByte()
            out[at + 2 * i + 1] = Math.round(mix[2 * i + 1] - 2f).coerceIn(-128, 127).toByte()
        }
    }
}

/** Joins the app's side straight to a [FakeHackRf], without a cable. */
class FakePipe(val device: FakeHackRf) : UsbPipe {
    @Volatile var unplugged = false
    var closed = false
    private var reading = false
    override fun send(request: Int, value: Int, index: Int, data: ByteArray?) = !unplugged && device.control(false, request, value, index, data ?: ByteArray(0)) != null
    override fun ask(request: Int, value: Int, index: Int, length: Int) = if (unplugged) null else device.control(true, request, value, index, ByteArray(0))?.let { it.copyOf(minOf(length, it.size)) }
    override fun startReading() { reading = true }
    override fun read(into: ByteArray, timeoutMs: Int): Int {
        if (unplugged) throw IOException("gone")
        check(reading)
        var at = 0
        while (at + HackRf.BLOCK <= into.size) { if (!device.block(into, at)) break; at += HackRf.BLOCK }
        if (at == 0) Thread.sleep(minOf(timeoutMs, 50).toLong())
        return at
    }
    override fun stopReading() { reading = false }
    override fun close() { closed = true }
}
