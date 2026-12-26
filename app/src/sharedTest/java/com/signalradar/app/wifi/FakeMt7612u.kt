package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe
import java.io.IOException

/** A pretend MT7612U: takes the program it runs, answers commands, and hears [air] on the channel it's tuned to. */
class FakeMt7612u(private val version: Int = 0x76120044, seed: Int = 0, private val rom: ByteArray = ByteArray(512) { -1 }) : UsbPipe {
    val log = ArrayList<String>()
    @Volatile var air = listOf<FakeRealtek.OnAir>()
    @Volatile var gone = false
    /** How many times the command pipe refuses, like after an app was stopped halfway. */
    @Volatile var stuck = 0
    private val r = IntArray(16384)
    private val outer = IntArray(16384)
    private var last = -1
    var reading = false; private set
    var channel = 0; private set
    /** Set when the receiver was on while nobody was reading: a real one locks up then. */
    var lockedUp = false; private set

    init {
        var x = seed
        fun next(): Int { x = x * 1664525 + 1013904223; return x }
        if (seed != 0) for (i in r.indices) { r[i] = next(); outer[i] = next() }
    }

    private fun reg(a: Int) = r[a shr 2]
    val listening get() = reg(0x1004) and 8 != 0 && reg(0x0730) and 1 != 0 && reg(0x1400) and 4 == 0 && !gone && !lockedUp
    /** No address, no automatic answers and no beacons: nothing that could make it speak up by itself. */
    val silent get() = reg(0x1008) == 0 && reg(0x100C) and 0xFFFF == 0 && reg(0x1404) and 1 == 0 && reg(0x1114) and 0x190000 == 0

    @Synchronized override fun ask(request: Int, value: Int, index: Int, length: Int): ByteArray? {
        if (gone || length != 4) return null
        val v = when (request) {
            0x09 -> return rom.copyOfRange(index, index + 4)
            0x47 -> outer[index shr 2].let { when (index) { 0x148 -> it or 0x10003000; 0x9018 -> it and 0x3FFFFFFF; else -> it } }
            0x07 -> when (index) {
                0 -> version; 0x1000 -> 0x76620000; 0x208 -> reg(index) and 0x0A.inv()
                0x1200, 0x2130, 0x430, 0x438, 0xA30, 0xA34 -> 0; 0x7BC -> 1; else -> reg(index)
            }
            else -> return null
        }
        return ByteArray(4) { (v ushr 8 * it).toByte() }
    }

    private fun note(type: Int, request: Int, value: Int, index: Int, data: ByteArray?) { log += "C %02x %02x %04x %04x ".format(type, request, value, index) + hex(data ?: ByteArray(0)) }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Synchronized override fun send(request: Int, value: Int, index: Int, data: ByteArray?): Boolean {
        if (gone) return false
        note(0x40, request, value, index, data)
        when (request) {
            0x01 -> if (value == 0x12) r[0x730 shr 2] = r[0x730 shr 2] or 1 else { r[0x730 shr 2] = 0; r[0x708 shr 2] = 0 }
            0x06 -> for (i in data!!.indices step 4) r[index + i shr 2] = Realtek.le(data, i)
            0x46 -> outer[index shr 2] = Realtek.le(data!!, 0)
        }
        if (index == 0x1004 && request == 0x06 && reg(0x1004) and 8 != 0 && !reading) lockedUp = true
        return true
    }
    @Synchronized override fun sendClass(request: Int, value: Int, index: Int, data: ByteArray): Boolean {
        if (gone) return false
        note(0x20, request, value, index, data)
        if (version and 0xFFFF >= 0x22) r[0x708 shr 2] = r[0x708 shr 2] or 1 else r[0x730 shr 2] = r[0x730 shr 2] or 2
        return true
    }
    @Synchronized override fun command(data: ByteArray, timeoutMs: Int): Boolean {
        if (gone) return false
        if (stuck > 0) { stuck--; return false }
        var h = -2128831035
        for (b in data) h = (h xor (b.toInt() and 0xFF)) * 16777619
        log += if (data.size > 300) "B ${data.size} %08x".format(h) else "B ${data.size} " + hex(data)
        val head = Realtek.le(data, 0)
        if (data.size < 300) { last = head ushr 16 and 15; if (head ushr 20 and 0x7F == 30) channel = data[4].toInt() and 0xFF }
        return true
    }
    @Synchronized override fun answer(into: ByteArray, timeoutMs: Int): Int {
        if (gone) throw IOException("Unplugged")
        for (i in 0..3) into[i] = ((last shl 16) ushr 8 * i).toByte()
        return 8
    }

    // ---- what it hears

    private var since = 0L
    private val due = HashMap<FakeRealtek.OnAir, Double>()
    private val waiting = ArrayDeque<ByteArray>()

    /** The next frame, or null when there is none. The chip sends them over the cable one by one. */
    @Synchronized fun next(): ByteArray? {
        val now = System.nanoTime()
        val gap = if (since == 0L) 0.05 else ((now - since) / 1e9).coerceAtMost(0.2)
        since = now
        if (!listening) { waiting.clear(); return null }
        for (a in air) if (a.channel == channel) {
            var n = (due[a] ?: 1.0) + a.perSecond * gap
            while (n >= 1 && waiting.size < 60) { waiting += pack(a); n -= 1 }
            due[a] = n.coerceAtMost(3.0)
        }
        return waiting.removeFirstOrNull()
    }

    fun pack(a: FakeRealtek.OnAir, info: Int = 0): ByteArray {
        val size = (a.frame.size + 3) / 4 * 4 + 32
        val b = ByteArray(4 + size + 4)
        fun le(at: Int, v: Int) { for (i in 0..3) b[at + i] = (v ushr (8 * i)).toByte() }
        le(0, size); le(4, info); le(8, a.frame.size shl 16)
        b[16] = a.dbm.toByte(); b[17] = (a.dbm - 4).toByte()
        a.frame.copyInto(b, 36)
        return b
    }

    override fun startReading() { reading = true }
    override fun read(into: ByteArray, timeoutMs: Int): Int {
        if (gone) throw IOException("Unplugged")
        val b = next() ?: run { Thread.sleep(minOf(timeoutMs, 5).toLong()); return 0 }
        b.copyInto(into); return b.size
    }
    override fun stopReading() { if (reg(0x1004) and 8 != 0) lockedUp = true; reading = false }
    override fun close() { stopReading() }
}
