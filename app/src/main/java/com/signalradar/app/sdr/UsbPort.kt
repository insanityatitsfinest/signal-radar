package com.signalradar.app.sdr

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/** The real cable: Android's USB host mode. Needs the user's permission for the device, but no root. */
class UsbPort private constructor(
    private val link: UsbDeviceConnection, private val face: UsbInterface, private val kind: Kind,
    private val inputs: List<UsbEndpoint>, private val outputs: List<UsbEndpoint>,
) : UsbPipe {
    /** What's on the cable. [slots] pieces of [size] bytes can wait at the phone's end. */
    enum class Kind(val label: String, internal val slots: Int, internal val size: Int) { HACKRF("the HackRF", 12, 8 * HackRf.BLOCK), WIFI("the adapter", 24, 32768) }
    val outPipes get() = outputs.size
    /** A USB 3 connection. */
    val fast get() = inputs[0].maxPacketSize >= 1024
    private class Slot(val request: UsbRequest, val buffer: ByteBuffer)
    private val slots = ArrayList<Slot>()
    /** Which requests the firmware knows: the device's release number, 0x0107 for example. */
    val apiVersion: Int = link.rawDescriptors?.takeIf { it.size >= 14 }?.let { (it[12].toInt() and 0xFF) or ((it[13].toInt() and 0xFF) shl 8) } ?: 0

    override fun send(request: Int, value: Int, index: Int, data: ByteArray?): Boolean {
        val n = data?.size ?: 0
        return link.controlTransfer(UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR, request, value, index, data, n, 1000) == n
    }
    override fun sendClass(request: Int, value: Int, index: Int, data: ByteArray) =
        link.controlTransfer(UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS, request, value, index, data, data.size, 1000) == data.size
    /** The first outgoing pipe is for commands, the second incoming one for the answers. The others stay unused. */
    override fun command(data: ByteArray, timeoutMs: Int) = outputs.isNotEmpty() && link.bulkTransfer(outputs[0], data, data.size, timeoutMs) == data.size
    override fun answer(into: ByteArray, timeoutMs: Int) = if (inputs.size < 2) 0 else link.bulkTransfer(inputs[1], into, into.size, timeoutMs).coerceAtLeast(0)

    override fun ask(request: Int, value: Int, index: Int, length: Int): ByteArray? {
        val b = ByteArray(length)
        val n = link.controlTransfer(UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR, request, value, index, b, length, 1000)
        return if (n < 0) null else b.copyOf(n)
    }

    /** Several requests wait in line at the phone's end, so nothing is lost while the app is working on the last one. */
    override fun startReading() {
        stopReading()
        repeat(kind.slots) {
            val r = UsbRequest()
            if (!r.initialize(link, inputs[0])) { r.close(); return@repeat }
            val s = Slot(r, ByteBuffer.allocateDirect(kind.size))
            r.clientData = s
            if (r.queue(s.buffer)) slots += s else r.close()
        }
        if (slots.isEmpty()) throw IOException("The phone wouldn't start reading from ${kind.label}")
    }

    override fun read(into: ByteArray, timeoutMs: Int): Int {
        if (slots.isEmpty()) throw IOException("Not reading")
        val done = try { link.requestWait(timeoutMs.toLong()) } catch (_: TimeoutException) { return 0 }
        val s = done?.clientData as? Slot ?: throw IOException("${kind.label.replaceFirstChar { it.uppercase() }} was unplugged")
        if (s !in slots) return 0 // left over from before
        val n = minOf(s.buffer.position(), into.size)
        s.buffer.flip(); s.buffer.get(into, 0, n); s.buffer.clear()
        if (!s.request.queue(s.buffer)) throw IOException("${kind.label.replaceFirstChar { it.uppercase() }} was unplugged")
        return n
    }

    override fun stopReading() {
        if (slots.isEmpty()) return
        val mine = slots.toMutableSet(); slots.clear()
        mine.forEach { runCatching { it.request.cancel() } }
        // Android hands cancelled requests back one by one. Collect them so they don't turn up in the next job.
        val end = System.nanoTime() + 500_000_000
        val back = HashSet<Slot>()
        while (back.size < mine.size && System.nanoTime() < end) {
            val r = try { link.requestWait(100) } catch (_: TimeoutException) { break } catch (_: Exception) { break }
            (r?.clientData as? Slot)?.let { back += it } ?: break
        }
        mine.forEach { runCatching { it.request.close() } }
    }

    override fun close() {
        runCatching { stopReading() }
        runCatching { link.releaseInterface(face) }
        link.close()
    }

    companion object {
        @Throws(IOException::class) fun open(usb: UsbManager, d: UsbDevice, kind: Kind): UsbPort {
            fun UsbInterface.pipes(direction: Int) = (0 until endpointCount).map { getEndpoint(it) }.filter { it.direction == direction && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val face = (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && it.pipes(UsbConstants.USB_DIR_IN).isNotEmpty() }
                ?: throw IOException("${if (kind == Kind.HACKRF) "This HackRF" else "This adapter"} looks different from what the app knows")
            val inputs = face.pipes(UsbConstants.USB_DIR_IN)
            if (inputs[0].maxPacketSize < 512) throw IOException("The cable or adapter is too slow for it. Use a USB 2.0 or faster data cable.")
            val link = usb.openDevice(d) ?: throw IOException("Android wouldn't open it. Unplug it and plug it back in.")
            if (!link.claimInterface(face, true)) { link.close(); throw IOException("Another app is using ${kind.label}. Close that app and try again.") }
            return UsbPort(link, face, kind, inputs, face.pipes(UsbConstants.USB_DIR_OUT))
        }
    }
}
