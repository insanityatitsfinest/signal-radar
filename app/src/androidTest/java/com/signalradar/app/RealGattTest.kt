package com.signalradar.app

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.gatt.*
import com.signalradar.app.net.Prefs
import com.signalradar.app.scan.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole way over Android's own Bluetooth: find, connect, read, get live updates, send.
 * Talks to the pretend gadget in .github/scripts/fake_gadget.py, and is skipped where that isn't running.
 */
@RunWith(AndroidJUnit4::class)
class RealGattTest {
    /** Android only hands scan results to an app that's on screen. */
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as Application

    private fun <T> onMain(block: () -> T): T {
        var r: Result<T>? = null
        tools.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    @Before fun setUp() {
        for (p in listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES))
            tools.uiAutomation.grantRuntimePermission(app.packageName, p)
        runBlocking { Prefs.prepare(app) }
        onMain { ScanEngine.init(app) }
    }

    @After fun tearDown() = onMain { ScanEngine.stop() }

    @Test fun exploreAGadget() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("gadget") == "true")
        onMain { ScanEngine.start() }
        val found = runBlocking { withTimeoutOrNull(45_000) { ScanEngine.devicesFlow.first { l -> l.any { it.source == Source.BLE && it.displayName == "Test gadget" } } } }
            ?.first { it.source == Source.BLE && it.displayName == "Test gadget" }
            ?: throw AssertionError("Gadget not found. ${ScanEngine.status.value}. Seen: ${ScanEngine.devicesFlow.value.map { it.source.label + " " + it.displayName }}")
        assertNotNull("No raw broadcast on $found", found.broadcast)
        val model = onMain { GattModel(app) }
        fun wait(what: String, ok: (Link) -> Boolean): Link = try {
            runBlocking { withTimeout(30_000) { model.link.first(ok) } }
        } catch (e: Exception) {
            throw AssertionError("$what. Now: ${model.link.value.copy(report = null)}. Log: ${model.log.value.joinToString(" | ") { it.text }}", e)
        }
        fun place(uuid: String) = model.link.value.report!!.items.first { it.uuid.contains(uuid) }.place
        fun value(uuid: String) = model.link.value.report!!.items.first { it.uuid.contains(uuid) }.value
        val idle = { l: Link -> l.doing == null }
        try {
            onMain { model.connect(found.address) }
            wait("Connect") { it.phase == Link.Phase.READY && idle(it) }
            onMain { model.readEverything() }
            wait("Read everything") { idle(it) && it.report!!.items.any { i -> i.value == "EA-100" } }
            assertEquals("Example Audio", value("2a29"))
            assertEquals("21%", value("0123456789ac"))
            assertEquals("Water level", model.link.value.report!!.items.first { it.uuid.endsWith("ac") }.label)
            // What it said now names it in the device list.
            runBlocking { withTimeout(10_000) { ScanEngine.devicesFlow.first { l -> l.any { it.address == found.address && it.vendor == "Example Audio" && it.model == "EA-100" } } } }

            onMain { model.watch(place("2a19"), true) }
            wait("Live updates") { (it.live[place("2a19")] ?: 0) >= 2 && idle(it) }
            assertTrue("Battery reads ${value("2a19")}", value("2a19")!!.endsWith("%"))
            onMain { model.watch(place("2a19"), false) }
            wait("Stop updates") { it.live.isEmpty() && idle(it) }

            onMain { model.send(place("0123456789ac"), GattWrite.bytes(GattWrite.Kind.NUMBER, "5", 2), GattModel.Send.CONFIRMED) }
            wait("Send a value") { idle(it) && value("0123456789ac") == "0.5%" }

            onMain { model.largerMessages() }
            wait("Larger messages") { it.messageSize > 23 && idle(it) }
            wait("Signal") { it.signal != null }
            onMain { model.logText("Test gadget") }.let { assertTrue("Log: $it", "The device accepted it" in it) }
            onMain { model.disconnect() }
            wait("Disconnect") { it.phase == Link.Phase.CLOSED }
        } finally {
            println("REALGATT " + model.log.value.joinToString(" | ") { it.text })
            onMain { model.close() }
        }
    }

    @Test fun phoneActsAsADevice() {
        assumeTrue(GattSession.adapter(app)?.bluetoothLeAdvertiser != null)
        val server = onMain { PhoneServer(app) }
        try {
            onMain { server.start(Roles.ready.take(2) + Roles.custom("", "", true, true, true, "Hi".toByteArray()), false) }
            val s = runBlocking { withTimeout(20_000) { server.server.first { !it.starting } } }
            assertTrue("Didn't start: ${s.problem}", s.on)
            onMain { server.change(Roles.full(0x2A19), byteArrayOf(55)) }
            assertEquals("55%", server.server.value.roles[0].items[0].let { GattValues.decode(it.uuid, it.bytes) })
        } finally {
            onMain { server.stop() }
        }
        assertFalse(server.server.value.on)
    }
}
