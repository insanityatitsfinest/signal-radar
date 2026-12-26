package com.signalradar.app.sdr

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.signalradar.app.saveShot
import com.signalradar.app.scan.Confidence
import com.signalradar.app.scan.ThreatKind
import com.signalradar.app.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The HackRF screen in every state, without a HackRF. */
@RunWith(AndroidJUnit4::class)
class HackRfViewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val did = ArrayList<String>()
    private val act = object : HackRfActions {
        override fun allow() { did += "allow" }
        override fun refresh() { did += "refresh" }
        override fun start(job: Job) { did += "$job" }
        override fun stop() { did += "stop" }
        override fun saveSpot() { did += "save" }
        override fun checkVideo(id: Int) { did += "video $id" }
        override fun set(sensitivity: Int, booster: Boolean, easy: Boolean) { did += "set $sensitivity $booster $easy" }
    }
    private val now = System.currentTimeMillis()
    private fun found(id: Int, hz: Long, width: Long, steady: Boolean, over: Float, than: Float? = null, video: VideoCheck.Result? = null) =
        Found(id, hz, width, steady, over, if (steady) 1f else 0.2f, now, now, than, video)
    private val list = listOf(
        found(1, 98_100_000, 200_000, true, 42f, 1f), found(2, 5_800_000_000, 8_000_000, true, 31f, null, VideoCheck.Result.NTSC),
        found(3, 914_200_000, 120_000, true, 28f, 26f), found(4, 2_437_000_000, 18_000_000, false, 25f), found(5, 836_000_000, 5_000_000, false, 30f),
    )
    private fun state(link: HackRfRadio.Link, job: Job? = null, note: String? = null, spot: Long? = null) = HackRfRadio.State(link, job = job, note = note, spotAt = spot)
    private fun scroll(text: String) = rule.onNodeWithTag("hackrf").performScrollToNode(hasText(text, substring = true))

    @Test fun everyState() {
        var shown by mutableStateOf(HackRfShown(state(HackRfRadio.Link.MISSING)))
        rule.setContent { AppTheme { HackRfView(shown, act) { did += "back" } } }
        rule.onNodeWithText("Plug in your HackRF One").assertIsDisplayed()
        rule.onNodeWithText("OTG", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Check again").performClick()
        rule.saveShot("view-hackrf-missing")
        scroll("WHAT IT CAN'T")
        rule.saveShot("view-hackrf-limits")

        shown = HackRfShown(state(HackRfRadio.Link.NEEDS_YES))
        rule.onNodeWithText("Allow").performClick()
        shown = HackRfShown(state(HackRfRadio.Link.READY))
        rule.onNodeWithText("Start listening").performClick()
        rule.onNodeWithText("Cameras and bugs").performClick()
        rule.onNodeWithText("Start listening").performClick()
        assertEquals(listOf("refresh", "allow", "${Job.Look(Look.EVERYTHING.spans)}", "${Job.Look(Look.CAMERAS.spans)}"), did); did.clear()

        val n = 480
        val pic = Picture(LongArray(n) { it * 12_500_000L }, FloatArray(n) { -100f + (it * 7 % 5) + if (it == 8 || it == 464) 35 else 0 }, FloatArray(n) { -96f + if (it == 8 || it == 464) 35 else 0 }, FloatArray(n) { -100f }, emptyList(), 9, 1.3f)
        shown = HackRfShown(state(HackRfRadio.Link.RUNNING, Job.Look(Look.CAMERAS.spans), spot = now - 60_000), pic, list)
        rule.onNodeWithTag("spectrum").assertIsDisplayed()
        rule.saveShot("view-hackrf-running")
        scroll("Analog video transmitter")
        rule.saveShot("view-hackrf-list")
        scroll("5.8 GHz")
        rule.onNodeWithText("5.8 GHz").performClick()
        rule.onNodeWithText("The app doesn't show the picture", substring = true).assertIsDisplayed()
        rule.onNodeWithText("A guess", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Start").performClick()
        shown = HackRfShown(state(HackRfRadio.Link.RUNNING, Job.Home(5_800_000_000, 8_000_000)), pic, list, HomeReading(5_800_000_000, 8_000_000, 47f, 52f, List(100) { it / 2f }, true))
        rule.onNodeWithText("47").assertIsDisplayed(); rule.onNodeWithText("▲ Getting warmer").assertIsDisplayed()
        rule.saveShot("view-hackrf-walk")
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("${Job.Home(5_800_000_000, 8_000_000)}", "${Job.Look(Look.CAMERAS.spans)}"), did); did.clear()
        rule.onNodeWithText("Look around").assertIsDisplayed()

        shown = HackRfShown(state(HackRfRadio.Link.RUNNING, Job.Look(Look.CAMERAS.spans)), pic, list)
        scroll("914.2 MHz"); rule.onNodeWithText("914.2 MHz").performClick()
        rule.onNodeWithText("26 dB stronger here", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Check for analog video").performScrollTo().performClick()
        assertEquals(listOf("video 3"), did); did.clear()
        rule.onNodeWithContentDescription("Back").performClick()

        rule.onNodeWithTag("hackrf").performScrollToIndex(0)
        rule.onNodeWithText("Wait for short signals").performClick()
        assertEquals(listOf("${Job.Listen(Wait.M315)}"), did); did.clear()
        shown = HackRfShown(state(HackRfRadio.Link.RUNNING, Job.Listen(Wait.M315)), pic, list, chirps = listOf(Chirp(315_010_000, 60_000, 33f, 4.0, 0.04, 6, 4.7), Chirp(314_900_000, 90_000, 21f, 2.0, 0.008)), listened = 9.0)
        rule.onNodeWithText("Maybe a car key or garage remote being pressed").assertIsDisplayed()
        rule.saveShot("view-hackrf-short")
        rule.onNodeWithTag("hackrf").performScrollToNode(hasTestTag("easy"))
        rule.onNodeWithTag("easy").performClick()
        assertEquals(listOf("set ${AutoGain.NORMAL} false true"), did)
        rule.saveShot("view-hackrf-options")
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals("back", did.last())
    }

    @Test fun whatReachesTheRestOfTheApp() {
        fun flag(i: Int) = HackRfRadio.asDevice(list[i], Meaning.of(list[i])).topFlag
        assertEquals(ThreatKind.HIDDEN_CAMERA, flag(1)?.kind); assertEquals(Confidence.MEDIUM, flag(1)?.confidence)
        assertEquals(ThreatKind.TRANSMITTER, flag(2)?.kind); assertEquals(Confidence.LOW, flag(2)?.confidence)
        assertNull(flag(0)); assertEquals(0, Meaning.of(list[0]).interest); assertEquals(0, Meaning.of(list[3]).interest); assertEquals(1, Meaning.of(list[4]).interest)
    }
}
