package com.signalradar.app.sdr

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/** Splits radio samples into strength per frequency. [size] is a power of two. Not safe to share between threads. */
class Fourier(val size: Int) {
    private val bits = Integer.numberOfTrailingZeros(size)
    private val cosT = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sinT = FloatArray(size / 2) { -sin(2 * PI * it / size).toFloat() }
    private val order = IntArray(size) { Integer.reverse(it) ushr (32 - bits) }
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    /** Makes a full-strength steady tone read 0 dB. */
    private val scale = 1f / (window.sum() * 127f)
    private val re = FloatArray(size)
    private val im = FloatArray(size)

    init { require(size > 1 && size == 1 shl bits) }

    /** Adds the power in each bin to [into]. Bin 0 is the tuned frequency, the upper half is below it. */
    fun addPower(samples: ByteArray, at: Int, into: FloatArray) {
        for (i in 0 until size) {
            val o = order[i]; val w = window[o] * scale
            re[i] = samples[at + 2 * o] * w
            im[i] = samples[at + 2 * o + 1] * w
        }
        var half = 1
        while (half < size) {
            val step = size / (2 * half)
            var start = 0
            while (start < size) {
                var t = 0
                for (a in start until start + half) {
                    val b = a + half
                    val c = cosT[t]; val s = sinT[t]
                    val x = re[b] * c - im[b] * s
                    val y = re[b] * s + im[b] * c
                    re[b] = re[a] - x; im[b] = im[a] - y
                    re[a] += x; im[a] += y
                    t += step
                }
                start += 2 * half
            }
            half *= 2
        }
        for (i in 0 until size) into[i] += re[i] * re[i] + im[i] * im[i]
    }
}

internal fun db(power: Float): Float = 10f * log10(power + 1e-13f)
internal fun power(db: Float): Float = Math.pow(10.0, db / 10.0).toFloat()
