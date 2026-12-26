package com.signalradar.app.sdr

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
import com.signalradar.app.ui.MainActivity
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** From the first screen to a found camera and back, through Android's own USB code, with a pretend HackRF on the cable. */
@RunWith(AndroidJUnit4::class)
class HackRfUsbTest {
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

    private fun say(s: String) = println("HACKRFTEST $s")

    /** The radar never stops moving, so there the clock is moved by hand. */
    private var byHand = true
    private fun wait(what: String, seconds: Int, ok: () -> Boolean) {
        rule.mainClock.autoAdvance = !byHand
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        while (SystemClock.elapsedRealtime() < end) {
            if (runCatching(ok).getOrDefault(false)) return
            if (byHand) runCatching { rule.mainClock.advanceTimeBy(100) }; Thread.sleep(100)
        }
        runCatching { rule.saveShot("hackrf-failed") }
        throw AssertionError("Not there: $what. State ${HackRfRadio.state.value}, signals ${HackRfRadio.signals.value.map { "${it.hz} ${it.over} ${it.steady} ${it.video}" }}")
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun shot(name: String) = rule.saveShot(name)

    /** Presses the OK button of whichever Android dialog is up. */
    private fun pressOk(seconds: Int): Boolean {
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        while (SystemClock.elapsedRealtime() < end) {
            val ok = tools.uiAutomation.windows.mapNotNull { it.root }.filter { it.packageName != tools.targetContext.packageName }
                .flatMap { it.findAccessibilityNodeInfosByViewId("android:id/button1") }.firstOrNull()
            if (ok != null) { say("dialog: " + texts(ok)); ok.performAction(AccessibilityNodeInfo.ACTION_CLICK); return true }
            Thread.sleep(300)
        }
        return false
    }
    private fun texts(n: AccessibilityNodeInfo): String {
        var top = n; while (top.parent != null) top = top.parent
        val out = ArrayList<String>(); fun walk(x: AccessibilityNodeInfo?) { x ?: return; x.text?.let { out += it.toString() }; for (i in 0 until x.childCount) walk(x.getChild(i)) }
        walk(top); return out.joinToString(" | ")
    }
    private fun cable(plug: Boolean) { tools.uiAutomation.executeShellCommand("setprop debug.fakehackrf " + if (plug) "plug" else "unplug").close() }

    @Test fun fromTheFirstScreenToACameraAndBack() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hackrf") == "true")
        tools.uiAutomation.serviceInfo = tools.uiAutomation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val usb = tools.targetContext.getSystemService(Context.USB_SERVICE) as UsbManager
        val d = usb.deviceList.values.single { it.vendorId == HackRf.VENDOR && it.productId == HackRf.PRODUCT }
        say("found ${d.productName} ${d.version} at ${d.deviceName}, permission ${usb.hasPermission(d)}")

        wait("the card on the first screen", 40) { there("Plugged in. Tap to start listening") }
        shot("hackrf-1-first-screen")
        rule.onNodeWithText("HackRF One").performClick()
        wait("its screen", 10) { there("Look around") || there("Android asks before") }
        byHand = false
        if (!usb.hasPermission(d)) {
            wait("the question", 10) { there("Android asks before") }
            shot("hackrf-2-allow")
            rule.onNodeWithText("Allow").performClick()
            assertTrue("Android's dialog", pressOk(20))
        }
        wait("the start button", 20) { there("Start listening") }
        assertTrue(usb.hasPermission(d))
        rule.onNodeWithText("Start listening").performClick()

        // Everything from 1 MHz to 6 GHz, at the speed a real one does it.
        wait("signals", 60) { HackRfRadio.signals.value.count { it.steady } >= 4 }
        val p = HackRfRadio.picture.value!!
        say("whole range: ${"%.2f".format(p.perSecond)} passes a second, firmware ${HackRfRadio.state.value.firmware}, " + HackRfRadio.signals.value.joinToString { "${Bands.frequency(it.hz)} ${it.over.toInt()} dB ${if (it.steady) "steady" else "comes and goes"}" })
        for (hz in listOf(98_100_000L, 162_550_000L, 914_200_000L)) assertTrue("$hz", HackRfRadio.signals.value.any { it.steady && abs(it.hz - hz) < 100_000 })
        wait("the camera", 60) { HackRfRadio.signals.value.any { it.isVideo } }
        val cam = HackRfRadio.signals.value.first { it.isVideo }
        say("camera at ${Bands.frequency(cam.hz)}: ${cam.video}")
        assertTrue(abs(cam.hz - 5_800_000_000) < 3_000_000); assertEquals(VideoCheck.Result.NTSC, cam.video)
        wait("it in the app's own list", 20) { com.signalradar.app.scan.ScanEngine.devicesFlow.value.any { it.source == com.signalradar.app.scan.Source.HACKRF && it.name == "Analog video transmitter" } }
        shot("hackrf-3-everything")

        rule.onNodeWithTag("hackrf").performScrollToNode(hasText("Analog video transmitter"))
        shot("hackrf-4-list")
        rule.onAllNodesWithText("Analog video transmitter")[0].performClick()
        wait("its page", 10) { there("Walk towards it") }
        rule.onNodeWithText("Start").performClick()
        wait("the meter", 15) { (HackRfRadio.home.value?.now ?: 0f) > 10 && there("dB over the background") }
        Thread.sleep(3000); say("meter ${HackRfRadio.home.value?.now}")
        shot("hackrf-5-walk")
        rule.onNodeWithContentDescription("Back").performClick()
        wait("looking around again", 20) { HackRfRadio.state.value.job is Job.Look && there("Look around") }

        rule.onNodeWithTag("hackrf").performScrollToIndex(0)
        rule.onNodeWithText("Wait for short signals").performClick()
        wait("the pretend key fob", 25) { HackRfRadio.chirps.value.any { abs(it.hz - 315_000_000) < 60_000 && it.times >= 3 } }
        say("short: ${HackRfRadio.chirps.value.first()}")
        shot("hackrf-6-short")

        cable(false)
        wait("the unplugged screen", 15) { there("Not plugged in") && there("was unplugged") }
        shot("hackrf-7-unplugged")
        cable(true)
        wait("it to come back", 40) { HackRfRadio.state.value.link != HackRfRadio.Link.MISSING }
        // Android now asks whether this app should open for it. Saying yes is also the permission.
        val asked = pressOk(10)
        say("asked on plugging in: $asked, then ${HackRfRadio.state.value.link}, opened ${HackRfRadio.opened.value}")
        assertTrue(asked)
        wait("ready again without another question", 15) { HackRfRadio.state.value.link == HackRfRadio.Link.READY && there("Start listening") }
        rule.onNodeWithText("Start listening").performClick()
        wait("listening again", 20) { HackRfRadio.state.value.link == HackRfRadio.Link.RUNNING && HackRfRadio.chirps.value.isNotEmpty() }
        rule.runOnUiThread { HackRfRadio.stop() }
        assertEquals(HackRfRadio.Link.READY, HackRfRadio.state.value.link)
    }
}
