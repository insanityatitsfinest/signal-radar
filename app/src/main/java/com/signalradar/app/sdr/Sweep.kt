package com.signalradar.app.sdr

import kotlin.math.abs

/** Strength per frequency over the stretches being swept. Levels are in dB with the gain taken off, so they compare. */
class Spectrum(val spans: List<Span>, val fine: Int) {
    /** Width of one bin in Hz. */
    val binHz = HackRf.SWEEP_RATE.toDouble() / fine
    private val perMHz = fine / 20.0
    private val starts = IntArray(spans.size)
    val size: Int
    init { var n = 0; spans.forEachIndexed { i, s -> starts[i] = n; n += ((s.to - s.from) * perMHz).toInt() }; size = n }

    /** The most seen since the last pass was worked out, the pass before that, a slow average, and the most seen lately. */
    val now = FloatArray(size) { NONE }
    val last = FloatArray(size) { NONE }
    val average = FloatArray(size) { NONE }
    val hold = FloatArray(size) { NONE }
    /** How much of the time something is there, 0 to 1. */
    val presence = FloatArray(size)
    val floor = FloatArray(size) { NONE }
    var sweeps = 0; internal set

    fun hzAt(bin: Int): Long { val i = spanOf(bin); return Math.round(spans[i].from * 1e6 + (bin - starts[i]) * binHz) }
    fun spanOf(bin: Int): Int { var i = starts.size - 1; while (i > 0 && starts[i] > bin) i--; return i }
    fun firstBin(span: Int) = starts[span]
    fun lastBin(span: Int) = (if (span + 1 < starts.size) starts[span + 1] else size) - 1
    fun binAt(hz: Long): Int? {
        val i = spans.indexOfFirst { hz >= it.from * 1_000_000L && hz < it.to * 1_000_000L }
        return if (i < 0) null else (starts[i] + ((hz - spans[i].from * 1_000_000L) / binHz).toInt()).coerceAtMost(lastBin(i))
    }

    companion object { const val NONE = -200f }
}

/** Turns the blocks a sweeping HackRF sends into a [Spectrum]. */
class SweepReader(val spectrum: Spectrum) {
    private val n = spectrum.fine
    private val fourier = Fourier(n)
    private val sum = FloatArray(n)
    /** Every block is 8192 samples and the first few are overwritten by the frequency label. */
    private val takes = minOf(8, (HackRf.BLOCK / 2 - 5) / n)
    private val gap = (HackRf.BLOCK / 2 - 5 - takes * n) / maxOf(1, takes - 1)
    private val firstHz = spectrum.spans.first().from * 1_000_000L
    private var started = false
    /** Share of recent samples at full scale. Above about 0.01 the input is overloaded. */
    var clipping = 0f; private set
    var badBlocks = 0; private set

    /** Returns true when this block finished a whole pass. */
    fun block(b: ByteArray, at: Int, gain: Int): Boolean {
        if (b[at] != LABEL || b[at + 1] != LABEL) { badBlocks++; return false }
        var hz = 0L
        for (i in 7 downTo 0) hz = (hz shl 8) or (b[at + 2 + i].toLong() and 0xFF)
        if (hz !in 0..7_250_000_000L) { badBlocks++; return false }
        var done = false
        if (hz == firstHz) { done = started; if (started) spectrum.sweeps++; started = true }
        if (!started) return false

        sum.fill(0f)
        for (t in 0 until takes) fourier.addPower(b, at + 10 + 2 * t * (n + gap), sum)
        var hot = 0
        for (i in at + 10 until at + HackRf.BLOCK step 16) if (b[i] >= 126 || b[i] <= -127) hot++
        clipping += 0.02f * (hot / 1023f - clipping)

        // An overloaded input makes up signals that aren't there, always weaker than the one to blame. Leave those out.
        var least = 0f
        if (hot > 5) { for (p in sum) if (p > least) least = p; least /= 30f }

        // The tuned frequency is 7.5 MHz above the label. Two clean quarters either side of it are kept, and the
        // next block, 5 MHz on, fills in the ones between.
        val quarter = n / 4
        store(hz, n * 5 / 8, quarter, gain, least)
        store(hz + 10_000_000, n / 8, quarter, gain, least)
        return done
    }

    private fun store(fromHz: Long, bin: Int, count: Int, gain: Int, least: Float) {
        val out = spectrum.binAt(fromHz) ?: return
        val s = spectrum
        for (i in 0 until count) {
            val k = bin + i
            if (sum[k] < least) continue
            // A strong signal leaves a faint mirror image on the other side of the tuned frequency. Don't report those.
            val mirror = sum[(n - k) % n]
            val p = if (mirror > sum[k] * MIRROR && s.floor[out + i] > Spectrum.NONE) minOf(sum[k], power(s.floor[out + i] + gain) * takes) else sum[k]
            val v = db(p / takes) - gain
            val o = out + i
            if (v > s.now[o]) s.now[o] = v
            s.average[o] = if (s.average[o] == Spectrum.NONE) v else s.average[o] + 0.15f * (v - s.average[o])
        }
    }

    private companion object { const val LABEL: Byte = 0x7F; const val MIRROR = 600f }
}

/** Finds what stands out of the background. */
class Finder(private val s: Spectrum) {
    class Hit(val firstBin: Int, val lastBin: Int, val steady: Boolean, val peak: Float, val over: Float, val presence: Float, /** Its middle by strength, in bins. */ val centre: Double)

