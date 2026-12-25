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

    @Test fun timeRadarGeometry() {
        val now = System.currentTimeMillis()
        val devices = List(120) { i ->
            Device("s$i", Source.ALPR, "", null, null, "", null, null, -60, now, now,
                1, false, emptyList(), emptyList(), geoBearingDeg = i * 3.0, geoDistanceM = i + 5.0)
        }
        // Same frame method in both runs. Force a miss on every frame for the baseline.
        fun run(cached: Boolean): Pair<Long, Float> {
            val layout = com.signalradar.app.ui.RadarLayout()
            var sum = 0f
            val start = System.nanoTime()
            repeat(600) { frame ->
                val blips = layout.frame(devices, (frame / 6).toFloat(), 100.0, 900f, 900f,
                    true, if (cached) frame / 30L else frame.toLong())
                sum += blips[frame % 120].pos.x
            }
            return (System.nanoTime() - start) to sum
        }
        val before = mutableListOf<Long>()
        val after = mutableListOf<Long>()
        repeat(12) { i ->
            val first = run(i % 2 == 0)
            val second = run(i % 2 != 0)
            assertEquals(first.second, second.second, 0f)
            if (i >= 3) {
                before.add(if (i % 2 == 0) second.first else first.first)
                after.add(if (i % 2 == 0) first.first else second.first)
            }
        }
        println("RADAR_REPLAY frames=600 devices=120 uncachedNs=${before.sorted()[4]} cachedNs=${after.sorted()[4]}")
    }
}
