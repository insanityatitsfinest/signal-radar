package com.signalradar.app.sdr

import kotlin.math.abs

/** One short transmission, or several alike right after each other. Times are in seconds. */
data class Chirp(val hz: Long, val widthHz: Long, val over: Float, val at: Double, val lasted: Double, val times: Int = 1, val until: Double = at + lasted)

/** Places to wait for short signals. [centreHz] is a little off the usual frequency, to keep it out of the blind spot. */
enum class Wait(val label: String, val centreHz: Long, val rate: Int, val about: String) {
    M315("315 MHz", 315_700_000, 8_000_000, "Most American car keys, tire sensors and garage remotes"),
    M345("345 MHz", 344_300_000, 8_000_000, "Door and motion sensors from home alarms"),
    M390("390 MHz", 389_300_000, 8_000_000, "Garage doors and gates"),
    M433("433 MHz", 434_600_000, 8_000_000, "Weather stations, remotes, tire sensors and imported gadgets"),
    M915("915 MHz", 915_300_000, 20_000_000, "Smart meters, LoRa trackers and alarm sensors"),
}

/** Listens to one place and notes every short signal. It keeps when, where, how long and how strong, never what was sent. */
class ChirpFinder(private val centreHz: Long, private val rate: Int) {
    private val n = if (rate > 10_000_000) 1024 else 512
    /** Look at a slice every so often instead of all of it, or a phone can't keep up. */
    private val hop = if (rate > 10_000_000) 2 * n else n
    private val fourier = Fourier(n)
    private val row = FloatArray(n)
    private val floor = FloatArray(n)
    private val busy = IntArray(n)
    private var rows = 0
    private val binHz = rate.toDouble() / n
    private val tick = hop.toDouble() / rate
    private var time = 0.0
    private var carry = ByteArray(0)

    private class Open(var lo: Int, var hi: Int, val start: Double, var last: Double, var over: Float, var sum: Double, var weight: Double)
    private val open = ArrayList<Open>()
    val chirps = ArrayDeque<Chirp>()
    val seconds get() = time

    fun add(b: ByteArray, bytes: Int) {
        var data = b; var size = bytes
        if (carry.isNotEmpty()) { data = carry + b.copyOf(bytes); size = data.size }
        var at = 0
        while (at + 2 * hop <= size) { row(data, at); at += 2 * hop }
        carry = if (at < size) data.copyOfRange(at, size) else ByteArray(0)
    }

    private fun row(b: ByteArray, at: Int) {
        row.fill(0f); fourier.addPower(b, at, row)
        time += tick; rows++
        if (rows <= SETTLE) { // learn the background first
            for (k in 0 until n) floor[k] += row[k] / SETTLE
            if (rows == SETTLE) {
                val mid = floor.copyOf().also { it.sort() }[n / 3]
                // Something may already be on the air. Start from the general background, not from that.
                for (k in 0 until n) if (floor[k] > mid * 4) floor[k] = mid
            }
            return
        }
        var k = 0; var start = -1; var last = -1; var top = 0f; var topAt = 0
        while (k <= n) {
            val i = (k + n / 2) % n // from the lowest frequency to the highest
            val usable = k < n && k > n / 10 && k < n - n / 10 && abs(k - n / 2) > 2
            val on = usable && row[i] > floor[i] * OVER
            if (k < n) {
                busy[i] = if (row[i] > floor[i] * OVER / 2) busy[i] + 1 else 0
                // Learn slowly while it's quiet. Something that stays on for seconds becomes background.
                if (busy[i] == 0) floor[i] += (row[i] - floor[i]) * 0.002f
                else if (busy[i] * tick > 4.0) { floor[i] = row[i]; busy[i] = 0 }
            }
            if (on) { if (start < 0) { start = k; top = 0f }; last = k; if (row[i] / floor[i] > top) { top = row[i] / floor[i]; topAt = k } }
            if (start >= 0 && (k == n || k - last > 8)) { note(start, last, topAt, db(top)); start = -1 }
            k++
        }
        val done = open.filter { time - it.last > QUIET }
        open.removeAll(done)
        done.forEach(::close)
    }

    private fun note(lo: Int, hi: Int, at: Int, over: Float) {
        val near = 2 + (60_000 / binHz).toInt()
        val o = open.firstOrNull { lo <= it.hi + near && hi >= it.lo - near }
        if (o == null) open += Open(lo, hi, time - tick, time, over, at.toDouble() * over, over.toDouble())
        else { o.last = time; o.over = maxOf(o.over, over); o.lo = minOf(o.lo, lo); o.hi = maxOf(o.hi, hi); o.sum += at * over; o.weight += over }
    }

    private fun close(o: Open) {
        val lasted = o.last - o.start
        if (lasted < 0.0004) return // a click, not a message
        val hz = centreHz + Math.round((o.sum / o.weight - n / 2) * binHz)
        val c = Chirp(hz, Math.round((o.hi - o.lo + 1) * binHz), o.over, o.start, lasted)
        val i = chirps.indexOfLast { abs(it.hz - c.hz) < 80_000 && c.at - it.until < 1.0 && c.lasted in it.lasted * 0.4..it.lasted * 2.5 }
        if (i >= 0) { val p = chirps[i]; chirps[i] = p.copy(times = p.times + 1, until = o.last, lasted = maxOf(p.lasted, c.lasted), over = maxOf(p.over, c.over), widthHz = maxOf(p.widthHz, c.widthHz)) }
        else chirps.addLast(c)
        while (chirps.size > 200) chirps.removeFirst()
    }

    private companion object { const val SETTLE = 400; const val OVER = 25f; const val QUIET = 0.004 }
}
