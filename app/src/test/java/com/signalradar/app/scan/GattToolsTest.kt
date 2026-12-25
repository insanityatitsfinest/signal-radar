package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class GattToolsTest {
    private fun full(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    @Before fun names() = File("src/main/assets/gatt_names.txt").useLines { GattCatalog.load(it) }

    @Test fun liveReadings() {
        fun v(id: Int, vararg b: Int) = GattValues.decode(full(id), bytes(*b))
        assertEquals("72 beats per minute", v(0x2A37, 0, 72))
        assertEquals("300 beats per minute, not touching skin", v(0x2A37, 0x05, 0x2C, 0x01))
        assertEquals("97.9 °F (36.6 °C)", v(0x2A1C, 0, 0x6E, 0x01, 0x00, 0xFF)) // 366 x 10^-1
        assertEquals("120 over 80 mmHg", v(0x2A35, 0, 120, 0, 80, 0, 93, 0))
        assertEquals("98% oxygen, pulse 61 per minute", v(0x2A5F, 0, 98, 0, 61, 0))
        assertEquals("154.3 lb (70.0 kg)", v(0x2A9D, 0, 0xB0, 0x36))
        assertEquals("Volume 50%, muted", v(0x2B7D, 128, 1, 0))
        assertNull(v(0x2A37, 0)) // cut short
        assertNull(GattStreams.sfloat(0x07FF))
        assertEquals(-1.5, GattStreams.sfloat(0xFFF1)!!, 1e-9)
    }

    @Test fun notesExplainPrivateItems() {
        val code = "12345678-1234-5678-abcd-0123456789ac"
        val r = GattReport.from(listOf("12345678-1234-5678-abcd-0123456789ab" to listOf(
            FoundItem(code, 0x1A, listOf(full(0x2902), full(0x2901), full(0x2904))))))
        val item = r.with(0, bytes(0xD2, 0x00), null).withNote(0, 0, bytes(1, 0), null).withNote(0, 1, "Water level".toByteArray(), null)
            .withNote(0, 2, bytes(6, 0xFF, 0xAD, 0x27, 1, 0, 0), null).items.single()
        assertEquals("21%", item.value) // 210 x 10^-1 percent, as the device itself says
        assertEquals("Water level", item.label)
        assertEquals(listOf("On", "Water level", "Whole number in %"), item.notes.map { it.value })
        assertEquals("read, write, live updates", item.uses)
        assertEquals("Private note", GattNotesOnItems.info(code).name)
    }

    @Test fun typedValuesBecomeBytes() {
        fun hex(k: GattWrite.Kind, s: String, n: Int = 1) = GattValues.hex(GattWrite.bytes(k, s, n))
        assertEquals("48 69", hex(GattWrite.Kind.TEXT, "Hi"))
        assertEquals("01 FF A0", hex(GattWrite.Kind.HEX, "0x01, ff a0"))
        assertEquals("2C 01", hex(GattWrite.Kind.NUMBER, "300", 2))
        assertEquals("FF", hex(GattWrite.Kind.NUMBER, "-1"))
        assertEquals("01", hex(GattWrite.Kind.SWITCH, "on"))
        for ((k, s) in listOf(GattWrite.Kind.HEX to "0", GattWrite.Kind.HEX to "zz", GattWrite.Kind.NUMBER to "256", GattWrite.Kind.NUMBER to "1.5"))
            assertThrows(s, IllegalArgumentException::class.java) { GattWrite.bytes(k, s, 1) }
    }

    @Test fun riskyItemsGetTheStrongWarning() {
        fun risk(service: String, item: String) = GattWrite.risk(GattCatalog.service(service), GattCatalog.characteristic(item))
        val ota = "1d14d6ee-fd63-4fa1-bfa4-8f47b42119f0"
        assertEquals(GattWrite.Risk.HIGH, risk(ota, "f7bf3564-fb6d-4e53-88a4-5e37e0326063"))
        assertEquals(GattWrite.Risk.HIGH, risk("06caf9c0-74d3-454f-9be9-e30cd999c17a", "f9a98c15-c651-4f34-b656-d100bf58004f")) // factory reset
        assertEquals(GattWrite.Risk.HIGH, risk("420b9b40-457d-4abe-a3bf-71609d79581b", "c830ee3e-0e32-4780-a51d-b1b0b38089a4"))
        assertEquals(GattWrite.Risk.HIGH, risk("0xFE59", "8ec90001-f315-4f60-9fb8-838830daea50"))
        assertEquals(GattWrite.Risk.UNKNOWN, risk("06caf9c0-74d3-454f-9be9-e30cd999c17a", "f9a98c15-c651-4f34-b656-d100bf580048"))
        assertEquals(GattWrite.Risk.UNKNOWN, risk("12345678-1234-5678-abcd-0123456789ab", "12345678-1234-5678-abcd-0123456789ac"))
        assertEquals(GattWrite.Risk.NORMAL, risk("0x1802", "0x2A06"))
    }

    @Test fun broadcastsReadInPlainWords() {
        val raw = bytes(2, 0x01, 0x06, 3, 0x03, 0x0F, 0x18, 5, 0x09, 'D'.code, 'e'.code, 'm'.code, 'o'.code, 5, 0xFF, 0x4C, 0x00, 1, 2, 2, 0x0A, 0xF8, 0, 0, 0)
        val p = Broadcast.read(raw)
        assertEquals(listOf("Flags", "Services it has", "Name", "Maker's data", "Transmit power"), p.map { it.name })
        assertEquals("Discoverable, Bluetooth LE only", p[0].text)
        assertEquals("Battery", p[1].text)
        assertEquals("Demo", p[2].text)
        assertEquals("Apple, Inc., 2 bytes only they can explain", p[3].text)
        assertEquals("-8 dBm", p[4].text)
        assertTrue(Broadcast.read(bytes(9, 1)).isEmpty())
        val long = ByteArray(18).also { it[0] = 17; it[1] = 7 } + ByteArray(0)
        java.util.UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e").let { u ->
            val b = java.nio.ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array().reversedArray()
            b.copyInto(long, 2)
        }
        assertEquals("Nordic UART Service", Broadcast.read(long).single().text)
    }
}
