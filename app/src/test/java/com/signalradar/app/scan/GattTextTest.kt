package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class GattTextTest {
    private fun full(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Before fun names() = File("src/main/assets/gatt_names.txt").useLines { GattCatalog.load(it) }

    @Test fun peakProLayoutHasNoBareCodes() {
        // The services and items a Puffco Peak Pro lists, as published. No values from a real device.
        val r = GattReport.of(listOf(
            full(0x1800) to listOf(0x2A00, 0x2A01, 0x2A04, 0x2AC9).map { full(it) to 0x02 },
            full(0x1801) to listOf(full(0x2A05) to 0x20),
            "420b9b40-457d-4abe-a3bf-71609d79581b" to listOf(
                "c830ee3e-0e32-4780-a51d-b1b0b38089a4" to 0x08, "58b0a7aa-d89f-4bf2-961d-0d892d7439d8" to 0x02,
                "4daad5ae-8a9e-417d-924d-b237ac64ad9c" to 0x02, "a5fa5a5d-f28e-47d9-b95b-f82c06177503" to 0x02),
        ))
        assertEquals(listOf("Basic device info", "Service list updates", "Puffco device details"), r.sections.map { it.info.name })
        assertEquals(listOf("Device name", "Device type", "Connection timing", "Private addresses only", "Service list changed",
            "Trigger", "Firmware version", "Firmware fingerprint", "Serial number"), r.items.map { it.info.name })
        assertTrue(r.items.all { it.info.meaning != null })
        assertTrue(r.items.last().info.personal)
        assertEquals("AB", r.with(6, "AB".toByteArray(), null).items[6].value)
        assertNull(r.with(6, bytes(1, 2), null).items[6].value) // not text, so it's shown as a guess
        assertFalse(r.toRead().any { it.info.name == "Trigger" })
        val l = r.with(0, "Demo".toByteArray(), null).learned()
        assertEquals(Learned("Demo", "Puffco", null, "Vaporizer"), l)
    }

    @Test fun codesAreExplainedOrCalledPrivate() {
        assertEquals("Bluetooth standard", GattCatalog.service("0x180F").origin.label)
        assertEquals(GattOrigin.COMPANY, GattCatalog.service("0xFEED").origin)
        assertTrue(GattCatalog.service("0xFEED").meaning!!.contains("Tile"))
        assertEquals(GattOrigin.PRIVATE, GattCatalog.service("12345678-1234-5678-abcd-0123456789ab").origin)
        assertEquals("Unregistered service", GattCatalog.service("0xFFE0").name)
        assertEquals("Heater temperature", GattCatalog.characteristic("f9a98c15-c651-4f34-b656-d100bf580025").name)
        assertEquals("Private item", GattCatalog.characteristic("f9a98c15-c651-4f34-b656-d100bf5800ff").name)
        assertTrue(GattCatalog.characteristics.size > 450)
        assertTrue(GattCatalog.services.keys.containsAll(GattText.services.keys))
        assertTrue(GattCatalog.characteristics.keys.containsAll(GattText.characteristics.keys))
    }

    @Test fun valuesReadAsText() {
        fun v(id: Int, vararg b: Int) = GattValues.decode(full(id), bytes(*b))
        assertEquals("80%", v(0x2A19, 80))
        assertEquals("Earbuds / headphones", v(0x2A01, 0x41, 0x09))
        assertEquals("Not set", v(0x2A01, 0, 0))
        assertEquals("Every 15 to 30 ms, gives up after 4.0 s", v(0x2A04, 12, 0, 24, 0, 0, 0, 0x90, 1))
        assertEquals("No preference", v(0x2A04, 0xFF, 0xFF, 0xFF, 0xFF, 0, 0, 0xFF, 0xFF))
        assertEquals("Yes", v(0x2AC9, 0))
        assertEquals("-8 dBm", v(0x2A07, 0xF8))
        assertEquals("70.7 °F (21.5 °C)", v(0x2A6E, 0x66, 0x08))
        assertEquals("1013.2 hPa", v(0x2A6D, 0xD0, 0x75, 0x0F, 0x00))
        assertEquals("Google, product 0x1234, version 0x0100", v(0x2A50, 1, 0xE0, 0, 0x34, 0x12, 0, 1))
        assertEquals("1.2.3", GattValues.decode(full(0x2A26), "1.2.3\u0000\u0000".toByteArray()))
        assertNull(GattValues.decode("12345678-1234-5678-abcd-0123456789ab", bytes(1, 2)))
        assertEquals("Empty", v(0x2A19))
    }

    @Test fun unknownValuesGetGuesses() {
        val now = 1_798_000_000_000L
        fun g(vararg b: Int) = GattValues.guesses(bytes(*b), now).toMap()
        assertEquals(mapOf("On or off" to "On", "Whole number" to "1"), g(1))
        assertEquals("200, or -56", g(200)["Whole number"])
        assertEquals("287", g(0x00, 0x80, 0x8F, 0x43)["Decimal"])
        assertEquals("OK", g('O'.code, 'K'.code)["Text"])
        assertTrue("Date" in g(0x80, 0x43, 0x6D, 0x38 + 0x33)) // 1_802_322_816 is inside the next year
        assertTrue(g(1, 2, 3).isEmpty())
        assertTrue(g().isEmpty())
    }

    @Test fun placeholdersAreNotNames() {
        for (bad in listOf(null, " ", "N/A", "AA:BB:CC:DD:EE:FF", "AABBCCDDEEFF", "--")) assertFalse("$bad", meaningful(bad))
        for (good in listOf("Speaker", "WH-1000XM4", "TV", "Decade")) assertTrue(good, meaningful(good))
    }
}
