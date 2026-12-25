package com.signalradar.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source
import com.signalradar.app.ui.AppRoot
import com.signalradar.app.ui.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Looking at a device's page must not reset the list you came from. */
@RunWith(AndroidJUnit4::class)
class KeptFilterTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun device(source: Source, name: String, i: Int) = Device(
        source.name + i, source, "00:00:5E:00:53:%02X".format(i), name, null, "Test device", -50 - i, -50f - i, -59,
        System.currentTimeMillis(), System.currentTimeMillis(), 1, false, emptyList(), emptyList(),
    )

    private fun start() {
        val list = List(30) { device(Source.BLE, "Gadget %02d".format(it), it) } +
            List(3) { device(Source.WIFI, "Network $it", 40 + it) }
        rule.setContent { AppTheme { AppRoot(true, MutableStateFlow(list)) {} } }
        rule.onNodeWithText("Devices").performClick()
    }

    @Test fun filterSortAndScrollSurviveOpeningADevice() {
        start()
        rule.onNodeWithText("BLE 30").performClick()
        rule.onNodeWithText("Name").performClick()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        rule.onNodeWithText("Gadget 21").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("BLE 30").assertIsSelected()
        rule.onNodeWithText("Name").assertIsSelected()
        rule.onNodeWithText("Gadget 21").assertIsDisplayed()
        rule.onNodeWithText("Gadget 01").assertDoesNotExist()
        rule.saveShot("filter-kept")
    }

    @Test fun searchSurvivesOpeningADeviceAndChangingTabs() {
        start()
        rule.onNode(hasSetTextAction()).performTextInput("network")
        rule.onNodeWithText("Network 1").performClick()
        rule.onNodeWithContentDescription("Back").assertIsDisplayed() // the device's page is open
        rule.waitForIdle()
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.onNode(hasSetTextAction()).assertTextContains("network")
        rule.onNodeWithText("Tools").performClick()
        rule.onNodeWithText("Devices").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains("network")
        rule.onNodeWithText("Network 1").assertExists()
        rule.onNodeWithText("Gadget 01").assertDoesNotExist()
    }
}
