package com.signalradar.app.wifi

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.signalradar.app.saveShot
import com.signalradar.app.ui.*
import com.signalradar.app.wifi.WifiRadio.Band
import com.signalradar.app.wifi.WifiRadio.Link
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The adapter's screen in every state, filled in by hand. */
@RunWith(AndroidJUnit4::class)
class WifiAdapterViewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var state by mutableStateOf(WifiRadio.State())
    private var air = AirMap()
    private val did = ArrayList<String>()
    private val act = object : WifiAdapterActions {
        override fun allow() { did += "allow" }
        override fun start() { did += "start" }
        override fun stop() { did += "stop" }
        override fun clear() { did += "clear" }
        override fun band(b: Band) { did += b.name }
    }
    private fun list() = rule.onNodeWithTag("adapter")

    @Test fun everyState() {
        rule.setContent { AppTheme { WifiAdapterView(state, air, 1, Band.ALL, act, { did += it }) { did += "back" } } }
        rule.onNodeWithText("Not plugged in").assertExists(); rule.onNodeWithText("MT7612U", substring = true).assertExists()
        rule.saveShot("adapter-missing")

        val why = WifiAdapters.look(0x0CF3, 0x9271)!!
        state = WifiRadio.State(Link.CANT, "USB2.0 WLAN", why.chip, why.why)
        rule.onNodeWithText("Chip: AR9271").assertExists()
        rule.onNodeWithText("AR9271, isn't one the app can use yet", substring = true).assertExists()
        rule.onNodeWithText("Start listening").assertDoesNotExist()
        rule.saveShot("adapter-cant")

        state = WifiRadio.State(Link.NEEDS_YES, "Wireless", "MT7612U")
        rule.onNodeWithText("Allow").performClick()
        state = WifiRadio.State(Link.READY, "Wireless", "MT7612U")
        rule.onNodeWithText("Start listening").performClick()
        state = WifiRadio.State(Link.RUNNING, "Wireless", "MT7612U", starting = true)
        rule.onNodeWithText("Starting the adapter…").assertExists()
        rule.onNodeWithText("2.4 GHz").performClick(); rule.onNodeWithText("Stop").performClick()
        assertEquals(listOf("allow", "start", "LOW", "stop"), did)

        list().performScrollToNode(hasText("Licences")); rule.onNodeWithText("Licences").performClick()
        rule.onNodeWithText("Ralink, A MediaTek Company", substring = true).assertExists()
        rule.saveShot("adapter-licences")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithTag("adapter").assertExists(); assertFalse("back" in did)
    }

    @Test fun aFloodOfDisconnectsIsShown() {
        val now = System.currentTimeMillis(); val ap = "3C:84:6A:10:20:30"
        air.add(AirFrame(AirFrame.Kind.BEACON, ap, "FF:FF:FF:FF:FF:FF", ap, "Corner Cafe", rssi = -50, channel = 6, locked = true), now)
        repeat(40) { air.add(AirFrame(AirFrame.Kind.LEAVE, ap, "FF:FF:FF:FF:FF:FF", ap), now) }
        state = WifiRadio.State(Link.RUNNING, "Wireless", "MT7612U", channel = 6)
        rule.setContent { AppTheme { WifiAdapterView(state, air, 1, Band.ALL, act, { did += it }) {} } }
        rule.onNodeWithText("Something is forcing gadgets off Wi-Fi").assertExists()
        rule.saveShot("adapter-flood")
        list().performScrollToNode(hasText("Corner Cafe")); rule.onNodeWithText("Corner Cafe").performClick()
        assertEquals(listOf(ap), did)
    }
}
