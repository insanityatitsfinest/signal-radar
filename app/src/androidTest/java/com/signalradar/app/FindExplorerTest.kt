package com.signalradar.app

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source
import com.signalradar.app.ui.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Opens the real app and gets to the GATT explorer the way a person would, by tapping what's on the first screen. */
@RunWith(AndroidJUnit4::class)
class FindExplorerTest {
    private val rule = createAndroidComposeRule<MainActivity>()
    private val allow = object : ExternalResource() {
        override fun before() {
            val tools = InstrumentationRegistry.getInstrumentation()
            for (p in listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES))
                tools.uiAutomation.grantRuntimePermission(tools.targetContext.packageName, p)
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(allow).around(rule)

    private fun appears(text: String, seconds: Long) = rule.waitUntil(seconds * 1000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** The live radar never stops moving, so there the clock is moved by hand instead of waiting for things to settle. */
    private fun onRadar(what: String, seconds: Int = 30, ok: () -> Unit) {
        rule.mainClock.autoAdvance = false
        repeat(seconds * 10) {
            if (runCatching(ok).isSuccess) return
            rule.mainClock.advanceTimeBy(100)
            Thread.sleep(100)
        }
        throw AssertionError("Not there: $what")
    }

    @Test fun fromTheFirstScreenToAValue() {
        onRadar("GATT explorer on the first screen") { rule.onNodeWithText("GATT explorer").assertIsDisplayed() }
        rule.onNodeWithText("Version", substring = true).assertIsDisplayed()
        rule.saveShot("start-1-first-screen")
        rule.onNodeWithText("GATT explorer").performClick()
        onRadar("The list to pick from") { rule.onNodeWithText("Pick a device to look inside").assertIsDisplayed() }
        rule.mainClock.autoAdvance = true
        assumeTrue(InstrumentationRegistry.getArguments().getString("gadget") == "true")
        appears("Test gadget", 60)
        rule.saveShot("start-2-pick")
        rule.onNodeWithText("Test gadget").performClick()
        rule.onNodeWithText("Connect").performClick()
        appears("Read everything", 45)
        rule.onNodeWithText("Read everything").performClick()
        rule.waitUntil(45_000) {
            runCatching { rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("EA-100", substring = true)) }.isSuccess
        }
        rule.saveShot("start-3-values")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Pick a device to look inside").assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Back").performClick()
        onRadar("The first screen again") { rule.onNodeWithText("Version", substring = true).assertIsDisplayed() }
    }
}

/** The other ways in, and what the app says when there isn't one. */
@RunWith(AndroidJUnit4::class)
class ExplorerEntryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun device(source: Source, name: String, i: Int, connectable: Boolean?) = Device(
        source.name + i, source, "00:00:5E:00:53:%02X".format(i), name, null, "Test device", -50 - i, -50f - i, -59,
        System.currentTimeMillis(), System.currentTimeMillis(), 1, false, emptyList(), emptyList(), connectable = connectable,
    )
    private val list = listOf(
        device(Source.BLE, "Lamp", 1, true), device(Source.BLE, "Beacon tag", 2, false),
        device(Source.CLASSIC, "Car stereo", 3, false), device(Source.WIFI, "Home network", 4, null),
    )

    @Test fun everyWayInAndEveryReason() {
        rule.setContent { AppTheme { AppRoot(true, MutableStateFlow(list)) {} } }
        rule.onNodeWithText("Tools").performClick()
        rule.onNodeWithText("Signal Radar version", substring = true).assertIsDisplayed()
        rule.onNodeWithText("GATT explorer").assertIsDisplayed()
        rule.saveShot("entry-tools")
        rule.onNodeWithText("Devices").performClick()
        rule.saveShot("entry-devices")
        rule.onNodeWithText("Lamp").performClick()
        rule.onNodeWithText("Open GATT explorer").assertIsDisplayed()
        rule.saveShot("entry-device-page")
        rule.onNodeWithText("Open GATT explorer").performClick()
        rule.onNodeWithText("Connect").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Open GATT explorer").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()

        rule.onNodeWithText("Beacon tag").performClick()
        rule.onNodeWithText("only broadcasting", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Try the GATT explorer anyway").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Car stereo").performClick()
        rule.onNodeWithText("It uses classic Bluetooth", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Open GATT explorer").assertDoesNotExist()
        rule.saveShot("entry-classic")
        rule.onNodeWithContentDescription("Back").performClick()

        rule.onNodeWithText("GATT explorer").performClick()
        rule.onNodeWithText("Lamp").assertIsDisplayed()
        rule.onNodeWithText("Home network").assertDoesNotExist()
        rule.onNodeWithText("Show 2 that can't be opened, and why").performClick()
        rule.onNodeWithText("Car stereo").assertExists()
        rule.onNodeWithText("Try anyway").assertExists()
        rule.saveShot("entry-reasons")
    }
}
