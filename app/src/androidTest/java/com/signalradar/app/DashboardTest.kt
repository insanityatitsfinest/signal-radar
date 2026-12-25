package com.signalradar.app

import androidx.compose.ui.test.*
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
}
