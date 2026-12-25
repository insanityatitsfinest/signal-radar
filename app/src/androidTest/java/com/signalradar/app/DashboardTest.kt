package com.signalradar.app

import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.signalradar.app.ui.*
import com.signalradar.app.scan.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*

@RunWith(AndroidJUnit4::class)
class DashboardTest {
    @get:Rule val rule = createComposeRule()

    @Test fun dashboardFiltersAndHistory() {
        var open = false
        val time = System.currentTimeMillis()
        val d = Device("local", Source.BLE, "", "Demo", null, "Test", -65, -65f,
            -59, time, time, 1, false, emptyList(), emptyList())
        rule.setContent { AppTheme { RadarScreen(listOf(d), {}, { open = true }) } }
        rule.onNodeWithText("Review").performClick()
        rule.onNodeWithText("0 on radar", substring = true).assertExists()
        rule.onNodeWithText("Review").performClick()
        rule.onNodeWithText("1 on radar", substring = true).assertExists()
        rule.onNodeWithText("History ›").performClick()
        rule.runOnIdle { assertTrue(open) }
    }

    @Test fun pinchResetAndOpenOverlappingDevices() {
        var opened = ""
        val now = System.currentTimeMillis()
        val radios = List(180) { i -> Device("id$i", Source.BLE, "addr$i", "Demo $i", null,
            "Test", -65, -65f, -59, now, now, 1, false, emptyList(), emptyList(),
            geoDistanceM = 0.15, geoBearingDeg = 90.0) }
        rule.setContent { AppTheme { RadarScreen(radios, { opened = it }) } }
        rule.onNodeWithText("180 on radar", substring = true).assertExists()
        rule.onNodeWithTag("radar").performTouchInput {
            down(0, center - Offset(40f,0f))
            down(1, center + Offset(40f,0f))
            for (i in 1..6) {
                updatePointerTo(0, center - Offset(40f + i*15f,0f))
                updatePointerTo(1, center + Offset(40f + i*15f,0f))
                move()
            }
            up(1); up(0)
        }
        rule.onNodeWithTag("zoom").assertTextEquals("3.3×")
        rule.onNodeWithText("Reset").performScrollTo().performClick()
        rule.onNodeWithTag("zoom").assertTextEquals("1.0×")
        rule.onNodeWithTag("radar").performTouchInput { click(center + Offset(width * 0.038f, 0f)) }
        // detectTapGestures delays a single tap until the double-tap window expires.
        rule.mainClock.advanceTimeBy(600L)
        rule.waitUntil(timeoutMillis = 4000L) {
            rule.onAllNodesWithText("Devices (180)").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Devices (180)").assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("addr179")
        rule.onNodeWithText("Demo 179").performClick()
        rule.runOnIdle { assertEquals("id179", opened) }
    }

    @Test fun repeatedTapOpensDetails() {
        var opened = 0
        val now = System.currentTimeMillis()
        val d = Device("id", Source.BLE, "addr", "Demo", null, "Test", -65, -65f,
            -59, now, now, 1, false, emptyList(), emptyList(), geoDistanceM = 0.15, geoBearingDeg = 90.0)
        rule.setContent { AppTheme { RadarScreen(listOf(d), { opened++ }) } }
        val radar = rule.onNodeWithTag("radar")
        radar.performTouchInput { click(center + Offset(width * 0.038f, 0f)) }
        rule.mainClock.advanceTimeBy(600L)
        rule.runOnIdle { assertEquals(0, opened) }
        radar.performTouchInput { click(center + Offset(width * 0.038f, 0f)) }
        rule.mainClock.advanceTimeBy(600L)
        rule.runOnIdle { assertEquals(1, opened) }
        radar.performTouchInput { doubleClick(center + Offset(width * 0.038f, 0f)) }
        rule.runOnIdle { assertEquals(2, opened) }
    }
}