    /** Call once per pass, after the readings are in. [seconds] is how long the pass took. */
    fun pass(seconds: Float) {
        floor()
        val fall = (seconds * 4f).coerceAtMost(6f)
        val a = (seconds / 3f).coerceIn(0.03f, 0.34f)
        for (i in 0 until s.size) {
            if (s.now[i] == Spectrum.NONE) continue
            s.last[i] = s.now[i]
            s.hold[i] = maxOf(s.now[i], s.hold[i] - fall, s.floor[i] - 3f)
            val here = if (s.now[i] > s.floor[i] + STEADY_DB) 1f else 0f
            s.presence[i] += a * (here - s.presence[i])
            s.now[i] = Spectrum.NONE
        }
    }

    /** The background is the quiet part of each stretch, smoothed over its neighbours so wide signals don't hide in it. */
    private fun floor() {
        for (sp in s.spans.indices) {
            val from = s.firstBin(sp); val count = s.lastBin(sp) - from + 1
            val chunk = s.fine / 4 // 5 MHz
            val quiet = FloatArray(count / chunk) { c ->
                val part = s.average.copyOfRange(from + c * chunk, from + (c + 1) * chunk); part.sort(); part[chunk / 4]
            }
            for (c in quiet.indices) {
                val near = quiet.copyOfRange(maxOf(0, c - 8), minOf(quiet.size, c + 9)).filter { it > Spectrum.NONE }.sorted()
                val f = if (near.isEmpty()) Spectrum.NONE else minOf(quiet[c], near[near.size / 4]) + 1f
                java.util.Arrays.fill(s.floor, from + c * chunk, from + (c + 1) * chunk, f)
            }
        }
    }

    fun hits(): List<Hit> {
        val out = ArrayList<Hit>()
        val taken = BooleanArray(s.size)
        if (s.sweeps >= 6) join(runs(taken, 3) { s.presence[it] > 0.8f }) { s.average[it] > s.floor[it] + 3f }.forEach { (a, b) -> hit(a, b, true)?.let { h -> out += h; for (i in a..b) taken[i] = true } }
        join(runs(taken, 6) { s.hold[it] > s.floor[it] + BURST_DB }) { !taken[it] && s.hold[it] > s.floor[it] + 7f }.forEach { (a, b) -> hit(a, b, false)?.let { h ->
            // The skirts of a steady signal aren't a signal of their own.
            val near = { o: Hit -> minOf(abs(o.firstBin - b), abs(a - o.lastBin)) }
            if (out.none { o -> o.steady && (o.peak > h.peak - 3f && near(o) <= 4 || o.peak > h.peak + 12f && near(o) <= 12 || o.peak > h.peak - 6f && near(o) <= (o.lastBin - o.firstBin) / 3) }) out += h
        } }
        return out
    }

    private fun hit(a: Int, b: Int, steady: Boolean): Hit? {
        val level = if (steady) s.average else s.hold
        var top = a; var there = 0f
        for (i in a..b) { if (level[i] > level[top]) top = i; there = maxOf(there, s.presence[i]) }
        val over = level[top] - s.floor[top]
        if (over < (if (steady) STEADY_DB else BURST_DB + 3f) || a == b && over < 20f) return null
        // The width that carries the signal: within 20 dB of its top.
        var f = a; var l = b
        while (f < top && level[f] < level[top] - 20f) f++
        while (l > top && level[l] < level[top] - 20f) l--
        var sum = 0.0; var weight = 0.0
        for (i in f..l) { val p = power(level[i] - level[top]).toDouble(); sum += p * i; weight += p }
        return Hit(f, l, steady, level[top], over, there, sum / weight)
    }

    /** Video and Wi-Fi have lumpy tops. Lumps belong together when most of the dip between them isn't empty either. */
    private fun join(l: List<Pair<Int, Int>>, some: (Int) -> Boolean): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (r in l) {
            val p = out.lastOrNull()
            val gap = if (p == null) 0 else r.first - p.second - 1
            val wide = if (p == null) 0 else maxOf(p.second - p.first, r.second - r.first)
            if (p != null && wide * s.binHz > 600_000 && gap <= wide * 3 / 4 && s.spanOf(p.first) == s.spanOf(r.first) &&
                (gap <= wide / 4 || (p.second + 1 until r.first).count { some(it) } * 2 >= gap)) out[out.size - 1] = p.first to r.second
            else out += r
        }
        return if (out.size < l.size) join(out, some) else out // a bigger lump may now reach further
    }

    private inline fun runs(taken: BooleanArray, gap: Int, on: (Int) -> Boolean): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (sp in s.spans.indices) {
            var start = -1; var last = -1
            for (i in s.firstBin(sp)..s.lastBin(sp)) {
                if (taken[i]) { if (start >= 0) out += start to last; start = -1; continue }
                if (s.floor[i] == Spectrum.NONE || !on(i)) continue
                // Wide signals are ragged at the top, so the wider it is already, the bigger a dip it may have.
                if (start >= 0 && i - last > maxOf(gap, (last - start) / 4)) { out += start to last; start = -1 }
                if (start < 0) start = i
                last = i
            }
            if (start >= 0) out += start to last
        }
        return out
    }

    private companion object { const val STEADY_DB = 7f; const val BURST_DB = 11f }
}
