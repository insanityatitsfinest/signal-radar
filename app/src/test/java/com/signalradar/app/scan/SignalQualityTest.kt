package com.signalradar.app.scan

import org.junit.Assert.*
import org.junit.Test

class SignalQualityTest {
    private fun circle(level: (Int) -> Int): Float? {
        val recorder = SweepRecorder()
        repeat(36) { i -> assertTrue(recorder.record(i * 10f + 5f, level(i), i * 500L, i * 500L)) }
        return recorder.estimate()
    }

    @Test fun rejectFlatAndNoisyCircles() {
        for (level in -95..-36) {
            assertNull(circle { level })
            assertNull(circle { level + it % 3 })
        }
        assertNull(circle { if (it == 8) -30 else -70 })
        assertNull(circle { if (it % 18 in 4..8) -50 else -70 })
    }

    @Test fun acceptDistinctPeakIncludingNorth() {
        repeat(36) { peak ->
            val result = circle { if ((it + 38 - peak) % 36 <= 4) -52 else -70 }
            assertEquals(peak * 10f + 5f, requireNotNull(result), 0.1f)
        }
    }

    @Test fun oneObservationCannotPopulateACircle() {
        val recorder = SweepRecorder()
        val accepted = (0 until 100).count { recorder.record(it * 3.6f, -65, 0L, it * 120L) }
        assertEquals(1, accepted)
        assertNull(recorder.estimate())
        assertFalse(recorder.record(30f, -50, 1L, 1502L))
        assertFalse(recorder.record(30f, -50, 3000L, 2999L))
    }

    @Test fun staleSignalCannotDriveBeeperOrBearing() {
        val d = Device("test", Source.BLE, "", null, null, "", -60, -60f,
            -60, 0L, 0L, 1, false, emptyList(), emptyList(), estBearingDeg = 25f)
        assertTrue(d.audibleAt(15000L))
        assertFalse(d.audibleAt(15001L))
        assertFalse(d.audibleAt(-1L))
        assertNull(d.bearingAtTime(30001L))
        assertNull(d.copy(signalAt = 120001L).bearingAtTime(120001L))
        assertEquals(25f, requireNotNull(d.bearingAtTime(2000L)), 0f)
    }

    @Test fun radarFrameReplay() {
        val cache = com.signalradar.app.ui.RadarLayout()
        val now = System.currentTimeMillis()
        val devices = List(120) { i ->
            Device("d$i", Source.BLE, "", null, null, "", -60, -60f, -60, now, now,
                1, false, emptyList(), emptyList(), geoBearingDeg = i * 3.0, geoDistanceM = 5.0 + i)
        }
        var builds = 0
        var previous: Any? = null
        repeat(3600) { frame ->
            val tick = frame / 30L
            val uncached = com.signalradar.app.ui.RadarLayout()
                .frame(devices, 0f, 100.0, 900f, 900f, true, tick)
            val actual = cache.frame(devices, 0f, 100.0, 900f, 900f, true, tick)
            assertEquals(120, actual.size)
            assertEquals(uncached, actual)
            if (actual !== previous) builds++
            previous = actual
        }
        assertEquals(120, builds)
        val rotated = cache.frame(devices, 90f, 100.0, 900f, 900f, true, 119L)
        assertNotEquals(previous, rotated)
        assertNotEquals(rotated, cache.frame(devices, 90f, 100.0, 720f, 720f, true, 119L))
    }
}
