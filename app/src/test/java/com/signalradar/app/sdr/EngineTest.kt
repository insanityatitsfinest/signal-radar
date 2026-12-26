package com.signalradar.app.sdr

import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.math.abs

/** Runs the whole listening engine against the pretend HackRF, in real time. */
class EngineTest {
    private class Seen : Results {
        @Volatile var pictures = 0; @Volatile var last: Picture? = null
        @Volatile var signals = emptyList<Found>(); @Volatile var home: HomeReading? = null; @Volatile var chirps = emptyList<Chirp>(); @Volatile var note: String? = null
        override fun picture(p: Picture) { pictures++; last = p }
        override fun signals(list: List<Found>) { signals = list }
        override fun home(r: HomeReading) { home = r }
        override fun chirps(list: List<Chirp>, seconds: Double) { chirps = list }
        override fun note(text: String?) { note = text }
    }

    private fun run(fake: FakeHackRf, job: Engine.() -> Unit, watch: (Seen, Engine) -> Unit) {
        val seen = Seen(); var on = true; var error: Throwable? = null
        val radio = HackRf(FakePipe(fake), 0x0107).also { it.open() }
        val e = Engine(radio, seen) { on }
        val t = thread { try { e.job() } catch (x: Throwable) { error = x } }
        try { watch(seen, e) } finally { on = false; t.join(5000) }
        assertFalse(t.isAlive); assertNull("$error", error)
        assertEquals(0, fake.mode); assertEquals(emptyList<String>(), fake.wrong)
    }

    private fun until(seconds: Int, what: () -> String, ok: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) { if (System.nanoTime() > end) fail(what()); Thread.sleep(50) }
    }

    @Test fun findsTheCameraByItselfAndWhatIsNewInAnotherRoom() {
        val bug = OnAir(914_200_000, -58f, widthHz = 120_000, there = false)
        val fake = FakeHackRf(listOf(OnAir(98_100_000, -55f, widthHz = 150_000), OnAir(5_800_000_000, -68f, OnAir.Kind.NTSC, 8_000_000), OnAir(2_437_000_000, -65f, OnAir.Kind.NOISE, 18_000_000, 0.02, 0.05), bug))
        run(fake, { look(Look.CAMERAS.spans, Settings()) }) { seen, e ->
            until(25, { "no camera in ${seen.signals}" }) { seen.signals.any { it.isVideo } }
            val cam = seen.signals.first { it.isVideo }
            assertTrue("$cam", abs(cam.hz - 5_800_000_000) < 2_500_000)
            assertEquals(3, Meaning.of(cam).interest)
            assertEquals("${seen.signals}", 1, seen.signals.count { it.isVideo })
            e.saveSpot = true
            until(5, { "no spot" }) { e.spot != null }
            bug.there = true
            until(15, { "nothing new in ${seen.signals}" }) { seen.signals.any { abs(it.hz - 914_200_000) < 100_000 && (it.than ?: 0f) > 15 } }
            val fm = seen.signals.first { abs(it.hz - 98_100_000) < 200_000 }
            assertTrue("${fm.than}", (fm.than ?: 99f) < 6)
            assertEquals(2, Meaning.of(seen.signals.first { abs(it.hz - 914_200_000) < 100_000 }).interest)
            assertEquals(Engine.COLUMNS, seen.last!!.hz.size); assertEquals(5, seen.last!!.cuts.size)
        }
    }

    @Test fun everythingAtOnceKeepsUp() {
        val fake = FakeHackRf(listOf(OnAir(162_550_000, -70f)))
        run(fake, { look(Look.EVERYTHING.spans, Settings()) }) { seen, _ ->
            until(20, { "found ${seen.signals}, ${seen.last?.perSecond} a second" }) { seen.signals.any { it.steady && abs(it.hz - 162_550_000) < 60_000 } }
            assertEquals("${seen.signals}", 1, seen.signals.size)
            assertTrue("${seen.signals}", abs(seen.signals[0].hz - 162_550_000) < 12_000)
        }
    }

    @Test fun meterRisesWhileWalkingCloser() {
        val steps = listOf(-90f, -75f, -60f, -35f)
        val air = steps.map { OnAir(433_920_000, it, there = false) }
        run(FakeHackRf(air), { home(433_920_000, 40_000, Settings()) }) { seen, _ ->
            var before = -1f
            for (a in air) {
                air.forEach { it.there = it === a }
                Thread.sleep(2500)
                val v = seen.home!!.now!!
                assertTrue("$before then $v", v > before + 8); before = v
            }
            assertTrue(seen.home!!.turnedDown); assertTrue(seen.home!!.history.size > 50)
        }
    }

    @Test fun waitsForShortSignals() {
        run(FakeHackRf(listOf(OnAir(315_000_000, -70f, on = 0.03, every = 0.1))), { wait(Wait.M315, Settings()) }) { seen, _ ->
            until(10, { "${seen.chirps}" }) { seen.chirps.any { abs(it.hz - 315_000_000) < 60_000 && it.times >= 3 } }
        }
    }

    @Test fun saysSoWhenTheCableIsPulled() {
        val pipe = FakePipe(FakeHackRf(emptyList())); val radio = HackRf(pipe, 0x0107).also { it.open() }
        var error: Throwable? = null
        val t = thread { try { Engine(radio, Seen()) { true }.look(listOf(Span(400, 440)), Settings()) } catch (x: java.io.IOException) { error = x } }
        Thread.sleep(500); pipe.unplugged = true; t.join(5000)
        assertNotNull(error); radio.close(); assertTrue(pipe.closed)
    }
}
