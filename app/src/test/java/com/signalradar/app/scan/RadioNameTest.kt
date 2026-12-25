package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Test

class RadioNameTest {
    private val d = Device("test", Source.BLE, "00:00:5E:00:53:EF", null, null, "BLE device", -54,
        -54f, -59, 0L, 0L, 1, false, emptyList(), emptyList())
    private val peer = d.copy(source = Source.CLASSIC, name = "Speaker")
    @Test fun samePublicAddressOnly() {
        assertEquals("Speaker", resolveRadio(d, peer).name)
        assertNotEquals("Speaker", resolveRadio(d.copy(randomizedAddress = true), peer).name)
        assertNotEquals("Speaker", resolveRadio(d, peer.copy(address = "00:00:5E:00:53:00")).name)
        assertEquals("Original", resolveRadio(d.copy(name = "Original"), peer).name)
    }
    @Test fun pairedNameAndFallback() {
        assertEquals("Accessory", resolveRadio(d.copy(learned = Learned(name = "Accessory")), null).name)
        assertTrue(resolveRadio(d.copy(randomizedAddress = true), null).displayName.contains("53:EF"))
    }
    @Test fun standardUuidOnly() {
        assertEquals(0x2A00, GattCatalog.number("00002a00-0000-1000-8000-00805f9b34fb"))
        assertNull(GattCatalog.number("00002a00-1111-1000-8000-00805f9b34fb"))
        assertEquals("Battery Level", GattCatalog.characteristics[GattCatalog.number("0x2A19")!!])
    }
    @Test fun makerModelAndTypeFromTheDevice() {
        val said = Learned(name = "N/A", maker = "Example Audio, Inc.", model = "EA-100", type = "Earbuds / headphones")
        val r = resolveRadio(d.copy(learned = said), null)
        assertEquals("Example Audio EA-100", r.displayName)
        assertEquals("Example Audio · Earbuds / headphones", r.summary) // the model is already in the name
        val named = resolveRadio(d.copy(name = "Kitchen", learned = said), null)
        assertEquals("Kitchen", named.displayName)
        assertEquals("Example Audio · EA-100 · Earbuds / headphones", named.summary)
        // A name that's only an address loses to what the device reported.
        assertEquals("Example Audio EA-100", resolveRadio(d.copy(name = "00:00:5E:00:53:EF", learned = said), null).displayName)
        // Without anything better, the broadcast name still shows.
        assertEquals("BLE", resolveRadio(d.copy(name = "BLE"), null).displayName)
    }
    @Test fun knownServiceNamesTheMakerWithoutConnecting() {
        val r = resolveRadio(d.copy(randomizedAddress = true, recentServices = listOf("e276967f-ea8a-478a-a92e-d78f5dd15dd5")), null)
        assertEquals("Puffco Vaporizer · 53:EF", r.displayName)
        assertEquals("Vaporizer", r.category)
        assertEquals("Heart rate sensor", resolveRadio(d.copy(recentServices = listOf("0x180D Heart Rate")), null).category)
        assertEquals("Watch", resolveRadio(d.copy(category = "Watch", recentServices = listOf("0x180D Heart Rate")), null).category)
    }
    @Test fun learnedSurvivesStorage() {
        val l = Learned("A\tB", null, "M1", null)
        assertEquals("addr" to Learned("A B", null, "M1", null), Learned.decode(l.encode("addr")))
        assertNull(Learned.decode("junk"))
        assertEquals(Learned("New", "Maker", "M1"), Learned(name = "New").over(Learned("Old", "Maker", "M1")))
    }
}
