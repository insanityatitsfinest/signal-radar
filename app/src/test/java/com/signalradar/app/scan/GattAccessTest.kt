package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Test

class GattAccessTest {
    private fun device(source: Source, connectable: Boolean?) = Device(
        "k", source, "00:00:5E:00:53:01", "Thing", null, "Test", -50, -50f, -59, 0, 0, 1, false, emptyList(), emptyList(), connectable = connectable,
    )

    @Test fun lowEnergyDevicesOpenUnlessTheyOnlyBroadcast() {
        assertTrue(GattAccess.of(device(Source.BLE, true), null, false)!!.open)
        assertTrue(GattAccess.of(device(Source.BLE, null), null, false)!!.open)
        val shy = GattAccess.of(device(Source.BLE, false), null, false)!!
        assertFalse(shy.open)
        assertTrue(shy.canTry)
        assertTrue(shy.reason!!.contains("only broadcasting") && shy.next!!.contains("press its button"))
        assertTrue("Paired ones open anyway", GattAccess.of(device(Source.BLE, false), null, true)!!.open)
    }

    @Test fun classicOnlyDevicesSayWhy() {
        val speaker = GattAccess.of(device(Source.CLASSIC, false), null, true)!!
        assertFalse(speaker.open)
        assertFalse(speaker.canTry)
        assertTrue(speaker.reason!!.contains("classic Bluetooth"))
        assertTrue("Speaks both", GattAccess.of(device(Source.CLASSIC, true), null, false)!!.open)
        assertTrue("Also heard over LE", GattAccess.of(device(Source.CLASSIC, null), device(Source.BLE, true), false)!!.open)
    }

    @Test fun otherSignalsHaveNoGatt() = assertNull(GattAccess.of(device(Source.WIFI, null), null, false))
}
