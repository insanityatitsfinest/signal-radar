package com.signalradar.app.sdr

import kotlin.math.abs

/** How to tune for a signal, so the tuned frequency itself, where the HackRF has a blind spot, stays clear of it. */
class Tuning(val centreHz: Long, val rate: Int, val signalHz: Long, val widthHz: Long) {
    companion object {
        fun forSignal(hz: Long, widthHz: Long): Tuning {
            val w = widthHz.coerceIn(60_000, 16_000_000)
            return when {
                w <= 2_000_000 -> Tuning(hz + 2_200_000, 8_000_000, hz, w)
                w <= 5_000_000 -> Tuning(hz + 4_500_000, 20_000_000, hz, w)
                else -> Tuning(hz, 20_000_000, hz, w)
            }.let { if (it.centreHz > 6_000_000_000L) Tuning(2 * hz - it.centreHz, it.rate, hz, w) else it }
        }
    }
}

/** Measures how strong one signal is, over and over, for walking towards it. */
class Homing(val tuning: Tuning) {
    private val n = 512
    private val fourier = Fourier(n)
    private val sum = FloatArray(n)
    private var takes = 0
    private val inside = BooleanArray(n)
    private val outside = BooleanArray(n)
    /** The quietest background heard since the start, with the gain taken off. Everything is shown compared to it. */
    private var background = Float.NaN
    var clipping = 0f; private set

    init {
        val off = tuning.signalHz - tuning.centreHz
        val bin = tuning.rate.toDouble() / n
        for (k in 0 until n) {
            val f = (if (k < n / 2) k else k - n) * bin
            val far = abs(f - off)
            inside[k] = far <= maxOf(tuning.widthHz / 2.0, bin * 1.5) && abs(f) > 2 * bin
            outside[k] = far > tuning.widthHz * 0.75 + 4 * bin && abs(f) > 4 * bin && abs(f) < tuning.rate * 0.33
        }
    }

    fun add(b: ByteArray, bytes: Int) {
        var at = 0; var hot = 0; var seen = 0
        // One in eight is plenty for a steady number, and keeps the phone cool.
        while (at + 2 * n <= bytes) { fourier.addPower(b, at, sum); takes++; at += 16 * n }
        for (i in 0 until bytes step 64) { seen++; if (b[i] >= 126 || b[i] <= -127) hot++ }
        if (seen > 0) clipping = 0.5f * clipping + 0.5f * hot / seen
    }

    /** dB over the background since the last call, or null when nothing came in. */
    fun reading(gain: Int): Float? {
        if (takes == 0) return null
        var here = 0f; var bins = 0
        val quiet = ArrayList<Float>()
        for (k in 0 until n) { if (inside[k]) { here += sum[k]; bins++ } else if (outside[k]) quiet += sum[k] }
        quiet.sort()
        val floor = db((quiet.getOrNull(quiet.size / 3) ?: 1e-12f) / takes) - gain
        background = if (background.isNaN()) floor else minOf(background, floor)
        val level = db(here / takes / maxOf(1, bins)) - gain
        sum.fill(0f); takes = 0
        return level - background
    }
}

/** Keeps the input from overloading as you get close. The numbers stay comparable because the gain is taken off them. */
class AutoGain(private val top: Int) {
    var step = top; private set
    val lna get() = LADDER[step].first
    val vga get() = LADDER[step].second
    /** True when the gain should be set again. */
    fun adjust(clipping: Float): Boolean {
        if (clipping > 0.01f && step > 0) { step--; return true }
        return false
    }
    companion object {
        val LADDER = listOf(0 to 0, 0 to 8, 8 to 8, 8 to 16, 16 to 16, 24 to 18, 24 to 24, 32 to 28, 40 to 34)
        const val LOW = 4; const val NORMAL = 6; const val HIGH = 8
    }
}
