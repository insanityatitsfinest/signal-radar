package com.signalradar.app.wifi

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * The far end of the emulator's USB cable, playing an MT7612U adapter: Android's own USB code finds it as if someone had
 * plugged one in. Started as root by .github/scripts/fake-hackrf.sh, never by the app.
 */
object FakeWifiUsb {
    private const val FFS = "/dev/usb-ffs/wifi"
    private fun hex(s: String) = s.filter { it != ' ' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun beacon(ap: String, name: String?, channel: Int, locked: Boolean = true): ByteArray {
        val n = name?.toByteArray() ?: ByteArray(8)
        return hex("80 00 00 00 FF FF FF FF FF FF $ap $ap 00 00") + ByteArray(8) + hex("64 00") + byteArrayOf(if (locked) 0x11 else 0x01, 0) +
            byteArrayOf(0, n.size.toByte()) + n + if (channel <= 14) byteArrayOf(3, 1, channel.toByte()) else byteArrayOf(61, 22, channel.toByte()) + ByteArray(21)
    }
    const val CAFE = "3C 84 6A 10 20 30"; const val HIDDEN = "02 11 22 33 44 55"; const val FAST = "3C 84 6A 10 20 31"; const val CAMERA = "28 57 BE 0A 0B 0C"

    val air = listOf(
        FakeRealtek.OnAir(6, -52, 10, true, beacon(CAFE, "Corner Cafe", 6)),
        FakeRealtek.OnAir(11, -61, 10, true, beacon(HIDDEN, null, 11)),
        // A camera talking to the hidden network: a normal scan shows neither the camera nor the name.
        FakeRealtek.OnAir(11, -44, 40, false, hex("88 41 00 00 $HIDDEN $CAMERA $HIDDEN 00 00 00 00") + ByteArray(600)),
        FakeRealtek.OnAir(1, -70, 3, true, hex("40 00 00 00 FF FF FF FF FF FF DA A1 19 01 02 03 FF FF FF FF FF FF 00 00 00 09") + "Home Net1".toByteArray()),
        FakeRealtek.OnAir(149, -58, 10, false, beacon(FAST, "Corner Cafe 5G", 149, locked = false)),
    )

    @JvmStatic fun main(args: Array<String>) {
        val fake = FakeMt7612u(); fake.air = air
        val ep0 = Os.open("$FFS/ep0", OsConstants.O_RDWR, 0)
        all(ep0, descriptors()); all(ep0, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(16).putInt(0).putInt(0).array())
        val frames = Os.open("$FFS/ep1", OsConstants.O_RDWR, 0); val answers = Os.open("$FFS/ep2", OsConstants.O_RDWR, 0); val commands = Os.open("$FFS/ep3", OsConstants.O_RDWR, 0)
        Os.open("$FFS/ep4", OsConstants.O_RDWR, 0)
        fake.startReading() // this end can't see whether the app is reading
        val ready = LinkedBlockingQueue<ByteArray>()
        thread { control(ep0, fake) }
        thread { commands(commands, fake, ready) }
        thread { while (true) { val b = ready.take(); runCatching { Os.write(answers, b, 0, b.size) }.onFailure { println("FAKE answer $it") } } }
        thread { frames(frames, fake) }
        val udc = File("/sys/class/udc").list()!!.first()
        var plugged = false; var channel = 0; var said = 0
        println("FAKE adapter ready")
        while (true) {
            if (!plugged) runCatching { File("/config/usb_gadget/wifi/UDC").writeText(udc); plugged = true; println("FAKE adapter plugged in") }.onFailure { println("FAKE adapter not yet: $it") }
            if (fake.listening && fake.channel != channel && said < 60) { channel = fake.channel; said++; println("FAKE adapter on channel $channel, silent ${fake.silent}") }
            Thread.sleep(50)
        }
    }

    private fun all(fd: FileDescriptor, b: ByteArray) { val n = Os.write(fd, b, 0, b.size); check(n == b.size) { "wrote $n of ${b.size}" } }

    private fun control(ep0: FileDescriptor, fake: FakeMt7612u) {
        val e = ByteArray(12)
        while (true) try {
            if (Os.read(ep0, e, 0, 12) < 12) continue
            if (e[8].toInt() != 4) { println("FAKE adapter event ${e[8]}"); continue }
            val b = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN)
            val type = e[0].toInt() and 0xFF; val request = e[1].toInt() and 0xFF
            val value = b.getShort(2).toInt() and 0xFFFF; val index = b.getShort(4).toInt() and 0xFFFF; val length = b.getShort(6).toInt() and 0xFFFF
            if (type and 0x80 != 0) {
                val answer = if (type and 0x60 == 0x40) fake.ask(request, value, index, length) else null
                if (answer == null) stall { Os.read(ep0, ByteArray(1), 0, 0) } else Os.write(ep0, answer, 0, minOf(answer.size, length))
            } else {
                val data = ByteArray(length)
                if (Os.read(ep0, data, 0, length) == length) { if (type and 0x60 == 0x20) fake.sendClass(request, value, index, data) else fake.send(request, value, index, data) }
            }
            if (fake.log.size > 5000) fake.log.clear()
        } catch (x: ErrnoException) { println("FAKE adapter control $x"); Thread.sleep(20) }
    }
    private fun stall(step: () -> Unit) { try { step() } catch (_: ErrnoException) {} }

    /** Each command starts with its length, so its end is known even when the last piece is a full one. */
    private fun commands(ep: FileDescriptor, fake: FakeMt7612u, ready: LinkedBlockingQueue<ByteArray>) {
        val piece = ByteArray(512); val whole = java.io.ByteArrayOutputStream()
        while (true) try {
            val n = Os.read(ep, piece, 0, 512); if (n <= 0) continue
            whole.write(piece, 0, n)
            val b = whole.toByteArray()
            val size = ((b[0].toInt() and 0xFF or (b[1].toInt() and 0xFF shl 8)) + 3) / 4 * 4 + 8
            if (b.size < size) continue
            whole.reset(); fake.command(b, 0)
            if (b[2].toInt() and 15 != 0) ready += ByteArray(16).also { fake.answer(it, 0) }.copyOf(8)
        } catch (x: ErrnoException) { whole.reset(); Thread.sleep(50) }
    }

    private fun frames(ep: FileDescriptor, fake: FakeMt7612u) {
        while (true) try {
            val b = fake.next(); if (b == null) { Thread.sleep(3); continue }
            Os.write(ep, b, 0, b.size)
        } catch (x: ErrnoException) { Thread.sleep(50) }
    }

    private fun descriptors(): ByteArray {
        fun pipe(address: Int, packet: Int) = byteArrayOf(7, 5, address.toByte(), 2, packet.toByte(), (packet shr 8).toByte(), 0)
        fun one(packet: Int) = byteArrayOf(9, 4, 0, 0, 4, -1, -1, -1, 0) + pipe(0x81, packet) + pipe(0x82, packet) + pipe(3, packet) + pipe(4, packet)
        val body = one(64) + one(512)
        return ByteBuffer.allocate(20 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putInt(20 + body.size).putInt(1 or 2 or 64).putInt(5).putInt(5).put(body).array()
    }
}
