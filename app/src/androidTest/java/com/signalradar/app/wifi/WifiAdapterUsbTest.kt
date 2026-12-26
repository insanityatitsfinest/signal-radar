package com.signalradar.app.wifi

import android.Manifest
import android.content.Context
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.saveShot
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.sdr.HackRf
import com.signalradar.app.ui.MainActivity
import com.signalradar.app.wifi.WifiRadio.Link
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** From plugging a pretend MT7612U in to the gadgets it hears, through Android's own USB code. */
@RunWith(AndroidJUnit4::class)
class WifiAdapterUsbTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val rule = createAndroidComposeRule<MainActivity>()
    private val allow = object : ExternalResource() {
        override fun before() {
            for (p in listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES))
                runCatching { tools.uiAutomation.grantRuntimePermission(tools.targetContext.packageName, p) }
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(allow).around(rule)

    private fun say(s: String) = println("WIFITEST $s")
    private var byHand = true
    private fun wait(what: String, seconds: Int, ok: () -> Boolean) {
        rule.mainClock.autoAdvance = !byHand // the radar never stops moving, so there the clock is moved by hand
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        while (SystemClock.elapsedRealtime() < end) {
            if (runCatching(ok).getOrDefault(false)) return
            if (byHand) runCatching { rule.mainClock.advanceTimeBy(100) }; Thread.sleep(100)
        }
        runCatching { rule.saveShot("wifi-failed") }
        throw AssertionError("Not there: $what. State ${WifiRadio.state.value}, heard ${WifiRadio.air.heard}: ${WifiRadio.air.read { nets.values.map { "${it.id} ${it.name} ${it.channel} ${it.rssi}" } + users.keys }}")
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun pressOk(seconds: Int): Boolean {
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        while (SystemClock.elapsedRealtime() < end) {
            val ok = tools.uiAutomation.windows.mapNotNull { it.root }.filter { it.packageName != tools.targetContext.packageName }
                .flatMap { it.findAccessibilityNodeInfosByViewId("android:id/button1") }.firstOrNull()
            if (ok != null) { ok.performAction(AccessibilityNodeInfo.ACTION_CLICK); return true }
            Thread.sleep(300)
        }
        return false
    }
    private fun cable(which: String, plug: Boolean) { tools.uiAutomation.executeShellCommand("setprop debug.fake$which " + if (plug) "plug" else "unplug").close() }

    @Test fun fromPluggingInToAHiddenCameraAndBack() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hackrf") == "true")
        tools.uiAutomation.serviceInfo = tools.uiAutomation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val usb = tools.targetContext.getSystemService(Context.USB_SERVICE) as UsbManager
        fun has(vendor: Int) = usb.deviceList.values.any { it.vendorId == vendor }
        assertFalse(there("USB Wi-Fi adapter")) // no card on the first screen without one
        cable("hackrf", false); wait("an empty port", 20) { !has(HackRf.VENDOR) }
        try {
            cable("wifi", true)
            wait("the adapter", 40) { has(0x0E8D) }
            // Android asks whether this app should open for it. Saying yes is also the permission.
            assertTrue("Android's question", pressOk(20))
            byHand = false
            wait("its screen, ready", 30) { WifiRadio.state.value.link == Link.READY && there("Start listening") }
            say("plugged in: ${WifiRadio.state.value}")
            rule.saveShot("wifi-1-ready")
            val began = SystemClock.elapsedRealtime()
            rule.onNodeWithText("Start listening").performClick()
            wait("the first channel", 60) { WifiRadio.state.value.channel != null }
            say("listening after ${SystemClock.elapsedRealtime() - began} ms, chip ${WifiRadio.state.value.chip}")
            wait("everything on the air", 90) { WifiRadio.air.read { nets.size == 3 && users.size == 2 } }
            say("after ${SystemClock.elapsedRealtime() - began} ms: " + WifiRadio.air.read { nets.values.joinToString { "${it.name} ch ${it.channel} ${it.rssi?.toInt()} dBm, ${it.users.size} using it" } + " / " + users.values.joinToString { "${it.id} on ${it.net} ${it.rssi?.toInt()} asks ${it.asks}" } })
            WifiRadio.air.read {
                val cafe = nets.values.single { it.name == "Corner Cafe" }
                assertEquals(6, cafe.channel); assertEquals(-52f, cafe.rssi!!, 1f)
                assertEquals(149, nets.values.single { it.name == "Corner Cafe 5G" }.channel)
                val hidden = nets.values.single { it.name == null }
                assertEquals(11, hidden.channel)
                val camera = users.getValue(FakeWifiUsb.CAMERA.replace(' ', ':'))
                assertEquals(hidden.id, camera.net); assertEquals(-44f, camera.rssi!!, 1f)
                assertTrue(users.values.any { "Home Net1" in it.asks })
            }
            wait("them in the app's own list", 10) { ScanEngine.devicesFlow.value.count { it.source == Source.ADAPTER } == 5 }
            rule.saveShot("wifi-2-networks")
            rule.onNodeWithText("Gadgets (2)").performClick()
            rule.saveShot("wifi-3-gadgets")

            rule.onNodeWithText("5 GHz").performClick()
            wait("only the high channels", 15) { (WifiRadio.state.value.channel ?: 0) > 14 }
            rule.onNodeWithTag("adapter").performScrollToNode(hasText("on 02:11:22:33:44:55", substring = true))
            rule.onNodeWithText("on 02:11:22:33:44:55", substring = true).performClick()
            wait("the camera's page", 10) { there("Hangzhou Hikvision Digital device") && there("-44") }
            // While its page is open, the adapter stays where the camera talks, so the reading is live.
            wait("the camera's channel", 20) { WifiRadio.state.value.channel == 11 }
            val at = WifiRadio.air.read { users.getValue(FakeWifiUsb.CAMERA.replace(' ', ':')).frames }; val then = SystemClock.elapsedRealtime()
            Thread.sleep(5000)
            assertEquals(11, WifiRadio.state.value.channel)
            say("on its page: ${WifiRadio.air.read { users.getValue(FakeWifiUsb.CAMERA.replace(' ', ':')).frames } - at} frames of it in ${SystemClock.elapsedRealtime() - then} ms")
            assertTrue(WifiRadio.air.read { users.getValue(FakeWifiUsb.CAMERA.replace(' ', ':')).frames } > at + 5)
            rule.saveShot("wifi-4-camera")
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            wait("the adapter's screen again", 10) { there("Channel now") }

            // Out of sight it rests, and goes on afterwards.
            rule.onNodeWithTag("adapter").performScrollToNode(hasText("2.4 GHz")); rule.onNodeWithText("2.4 GHz").performClick()
            rule.runOnUiThread { WifiRadio.pause() }
            assertEquals(Link.READY, WifiRadio.state.value.link)
            rule.runOnUiThread { WifiRadio.resume() }
            val before = WifiRadio.air.heard
            wait("more after a rest", 90) { WifiRadio.state.value.link == Link.RUNNING && WifiRadio.air.heard > before + 20 }
            say("after a rest: ${WifiRadio.air.heard - before} more")

            cable("wifi", false)
            wait("the unplugged screen", 20) { there("Not plugged in") && there("was unplugged") }
            rule.saveShot("wifi-5-unplugged")
        } finally {
            cable("wifi", false)
            val end = SystemClock.elapsedRealtime() + 20_000; while (has(0x0E8D) && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
            cable("hackrf", true); val limit = SystemClock.elapsedRealtime() + 40_000; while (!has(HackRf.VENDOR) && SystemClock.elapsedRealtime() < limit) Thread.sleep(200)
            pressOk(5)
        }
    }
}
