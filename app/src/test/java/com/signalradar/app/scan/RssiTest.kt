package com.signalradar.app.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RssiTest {

    @Test
    fun oneMetreAtMeasuredPower() {
        assertEquals(1.0, Rssi.distance(-59f, -59, 3.0), 0.01)
    }

    @Test
    fun indoorsReadsCloserThanOutdoors() {
        val inside = Rssi.distance(-80f, -59, 3.0)
        val outside = Rssi.distance(-80f, -59, 2.2)
        assertTrue("indoors $inside should be less than outdoors $outside", inside < outside)
    }

    @Test
    fun rangesAreRound() {
        assertEquals("1–5 m", Rssi.formatRange(2.6))
        assertEquals("5–20 m", Rssi.formatRange(10.0))
        assertEquals("under 1 m", Rssi.formatRange(0.4))
        assertEquals("under 2 m", Rssi.formatRange(1.0))
        assertEquals("—", Rssi.formatRange(null))
        assertEquals("3.2 m", Rssi.formatRange(3.24, measured = true))
    }

    @Test
    fun ringLabels() {
        assertEquals("1 m", Rssi.formatRound(1.0))
        assertEquals("25 m", Rssi.formatRound(25.0))
        assertEquals("2 km", Rssi.formatRound(2000.0))
    }
}
