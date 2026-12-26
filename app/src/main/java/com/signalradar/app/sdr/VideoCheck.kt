package com.signalradar.app.sdr

import kotlin.math.atan2
import kotlin.math.max

/**
 * Tells an analog video transmitter from everything else, without looking at the picture. Analog video repeats itself
 * for every line it draws: 15,734 times a second in the American system and 15,625 in the European one. Nothing else
 * common does that, so a signal with that beat in it is a camera, a video sender or a racing drone.
 */
object VideoCheck {
    enum class Result(val label: String) { NTSC("American analog video"), PAL("European analog video"), NONE("Not analog video") }

    class Outcome(val result: Result, /** How far the beat stands out. 1 is nothing at all. */ val score: Float)

    const val RATE = 16_000_000
    /** About 40 ms. */
    const val BYTES = 80 * HackRf.BLOCK
    private const val SLOW = 2_000_000.0
    private const val LINES = 48

    fun check(iq: ByteArray, bytes: Int = iq.size, rate: Int = RATE): Outcome {
        val every = (rate / SLOW).toInt()
        val n = bytes / 2 / every
        val fm = FloatArray(n); val am = FloatArray(n)
        var pi = 0f; var pq = 0f; var at = 0
        for (k in 0 until n) {
            var turn = 0f; var size = 0f
            for (j in 0 until every) {
                val i = iq[at].toFloat(); val q = iq[at + 1].toFloat(); at += 2
                turn += atan2(q * pi - i * pq, i * pi + q * pq)
                size += i * i + q * q
                pi = i; pq = q
            }
            fm[k] = turn; am[k] = size
        }
        val best = max(beat(fm, NTSC), beat(am, NTSC)) to max(beat(fm, PAL), beat(am, PAL))
        val other = max(1f, OTHERS.maxOf { max(beat(fm, it), beat(am, it)) })
        val top = max(best.first, best.second)
        val score = top / other
        val r = if (top < 6f || score < 3f) Result.NONE else if (best.first >= best.second) Result.NTSC else Result.PAL
        return Outcome(r, score)
    }

    private const val NTSC = 63.556 * SLOW / 1e6
    private const val PAL = 64.0 * SLOW / 1e6
    /** Beats that mean nothing. A signal that seems to repeat at these too isn't video. */
    private val OTHERS = doubleArrayOf(52.3, 57.9, 60.0, 66.7, 68.0, 71.4, 76.1).map { it * SLOW / 1e6 }

    /**
     * Cuts the signal into pieces [period] long, lays them over each other and sees whether a shape builds up.
     * About 1 when there is no such beat, up to [LINES] when every piece is the same.
     */
    private fun beat(x: FloatArray, period: Double): Float {
        val slots = 64
        var total = 0f; var groups = 0
        val sum = FloatArray(slots); val count = IntArray(slots)
        val length = (period * LINES).toInt()
        var start = 0
        while (start + length <= x.size) {
            sum.fill(0f); count.fill(0)
            var mean = 0.0; for (i in start until start + length) mean += x[i]; mean /= length
            var spread = 0.0
            for (i in 0 until length) {
                val v = (x[start + i] - mean).toFloat()
                spread += v * v
                val phase = i / period
                val s = ((phase - phase.toLong()) * slots).toInt()
                sum[s] += v; count[s]++
            }
            var between = 0.0
            for (s in 0 until slots) if (count[s] > 0) between += sum[s].toDouble() * sum[s] / count[s]
            if (spread > 0) { total += ((between / (slots - 1)) / ((spread - between).coerceAtLeast(spread * 1e-3) / (length - slots))).toFloat(); groups++ }
            start += length
        }
        return if (groups == 0) 0f else total / groups
    }
}
