package com.signalradar.app.sdr

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class HackRfTest {
    private fun rig(vararg air: OnAir, paced: Boolean = false): Pair<HackRf, FakeHackRf> {
        val f = FakeHackRf(air.toList(), paced)
        return HackRf(FakePipe(f), 0x0107).also { it.open() } to f
    }

    /** Sweeps [passes] times and returns what stood out. */
    private fun sweep(radio: HackRf, spans: List<Span>, passes: Int, fine: Int = 512, seconds: Float = 0.5f): Pair<Spectrum, List<Finder.Hit>> {
        val s = Spectrum(spans, fine); val r = SweepReader(s); val f = Finder(s)
        radio.setGain(24, 24, false); radio.sweep(spans)
        val b = ByteArray(4 * HackRf.BLOCK); var done = 0
        while (done < passes) { radio.read(b); for (i in 0 until 4) if (r.block(b, i * HackRf.BLOCK, radio.gain)) { done++; f.pass(seconds) } }
        radio.stop()
        assertEquals(0, r.badBlocks)
        return s to f.hits()
    }

    @Test fun opensSafelyAndOnlyListens() {
        val (radio, fake) = rig()
        assertEquals("HackRF One", radio.board); assertEquals("2024.02.1", radio.firmware)
        radio.setGain(39, 21, true)
        assertEquals(32, fake.lna); assertEquals(20, fake.vga); assertEquals(63, radio.gain); assertTrue(fake.amp)
        radio.listen(433_920_000, 8_000_000)
        assertEquals(433_920_000L, fake.centre); assertEquals(8_000_000, fake.rate); assertEquals(1, fake.mode)
        radio.close()
        assertEquals(0, fake.mode); assertFalse(fake.amp); assertFalse(fake.antennaPower)
        assertEquals(emptyList<String>(), fake.wrong)
    }

    @Test fun sweepPutsSignalsWhereTheyAre() {
        // One in every position a step can have, including right at the joins.
        for (mhz in listOf(300.4, 302.0, 306.3, 309.9, 312.0, 314.98, 319.0, 325.1, 333.0, 339.7)) {
            val hz = (mhz * 1e6).toLong()
            val (radio, fake) = rig(OnAir(hz, -75f))
            val (s, hits) = sweep(radio, listOf(Span(300, 340)), 12)
            assertEquals("$mhz: " + hits.map { s.hzAt(it.firstBin) to it.over }, 1, hits.size)
            val h = hits.single()
            assertTrue("$mhz", abs((s.hzAt(h.firstBin) + s.hzAt(h.lastBin)) / 2 - hz) <= 40_000)
            assertTrue(h.steady); assertTrue(h.over > 20)
            assertEquals(emptyList<String>(), fake.wrong)
        }
    }

    @Test fun emptyAirStaysEmpty() {
        val (radio, _) = rig()
        val (_, hits) = sweep(radio, listOf(Span(0, 6000)), 15)
        assertEquals("" + hits.map { it.firstBin to it.over }, 0, hits.size)
        val (_, fine) = sweep(rig().first, listOf(Span(420, 440)), 300, 2048, 0.05f)
        assertEquals(0, fine.size)
    }

    @Test fun severalStretchesAndWideSignals() {
        val (radio, _) = rig(
            OnAir(98_100_000, -60f, widthHz = 150_000), OnAir(881_000_000, -70f, OnAir.Kind.NOISE, 9_000_000),
            OnAir(2_437_000_000, -65f, OnAir.Kind.NOISE, 18_000_000, on = 0.02, every = 0.05), OnAir(5_800_000_000, -72f, OnAir.Kind.NTSC, 8_000_000),
        )
        val (s, hits) = sweep(radio, listOf(Span(60, 120), Span(860, 900), Span(2400, 2500), Span(5700, 5900)), 30, seconds = 0.2f)
        val found = hits.map { Triple((s.hzAt(it.firstBin) + s.hzAt(it.lastBin)) / 2e6, (s.hzAt(it.lastBin) - s.hzAt(it.firstBin)) / 1e6, it.steady) }
        assertEquals("$found", 4, found.size)
        fun near(mhz: Double) = found.single { abs(it.first - mhz) < 2.5 }
        assertTrue(near(98.1).third); assertTrue(near(98.1).second < 0.4)
        assertTrue("$found", near(881.0).third && near(881.0).second in 7.0..11.0)
        assertTrue("$found", !near(2437.0).third && near(2437.0).second in 14.0..21.0)
        assertTrue("$found", near(5800.0).third && near(5800.0).second in 2.0..10.0)
    }

    @Test fun mirrorImagesOfStrongSignalsArentReported() {
        // The second one is strong enough to overload the input.
        for (level in listOf(-52f, -45f)) {
            val (radio, _) = rig(OnAir(101_000_000, level))
            val (s, hits) = sweep(radio, listOf(Span(80, 120)), 15)
            assertEquals("$level: " + hits.map { s.hzAt(it.firstBin) to it.over }, 1, hits.size)
        }
    }

    private fun video(kind: OnAir.Kind, width: Int, level: Float, on: Double = 1.0, every: Double = 0.0): VideoCheck.Outcome {
        val (radio, _) = rig(OnAir(5_800_000_000, level, kind, width, on, every))
        radio.setGain(24, 24, false); radio.listen(5_800_000_000, VideoCheck.RATE)
        val b = ByteArray(VideoCheck.BYTES); radio.read(b)
        return VideoCheck.check(b)
    }

    @Test fun knowsAnalogVideoFromEverythingElse() {
        for (level in listOf(-50f, -65f, -75f)) for (width in listOf(6_000_000, 10_000_000, 16_000_000)) {
            assertEquals("$level $width", VideoCheck.Result.NTSC, video(OnAir.Kind.NTSC, width, level).result)
            assertEquals("$level $width", VideoCheck.Result.PAL, video(OnAir.Kind.PAL, width, level).result)
        }
        assertEquals(VideoCheck.Result.NONE, video(OnAir.Kind.NOISE, 9_000_000, -60f).result)
        assertEquals(VideoCheck.Result.NONE, video(OnAir.Kind.NOISE, 18_000_000, -60f, 0.001, 0.0021).result)
        assertEquals(VideoCheck.Result.NONE, video(OnAir.Kind.TONE, 150_000, -60f).result)
        assertEquals(VideoCheck.Result.NONE, video(OnAir.Kind.TONE, 0, -200f).result)
    }

    /** Wi-Fi and LTE have rhythms of their own. They mustn't pass for video. */
    @Test fun digitalRhythmsArentVideo() {
        val r = java.util.Random(3)
        fun ofdm(useful: Double, guard: Double, carriers: Int, pilotEvery: Int): ByteArray {
            val rate = VideoCheck.RATE; val n = VideoCheck.BYTES / 2; val out = ByteArray(2 * n)
            var at = 0; val u = (useful * rate).toInt(); val g = (guard * rate).toInt()
            val c = DoubleArray(u) { kotlin.math.cos(2 * Math.PI * it / u) }; val s = DoubleArray(u) { kotlin.math.sin(2 * Math.PI * it / u) }
            while (at < n) {
                val bits = IntArray(2 * carriers + 1) { if (it % pilotEvery == 0) 0 else r.nextInt(4) }
                for (i in 0 until u + g) {
                    if (at >= n) break
                    val t = Math.floorMod(i - g, u); var x = 0.0; var y = 0.0
                    for (k in -carriers..carriers) { val p = Math.floorMod((k.toLong() * t).toInt() + bits[k + carriers] * u / 4, u); x += c[p]; y += s[p] }
                    val a = 40 / kotlin.math.sqrt(2.0 * carriers)
                    out[2 * at] = (x * a + r.nextGaussian()).toInt().coerceIn(-127, 127).toByte(); out[2 * at + 1] = (y * a + r.nextGaussian()).toInt().coerceIn(-127, 127).toByte(); at++
                }
            }
            return out
        }
        val wifi = VideoCheck.check(ofdm(3.2e-6, 0.8e-6, 20, 13)); assertEquals("wifi ${wifi.score}", VideoCheck.Result.NONE, wifi.result)
        val lte = VideoCheck.check(ofdm(66.7e-6, 4.7e-6, 60, 6)); assertEquals("lte ${lte.score}", VideoCheck.Result.NONE, lte.result)
        val zero = VideoCheck.check(ByteArray(VideoCheck.BYTES)); assertEquals(VideoCheck.Result.NONE, zero.result)
    }

    @Test fun homingFollowsTheStrengthEvenWhenTheGainChanges() {
        fun level(l: Float, lna: Int, vga: Int, width: Int = 0): Float {
            val (radio, _) = rig(OnAir(433_920_000, l, widthHz = width))
            val t = Tuning.forSignal(433_920_000, 50_000); val h = Homing(t)
            radio.setGain(lna, vga, false); radio.listen(t.centreHz, t.rate)
            val b = ByteArray(16 * HackRf.BLOCK); radio.read(b); h.add(b, b.size)
            assertTrue(h.clipping < 0.01f)
            return h.reading(radio.gain)!!
        }
        val far = level(-90f, 24, 24); val mid = level(-75f, 24, 24); val near = level(-60f, 24, 24)
        assertEquals(15f, mid - far, 2f); assertEquals(15f, near - mid, 2f)

        val e = OnAir(433_920_000, -30f); val (radio, _) = rig(e)
        val t = Tuning.forSignal(433_920_000, 50_000); val h = Homing(t); val auto = AutoGain(AutoGain.HIGH)
        val b = ByteArray(16 * HackRf.BLOCK); var steps = 0
        while (true) {
            radio.setGain(auto.lna, auto.vga, false); radio.listen(t.centreHz, t.rate); radio.read(b); h.add(b, b.size); h.add(b, b.size)
            val v = h.reading(radio.gain)
            if (!auto.adjust(h.clipping)) { assertTrue("$v", v!! > near + 15); break }
            steps++
        }
        assertTrue(steps > 0)
    }

    @Test fun shortSignalsAreTimedGroupedAndNamed() {
        val (radio, _) = rig(OnAir(433_920_000, -70f, on = 0.050, every = 0.120), OnAir(432_300_000, -75f, widthHz = 80_000, on = 0.008, every = 0.9), OnAir(434_900_000, -85f))
        val f = ChirpFinder(Wait.M433.centreHz, Wait.M433.rate)
        radio.setGain(24, 24, false); radio.listen(Wait.M433.centreHz, Wait.M433.rate)
        val b = ByteArray(8 * HackRf.BLOCK); while (f.seconds < 2.6) { val n = radio.read(b); f.add(b, n) }
        val fob = f.chirps.filter { abs(it.hz - 433_920_000) < 60_000 }
        assertEquals("${f.chirps}", 1, fob.size); assertTrue(fob[0].times >= 10); assertEquals(0.05, fob[0].lasted, 0.004)
        assertTrue(chirpGuess(fob[0]).contains("remote"))
        val tire = f.chirps.filter { abs(it.hz - 432_300_000) < 60_000 }
        assertEquals("${f.chirps}", 0.008, tire.first().lasted, 0.002); assertTrue(tire.first().widthHz in 60_000..200_000)
        assertEquals("${f.chirps}", 0, f.chirps.count { abs(it.hz - 434_900_000) < 60_000 && it.lasted < 1 })
        assertTrue("${f.chirps}", f.chirps.size <= 4)
    }

    @Test fun quietPlaceMakesNoChirps() {
        val (radio, _) = rig()
        val f = ChirpFinder(Wait.M915.centreHz, Wait.M915.rate)
        radio.setGain(40, 34, false); radio.listen(Wait.M915.centreHz, Wait.M915.rate)
        val b = ByteArray(8 * HackRf.BLOCK); while (f.seconds < 1.5) { val n = radio.read(b); f.add(b, n) }
        assertEquals("${f.chirps}", 0, f.chirps.size)
    }

    @Test fun bandsFollowOnFromEachOther() {
        Bands.all.zipWithNext { a, b -> assertEquals(a.name, a.toMHz, b.fromMHz, 0.0) }
        assertEquals("FM radio", Bands.at(98_100_000).name); assertEquals("Gadgets (433) and ham radio", Bands.at(433_920_000).name)
        assertEquals("433.92 MHz", Bands.frequency(433_920_000)); assertEquals("5.8 GHz", Bands.frequency(5_800_000_000)); assertEquals("300 MHz", Bands.frequency(300_000_000))
        assertEquals("250 kHz", Bands.width(250_000)); assertEquals("6.0 MHz", Bands.width(6_000_000))
        for (l in Look.entries) for (s in l.spans) assertEquals("$l $s", 0, (s.to - s.from) % 20)
        assertEquals(Span(400, 460), Span.around(400, 450)); assertEquals(Span(433, 453), Span.around(433, 433)); assertEquals(Span(5980, 6000), Span.around(5999, 7000))
    }
}
