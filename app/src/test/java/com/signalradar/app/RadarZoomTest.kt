package com.signalradar.app

import androidx.compose.ui.geometry.Offset
import com.signalradar.app.ui.*
import com.signalradar.app.scan.*
import org.junit.Assert.*
import org.junit.Test

class RadarZoomTest {
    private val mid = Offset(500f, 500f)
    private val d = Device("k", Source.BLE, "", "Device", null, "Test", -60, -60f, -59, 1L, 1L, 1, false, emptyList(), emptyList())

    @Test fun focusClampAndReset() {
        val finger = Offset(650f, 300f)
        val view = Viewport().move(finger, Offset.Zero, 3f, mid)
        assertEquals(finger, view.project(finger, mid))
        assertEquals(8f, view.move(mid, Offset.Zero, 20f, mid).zoom, 0f)
        assertEquals(Viewport(), view.move(finger, Offset.Zero, 0.1f, mid))
        assertEquals(Offset(1000f, -1000f), view.move(mid, Offset(5000f, -5000f), 1f, mid).pan)
    }

    @Test fun splitAtZoomAndPickAfterPan() {
        val list = listOf(Blip(d, mid, false, false), Blip(d.copy(key="k2"), mid + Offset(16f,0f), false, false))
        assertEquals(2, markers(list, Viewport(), mid, 50f).single().members.size)
        val zoom = Viewport(5f, Offset(60f, 0f))
        val visible = markers(list, zoom, mid, 50f)
        assertEquals(2, visible.size)
        assertEquals("k2", hits(visible, Offset(640f,500f), 35f).single().key)
        assertTrue(hits(visible, mid, 35f).isEmpty())
    }

    @Test fun denseGroupsKeepEveryKey() {
        val list = List(1000) { Blip(d.copy(key="k$it"), Offset((it%50)*20f,(it/50)*20f), false, false) }
        val groups = markers(list, Viewport(), mid, 55f)
        assertEquals(list.map { it.d.key }.toSet(), groups.flatMap { it.members }.map { it.key }.toSet())
        assertEquals(1000, groups.sumOf { it.members.size })
        assertTrue(groups.size < 200)
    }
}
