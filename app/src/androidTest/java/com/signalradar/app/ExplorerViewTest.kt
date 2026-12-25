package com.signalradar.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.gatt.*
import com.signalradar.app.net.Prefs
import com.signalradar.app.scan.*
import com.signalradar.app.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ExplorerViewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun full(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
    private val list get() = rule.onNode(hasScrollToIndexAction())

    @Before fun names() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { Prefs.prepare(ctx) }
        Vendors.load(ctx)
    }

    private fun report() = GattReport.from(listOf(
        full(0x180F) to listOf(FoundItem(full(0x2A19), 0x12, listOf(full(0x2902)))),
        "1d14d6ee-fd63-4fa1-bfa4-8f47b42119f0" to listOf(FoundItem("f7bf3564-fb6d-4e53-88a4-5e37e0326063", 0x08)),
    )).with(0, byteArrayOf(80), null).withNote(0, 0, byteArrayOf(1, 0), null)

    @Test fun nothingIsSentWithoutTwoClearSteps() {
        val sent = mutableListOf<String>()
        val act = ExplorerActions(
            send = { place, bytes, how -> sent += "$place ${GattValues.hex(bytes)} $how" },
            ways = { listOf(GattModel.Send.CONFIRMED) }, watch = { place, on -> sent += "watch $place $on" },
        )
        val link = Link(Link.Phase.READY, report = report(), messageSize = 247, sendPhy = 2, receivePhy = 2, signal = -61, pairing = 12)
        rule.setContent { AppTheme { ExplorerView("Demo gadget", true, byteArrayOf(2, 1, 6), link, emptyList(), act) {} } }
        rule.onNodeWithText("247 bytes").assertExists()
        rule.onNodeWithText("-61 dBm").assertExists()
        rule.saveShot("explorer-1")
        list.performScrollToNode(hasText("Battery level"))
        rule.onNodeWithText("80%").assertExists()
        rule.onNodeWithText("Live updates").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf("watch 0 true"), sent); sent.clear() }
        list.performScrollToNode(hasText("Update control"))
        rule.saveShot("explorer-2")
        rule.onNodeWithText("Send a value").performScrollTo().performClick()
        rule.onNodeWithText("Next").assertIsNotEnabled()
        rule.onNodeWithText("Hex bytes").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("0")
        rule.onNodeWithText("Use pairs of 0-9 and A-F, like 01 FF.").assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("1")
        rule.onNodeWithText("Next").performClick()
        // This one updates firmware, so it needs the extra tick.
        rule.onNodeWithText("Send it").assertIsNotEnabled()
        rule.saveShot("explorer-3")
        rule.onNode(isToggleable()).performClick()
        rule.runOnIdle { assertTrue(sent.isEmpty()) }
        rule.onNodeWithText("Send it").performClick()
        rule.runOnIdle { assertEquals(listOf("1 01 CONFIRMED"), sent) }
    }

    @Test fun unpairedDevicesGetAWarningFirst() {
        rule.setContent { AppTheme { ExplorerView("Demo gadget", false, null, Link(), emptyList(), ExplorerActions()) {} } }
        rule.onNodeWithText("isn't paired with your phone", substring = true).assertExists()
        rule.onNodeWithText("Connect").assertExists()
    }

    @Test fun logCanBeOpenedAndRead() {
        val log = listOf(LogLine(0, "Connected. 2 services, 2 items"))
        rule.setContent { AppTheme { ExplorerView("Demo gadget", true, null, Link(), log, ExplorerActions()) {} } }
        rule.onNodeWithText("Log (1)").performClick()
        rule.onNodeWithText("Connected. 2 services, 2 items").assertExists()
        rule.onNodeWithText("Save").assertExists()
        rule.onNodeWithText("Share").assertExists()
    }

    @Test fun phoneAsDeviceScreen() {
        rule.setContent { AppTheme { PhoneServerScreen {} } }
        rule.onNodeWithText("Battery").assertExists()
        rule.onNodeWithText("Heart rate").performClick()
        rule.saveShot("server-1")
    }
}
