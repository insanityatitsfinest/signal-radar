package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Test

class RadioNameTest {
    private val d = Device("test", Source.BLE, "0C:21:64:C7:76:EF", null, null, "BLE device", -54,
        -54f, -59, 0L, 0L, 1, false, emptyList(), emptyList())
    private val peer = d.copy(source = Source.CLASSIC, name = "Speaker")
    @Test fun samePublicAddressOnly() {
        assertEquals("Speaker", resolveRadio(d, peer).name)
        assertNotEquals("Speaker", resolveRadio(d.copy(randomizedAddress = true), peer).name)
        assertNotEquals("Speaker", resolveRadio(d, peer.copy(address = "0C:21:64:00:00:00")).name)
        assertEquals("Original", resolveRadio(d.copy(name = "Original"), peer).name)
    }
    @Test fun pairedNameAndFallback() {
        assertEquals("Accessory", resolveRadio(d.copy(gattName = "Accessory"), null).name)
        assertTrue(resolveRadio(d.copy(randomizedAddress = true), null).displayName.contains("76:EF"))
    }
    @Test fun standardUuidOnly() {
        assertEquals(0x2A00, GattCatalog.number("00002a00-0000-1000-8000-00805f9b34fb"))
        assertNull(GattCatalog.number("00002a00-1111-1000-8000-00805f9b34fb"))
        assertEquals("Battery Level", GattCatalog.characteristics[GattCatalog.number("0x2A19")!!])
    }
}
