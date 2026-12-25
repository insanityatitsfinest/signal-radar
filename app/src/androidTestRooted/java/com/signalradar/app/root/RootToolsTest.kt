package com.signalradar.app.root

import android.Manifest
import android.content.Context
import android.net.wifi.WifiManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.net.Prefs
import com.signalradar.app.saveShot
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.ui.AppRoot
import com.signalradar.app.ui.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/** Runs every tool against a real root shell. The emulator has simulated radios, so this proves the plumbing, not the phone's chips. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RootToolsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context get() = tools.targetContext
    private fun say(s: Any?) = println("ROOTTEST $s")
    private fun shell(c: String) = tools.uiAutomation.executeShellCommand(c).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim() }

    @Before fun ready() {
        val su = InstrumentationRegistry.getArguments().getString("su")
        assumeTrue("needs a root shell", su != null)
        Root.su = su!!
        for (p in listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) +
            if (android.os.Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS) else emptyList()) tools.uiAutomation.grantRuntimePermission(ctx.packageName, p)
        runBlocking { Prefs.prepare(ctx) }
        ScanEngine.init(ctx)
    }

    @After fun leaveNothingRunning() { RootTools.stopAll(); wait("all stopped", 60) { !RootTools.anyRunning }; ScanEngine.stop() }

    private fun wait(what: String, seconds: Int, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < until) { if (ok()) return; Thread.sleep(250) }
        throw AssertionError("Not in $seconds s: $what. " + RootTools.states.value.filterValues { it.running || it.problem != null } + " " + Root.state.value)
    }
    private fun state(t: Tool) = RootTools.states.value.getValue(t)

    @Test fun a_checksThePhone() {
        RootTools.check(ctx)
        wait("facts", 40) { !RootTools.checking.value && RootTools.facts.value != null }
        val c = PhoneCheck(RootTools.facts.value!!)
        say("android ${c.sdk}"); say(RootTools.facts.value); say(c.plain());
        assertTrue(c.kernel.isNotBlank()); assertTrue(c.summary().size == 4)
        // Nothing in what may be shared looks like a device address or this phone's serial.
        val shared = c.plain().toString(); assertFalse(Regex("([0-9A-Fa-f]{2}:){5}").containsMatchIn(shared))
        shell("getprop ro.serialno").takeIf { it.length > 5 }?.let { assertFalse(it in shared) }
        Tool.entries.forEach { say("$it ${c.verdict(it)}") }
        assertTrue(Root.state.value.toString(), Root.state.value is RootState.Ready)
        assertEquals(android.os.Build.VERSION.SDK_INT, c.sdk)
        assertNull(RootTools.checkProblem.value)
    }

    @Test fun b_scansFasterThanAndroidAllows() {
        ScanEngine.start()
        val wifi = ctx.getSystemService(WifiManager::class.java)
        val times = HashSet<Long>()
        RootTools.startScan(ctx, 5, true)
        wait("on the battery list", 20) { ctx.packageName in shell("cmd deviceidle whitelist") }
        assertEquals(listOf("doze-added"), Undo.left.value)
        val until = System.currentTimeMillis() + 50_000
        while (System.currentTimeMillis() < until) { wifi.scanResults.forEach { times += it.timestamp / 1_000_000 }; Thread.sleep(500) }
        say("asked for ${RootTools.scans.value} scans, saw ${times.size} different readings in 50 s")
        RootTools.stop(Tool.SCAN)
        wait("stopped", 20) { !RootTools.running(Tool.SCAN) }
        assertFalse(ctx.packageName in shell("cmd deviceidle whitelist"))
        assertTrue(Undo.left.value.isEmpty())
        assertTrue("only ${times.size} readings", times.size >= 6) // Android's own limit would give 4 in 2 minutes
    }

    @Test fun c_listensToTheAir() {
        RootTools.startListening(ctx, false, 3, "low")
        wait("an access point", 90) { RootTools.air.nets.values.any { it.name != null } || !RootTools.running(Tool.LISTEN) }
        say(RootTools.air.read { nets.values.map { "${it.name} ch ${it.channel} ${it.rssi} users ${it.users.size}" } to users.values.map { "${it.net != null} ${it.rssi} ${it.asks}" } }); say(state(Tool.LISTEN))
        assertTrue(state(Tool.LISTEN).toString(), RootTools.running(Tool.LISTEN))
        wait("it on the radar", 10) { ScanEngine.devicesFlow.value.any { it.source == Source.MONITOR && it.name != null } }
        RootTools.stop(Tool.LISTEN)
        wait("stopped", 20) { !RootTools.running(Tool.LISTEN) }
        assertFalse("srlisten0" in shell("ls /sys/class/net"))
    }

    @Test fun d_theChipSwitchSaysWhyItCant() {
        RootTools.startListening(ctx, true, 4, "low") // the emulator has no Qualcomm driver
        wait("an answer", 20) { !RootTools.running(Tool.LISTEN) }
        assertEquals("This kernel has no switch for passive listening.", state(Tool.LISTEN).problem)
        assertNotEquals("0", shell("settings get global wifi_on"))
    }

    private fun hasBluetooth() = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true

    @Test fun e_readsBluetoothTraffic() {
        say("bluetooth here: ${hasBluetooth()}"); assumeTrue("this emulator has no Bluetooth", hasBluetooth())
        val before = shell("getprop persist.bluetooth.btsnooplogmode")
        ScanEngine.start()
        RootTools.startBluetooth(ctx)
        wait("messages", 90) { (RootTools.bluetooth.story?.packets ?: 0) > 20 || !RootTools.running(Tool.BLUETOOTH) }
        assertTrue(state(Tool.BLUETOOTH).toString(), RootTools.running(Tool.BLUETOOTH))
        assertEquals("full", shell("getprop persist.bluetooth.btsnooplogmode"))
        val end = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < end && RootTools.bluetooth.story!!.broadcasts == 0L) { Thread.sleep(500) }
        val b = RootTools.bluetooth
        say("messages ${b.story!!.packets}, broadcasts ${b.story!!.broadcasts}, lines ${b.read { lines.map { it.text } }.take(20)}")
        RootTools.stop(Tool.BLUETOOTH)
        wait("stopped", 60) { !RootTools.running(Tool.BLUETOOTH) }
        assertEquals(before, shell("getprop persist.bluetooth.btsnooplogmode"))
        assertTrue(Undo.left.value.isEmpty())
        assertNotEquals("0", shell("settings get global bluetooth_on"))
        // The saved copy is a proper log.
        val r = HciReader(); assertTrue(r.feed(b.file!!.readBytes()).size > 20); assertFalse(r.broken)
        assertTrue("no broadcasts", b.story!!.broadcasts > 0)
    }

    @Test fun f_readsTheRest() {
        RootTools.loadPairs(ctx); wait("pairs", 30) { !RootTools.running(Tool.PAIRS) }
        say("pairs ${RootTools.pairs.value?.size} ${state(Tool.PAIRS).problem}")
        assertTrue(RootTools.pairs.value != null || state(Tool.PAIRS).problem != null)
        RootTools.startLink(ctx); wait("link", 30) { "signal" in RootTools.link.value.own || !RootTools.running(Tool.LINK) }
        say(RootTools.link.value); assertTrue(state(Tool.LINK).toString(), RootTools.running(Tool.LINK)); RootTools.stop(Tool.LINK)
        RootTools.startUsb(ctx); Thread.sleep(4000); say("usb ${RootTools.usb.value}"); assertTrue(RootTools.running(Tool.USB)); RootTools.stop(Tool.USB)
    }

    @Test fun g_readsThePhonesTraffic() {
        RootTools.startTraffic(ctx, false, true)
        wait("listening", 20) { state(Tool.TRAFFIC).let { it.note == null || !it.running } }
        val end = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < end && RootTools.traffic.talks.values.none { it.name == "example.com" }) {
            runCatching { java.net.URL("https://example.com/").openConnection().apply { setRequestProperty("Connection", "close"); connectTimeout = 5000; readTimeout = 5000 }.getInputStream().readBytes() }
            Thread.sleep(500)
        }
        val t = RootTools.traffic
        say("packets ${t.packets}, names ${t.lookups.keys.size}, servers ${t.talks.values.map { "${it.name} ${it.apps} ${it.ports}" }.take(10)}; ${state(Tool.TRAFFIC)}")
        assertTrue(state(Tool.TRAFFIC).toString(), RootTools.running(Tool.TRAFFIC))
        assertTrue("no server name", t.talks.values.any { it.name == "example.com" && it.protectedLink })
        RootTools.stop(Tool.TRAFFIC); wait("stopped", 20) { !RootTools.running(Tool.TRAFFIC) }
        assertTrue(RootTools.trafficFile!!.length() > 24)
    }

    @Test fun h_putsThingsBackAfterACrash() {
        RootTools.startScan(ctx, 5, true)
        wait("on the battery list", 20) { ctx.packageName in shell("cmd deviceidle whitelist") }
        ProcessBuilder(Root.su, "-c", "pkill -9 -f app_process.*RootHelper; pkill -9 -f com.signalradar.app.root.RootHelper").start().waitFor()
        wait("the tool gone", 20) { !RootTools.running(Tool.SCAN) }
        assertEquals(listOf("doze-added"), Undo.left.value)
        RootTools.tidyUp(ctx)
        wait("put back", 20) { Undo.left.value.isEmpty() }
        assertFalse(ctx.packageName in shell("cmd deviceidle whitelist"))
    }

    @Test fun i_saysNoRootPlainly() {
        val real = Root.su
        try {
            Root.su = "/data/local/tmp/not-there"
            RootTools.startUsb(ctx); wait("an answer", 10) { !RootTools.running(Tool.USB) }
            assertEquals(RootState.Missing, Root.state.value)
            assertEquals(RootState.Missing.text, state(Tool.USB).problem)
        } finally { Root.su = real }
    }

    @Test fun k_keepsScanningInTheBackground() {
        ctx.startActivity(android.content.Intent(ctx, com.signalradar.app.ui.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        wait("scanning", 30) { ScanEngine.status.value.let { it.running && (it.bleActive || !hasBluetooth()) } }
        RootTools.startScan(ctx, 5, true)
        wait("scans", 30) { RootTools.scans.value > 1 }
        shell("input keyevent KEYCODE_HOME")
        wait("background mode", 15) { ScanEngine.background }
        fun fresh() = ScanEngine.devicesFlow.value.filter { System.currentTimeMillis() - it.lastSeen < 11_000 }.groupingBy { it.source }.eachCount()
        Thread.sleep(12_000)
        say("home screen: ${fresh()}"); assertTrue(ScanEngine.status.value.running); val before = RootTools.scans.value
        shell("input keyevent KEYCODE_SLEEP"); Thread.sleep(25_000)
        say("ages: " + ScanEngine.devicesFlow.value.map { "${it.source} ${System.currentTimeMillis() - it.lastSeen} ms" })
        say("screen off: ${fresh()}, scans went from $before to ${RootTools.scans.value}")
        val later = RootTools.scans.value; val off = fresh()
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        RootTools.stop(Tool.SCAN); wait("everything stopped", 20) { !ScanEngine.status.value.running && !RootTools.anyRunning }
        assertTrue(later > before); assertTrue("Wi-Fi went quiet: $off", (off[Source.WIFI] ?: 0) > 0)
    }

    @Test fun j_screens() {
        rule.setContent { AppTheme { AppRoot(true, MutableStateFlow(emptyList())) {} } }
        rule.onNodeWithText("Tools").performClick()
        rule.onNodeWithText("Root tools").assertIsDisplayed()
        rule.saveShot("rooted-1-tools")
        rule.onNodeWithText("Root tools").performClick()
        rule.onNodeWithText("Check", substring = true, useUnmergedTree = false).let { }
        rule.saveShot("rooted-2-overview")
        RootTools.check(ctx); wait("facts", 40) { !RootTools.checking.value && RootTools.facts.value != null }
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Show phone details").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Show phone details").performClick()
        rule.saveShot("rooted-3-checked")
        for (t in Tool.entries) {
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(t.title))
            rule.onNodeWithText(t.title).performClick()
            rule.saveShot("rooted-4-${t.name.lowercase()}")
            rule.onNodeWithContentDescription("Back").performClick()
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Raw radio signals"))
        rule.saveShot("rooted-5-limits")
        // Starting the chip switch asks first.
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(Tool.BLUETOOTH.title))
        rule.onNodeWithText(Tool.BLUETOOTH.title).performClick()
        rule.onNodeWithText("Start").performClick()
        rule.onNodeWithText("Restart Bluetooth?").assertIsDisplayed()
        rule.saveShot("rooted-6-ask")
        rule.onNodeWithText("Cancel").performClick()
        assertFalse(RootTools.running(Tool.BLUETOOTH))
    }
}
