package com.signalradar.app.sdr

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Turns the emulator into both ends of a USB cable: this end is a pretend HackRF One, and Android's own USB code finds it
 * on the other end as if someone had plugged one in. Started as root by .github/scripts/fake-hackrf.sh, never by the app.
 * That script also pulls the cable, by ending this process, when debug.fakehackrf is set to "unplug".
 */
object FakeHackRfUsb {
    private const val GADGET = "/config/usb_gadget/hackrf"
    private const val FFS = "/dev/usb-ffs/hackrf"

    /** What's on the air around the pretend HackRF. */
    val air = listOf(
        OnAir(98_100_000, -58f, widthHz = 150_000), OnAir(162_550_000, -72f, widthHz = 10_000),
        OnAir(315_000_000, -70f, on = 0.04, every = 0.1),
        OnAir(914_200_000, -62f, widthHz = 120_000),
        OnAir(2_437_000_000, -65f, OnAir.Kind.NOISE, 18_000_000, 0.02, 0.05), OnAir(5_800_000_000, -68f, OnAir.Kind.NTSC, 8_000_000),
    )

    private fun put(path: String, text: String) = File("$GADGET/$path").writeText(text)

    @JvmStatic fun main(args: Array<String>) {
        val fake = FakeHackRf(air)
        val ep0 = Os.open("$FFS/ep0", OsConstants.O_RDWR, 0)
        all(ep0, descriptors()); all(ep0, strings())
        val ep1 = Os.open("$FFS/ep1", OsConstants.O_RDWR, 0)
        Os.open("$FFS/ep2", OsConstants.O_RDWR, 0)
        val udc = File("/sys/class/udc").list()!!.first()
        thread { control(ep0, fake) }
        thread { stream(ep1, fake) }
        var plugged = false; var reported = 0
        println("FAKE ready on $udc")
        while (true) {
            if (!plugged) runCatching { put("UDC", udc); plugged = true; println("FAKE plugged in") }.onFailure { println("FAKE not yet: $it") }
            synchronized(fake) { while (reported < fake.wrong.size) println("FAKE wrong: ${fake.wrong[reported++]}") }
            Thread.sleep(500)
        }
    }

    private fun all(fd: FileDescriptor, b: ByteArray) { val n = Os.write(fd, b, 0, b.size); check(n == b.size) { "wrote $n of ${b.size}" } }

    private fun control(ep0: FileDescriptor, fake: FakeHackRf) {
        val e = ByteArray(12)
        while (true) try {
            if (Os.read(ep0, e, 0, 12) < 12) continue
            if (e[8].toInt() != 4) { println("FAKE event ${e[8]}"); continue }
            val b = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN)
            val type = e[0].toInt() and 0xFF; val request = e[1].toInt() and 0xFF
            val value = b.getShort(2).toInt() and 0xFFFF; val index = b.getShort(4).toInt() and 0xFFFF; val length = b.getShort(6).toInt() and 0xFFFF
            if (type and 0x80 != 0) {
                val answer = if (type and 0x60 == 0x40) fake.control(true, request, value, index, ByteArray(0)) else null
                if (answer == null) stall { Os.read(ep0, ByteArray(1), 0, 0) } else Os.write(ep0, answer, 0, minOf(answer.size, length))
            } else {
                val data = ByteArray(length); if (Os.read(ep0, data, 0, length) == length) fake.control(false, request, value, index, data)
                if (request == HackRf.MODE) println("FAKE mode $value rate ${fake.rate} centre ${fake.centre} gain ${fake.lna}+${fake.vga}")
            }
        } catch (x: ErrnoException) { println("FAKE control $x"); Thread.sleep(20) }
    }

    /** The kernel turns a step in the wrong direction into a refusal. */
    private fun stall(step: () -> Unit) { try { step() } catch (_: ErrnoException) {} }

    private fun stream(ep1: FileDescriptor, fake: FakeHackRf) {
        // The kernel moves one piece every few milliseconds, so big pieces are the only way to a realistic speed.
        val b = ByteArray(8 * HackRf.BLOCK); var sent = 0L; var since = System.nanoTime()
        while (true) try {
            if ((0 until 8).any { !fake.block(b, it * HackRf.BLOCK) }) { Thread.sleep(3); continue }
            Os.write(ep1, b, 0, b.size); sent += b.size
            val t = System.nanoTime()
            if (t - since > 5_000_000_000) { println("FAKE sent %.1f MB/s".format(sent / 1e6 / ((t - since) / 1e9))); sent = 0; since = t }
        } catch (x: ErrnoException) { Thread.sleep(50) }
    }

    private fun descriptors(): ByteArray {
        fun one(packet: Int) = byteArrayOf(9, 4, 0, 0, 2, -1, -1, -1, 0) +
            byteArrayOf(7, 5, 0x81.toByte(), 2, packet.toByte(), (packet shr 8).toByte(), 0) + byteArrayOf(7, 5, 2, 2, packet.toByte(), (packet shr 8).toByte(), 0)
        val body = one(64) + one(512)
        // Version 2, full and high speed, and all requests to the device come here.
        return ByteBuffer.allocate(20 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putInt(20 + body.size).putInt(1 or 2 or 64).putInt(3).putInt(3).put(body).array()
    }

    private fun strings() = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(16).putInt(0).putInt(0).array()
}
