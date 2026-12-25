package com.signalradar.app

import com.signalradar.app.scan.*
import com.signalradar.app.ui.advertisedServices
import org.junit.Test
import org.junit.Assert.*

class AdvertisementTest {
    @Test fun unpairedBroadcastsShowOnlyServiceIds() {
        val device = Device("ble", Source.BLE, "", null, null, "Test", -70, -70f, -59,
            0L, 0L, 1, false, emptyList(), emptyList())
        assertTrue(advertisedServices(device).isEmpty())
        val custom = "12345678-1234-5678-abcd-0123456789ab"
        val details = listOf("Connectable" to "no", "Service data 0x180F" to "private",
            "Services" to "0x180F Battery\n$custom\n$custom\n")
        assertEquals(listOf("0x180F Battery", custom), advertisedServices(device.copy(details = details)))
    }

    @Test fun characteristicListKeepsDuplicateInstances() {
        val r = GattReport.of(listOf("0000180f-0000-1000-8000-00805f9b34fb" to listOf(level to 0x02, level to 0x12)))
        assertEquals(2, r.itemCount)
        val read = r.with(1, byteArrayOf(80), null)
        assertNull(read.items[0].value)
        assertEquals("80%", read.items[1].value)
        assertEquals("read, live updates", read.items[1].uses)
    }
    private val level = "00002a19-0000-1000-8000-00805f9b34fb"
}
