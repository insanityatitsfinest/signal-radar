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
}
