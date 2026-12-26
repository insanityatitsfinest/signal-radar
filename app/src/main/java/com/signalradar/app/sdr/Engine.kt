package com.signalradar.app.sdr

import java.io.IOException

/** What the plot shows: a few hundred columns squeezed out of all the bins. */
class Picture(val hz: LongArray, val now: FloatArray, val most: FloatArray, val floor: FloatArray, /** Columns where a new stretch starts. */ val cuts: List<Int>, val passes: Int, val perSecond: Float)

class HomeReading(val signalHz: Long, val widthHz: Long, /** dB over the background, or null while waiting. */ val now: Float?, val best: Float, val history: List<Float>, val turnedDown: Boolean)

class Settings(val sensitivity: Int = AutoGain.NORMAL, val booster: Boolean = false, val easy: Boolean = false)

/** Where the engine puts what it finds. Called on the radio's own thread. */
interface Results {
    fun picture(p: Picture)
    fun signals(list: List<Found>)
    fun home(r: HomeReading)
    fun chirps(list: List<Chirp>, seconds: Double)
    fun note(text: String?)
}

/** The jobs a HackRF can be given. Each one runs until [going] says stop. */
class Engine(private val radio: HackRf, private val out: Results, val list: SignalList = SignalList(), private val going: () -> Boolean) {
    private val buffer = ByteArray(8 * HackRf.BLOCK)
    /** Set from the screen, picked up by the next pass. */
    @Volatile var spot: Spot? = null
    @Volatile var saveSpot = false
    @Volatile var checkVideo: Int? = null
    private val checked = HashMap<Int, Long>()
    private var lastCheck = 0L

    private fun gain(g: AutoGain, s: Settings) = radio.setGain(g.lna, g.vga, s.booster)

    /** Reads until there's data. Gives up when the HackRF goes quiet. */
    private fun fill(): Int {
        for (i in 1..3) { val n = radio.read(buffer); if (n > 0) return n; if (!going()) return 0 }
        throw IOException("The HackRF stopped sending. Unplug it, plug it back in and try again.")
    }

    private fun rest(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; while (going() && System.nanoTime() < end) Thread.sleep(50) }

    fun look(spans: List<Span>, settings: Settings) {
        val wide = spans.sumOf { it.to - it.from }
        val s = Spectrum(spans, if (wide <= 120) 2048 else 512)
        val finder = Finder(s)
        val auto = AutoGain(settings.sensitivity)
        gain(auto, settings)
        var shown = 0L; var worked = 0L; var begun = System.nanoTime(); var passes = 0; var rate = 0f; var fresh = false
        try {
            while (going()) {
                val reader = SweepReader(s)
                radio.sweep(spans)
                val began = System.nanoTime(); worked = began
                var again = false
                while (going() && !again) {
                    val n = fill()
                    var at = 0
                    while (at + HackRf.BLOCK <= n) {
                        if (reader.block(buffer, at, radio.gain)) {
                            passes++; fresh = true
                            val t = System.nanoTime(); val dt = (t - worked) / 1e9f
                            // Narrow stretches come round hundreds of times a second. Working them out 20 times is enough.
                            if (dt >= 0.05f) { finder.pass(dt); worked = t }
                        }
                        at += HackRf.BLOCK
                    }
                    if (reader.badBlocks > 2000) throw IOException("The data from the HackRF doesn't make sense. Unplug it, plug it back in and try again.")
                    val t = System.nanoTime()
                    if (fresh && t - shown > 300_000_000) {
                        shown = t; fresh = false
                        if (t - begun > 3_000_000_000) { rate = passes / ((t - begun) / 1e9f); passes = 0; begun = t }
                        val now = System.currentTimeMillis()
                        list.update(s, finder.hits(), spot, now)
                        if (saveSpot && s.sweeps >= 3) { saveSpot = false; spot = Spot(s, now); list.update(s, emptyList(), spot, now) }
                        out.picture(picture(s, rate)); out.signals(list.all)
                        candidate(now)?.let { c ->
                            radio.stop()
                            val r = video(c)
                            list.setVideo(c.id, r.result); checked[c.id] = System.currentTimeMillis(); lastCheck = System.currentTimeMillis()
                            out.signals(list.all); again = true
                        }
                        if (!again && auto.adjust(reader.clipping)) {
                            radio.stop(); gain(auto, settings); again = true
                            out.note("Something close by is very strong, so I turned the sensitivity down.")
                        }
                        if (!again && settings.easy && t - began > 3_000_000_000) { radio.stop(); rest(5_000); again = true }
                    }
                }
                radio.stop()
            }
        } finally { runCatching { radio.stop() } }
    }

    /** The next signal that could be video and hasn't been checked lately. */
    private fun candidate(now: Long): Found? {
        checkVideo?.let { id -> checkVideo = null; list.all.firstOrNull { it.id == id }?.let { return it } }
        if (now - lastCheck < 2_000) return null
        return list.all.filter { f ->
            f.steady && f.lastSeen == now && f.widthHz in 2_000_000..30_000_000 && f.over >= 12 &&
                f.band.use != Use.TOWER && f.band.use != Use.BROADCAST && now - (checked[f.id] ?: 0) > if (f.video == null) 0 else 60_000
        }.maxByOrNull { (if (it.video == null) 1000f else 0f) + it.over }
    }

    private fun video(f: Found): VideoCheck.Outcome {
        val iq = ByteArray(VideoCheck.BYTES)
        radio.listen(f.hz, VideoCheck.RATE)
        try {
            var skip = 4 // the first moments after tuning aren't settled
            var at = 0
            while (at < iq.size && going()) {
                val n = fill()
                if (skip > 0) { skip--; continue }
                val m = minOf(n, iq.size - at); System.arraycopy(buffer, 0, iq, at, m); at += m
            }
            return if (at < iq.size) VideoCheck.Outcome(VideoCheck.Result.NONE, 0f) else VideoCheck.check(iq)
        } finally { radio.stop() }
    }

    fun home(hz: Long, widthHz: Long, settings: Settings) {
        val tuning = Tuning.forSignal(hz, widthHz)
        val meter = Homing(tuning)
        val auto = AutoGain(settings.sensitivity)
        val history = ArrayDeque<Float>()
        var best = 0f; var smooth: Float? = null; var last = 0L
        gain(auto, settings)
        radio.listen(tuning.centreHz, tuning.rate)
        try {
            var skip = 4
            while (going()) {
                val n = fill()
                if (skip > 0) { skip--; continue }
                meter.add(buffer, n)
                val t = System.nanoTime()
                if (t - last < 100_000_000) continue
                last = t
                meter.reading(radio.gain)?.let { r ->
                    val v = r.coerceAtLeast(0f)
                    // Up at once, down gently, so short bursts can be followed too.
                    smooth = smooth?.let { if (v > it) it + 0.6f * (v - it) else it + 0.12f * (v - it) } ?: v
                    best = maxOf(best, smooth!!)
                    history.addLast(smooth!!); while (history.size > 150) history.removeFirst()
                }
                out.home(HomeReading(hz, widthHz, smooth, best, history.toList(), auto.step < settings.sensitivity))
                if (auto.adjust(meter.clipping)) { radio.stop(); gain(auto, settings); radio.listen(tuning.centreHz, tuning.rate); skip = 4 }
            }
        } finally { runCatching { radio.stop() } }
    }

    fun wait(place: Wait, settings: Settings) {
        val finder = ChirpFinder(place.centreHz, place.rate)
        val auto = AutoGain(settings.sensitivity)
        gain(auto, settings)
        radio.listen(place.centreHz, place.rate)
        try {
            var skip = 4; var last = 0L
            while (going()) {
                val n = fill()
                if (skip > 0) { skip--; continue }
                finder.add(buffer, n)
                val t = System.nanoTime()
                if (t - last > 300_000_000) { last = t; out.chirps(finder.chirps.reversed(), finder.seconds) }
            }
        } finally { runCatching { radio.stop() } }
    }

    companion object {
        const val COLUMNS = 480
        fun picture(s: Spectrum, perSecond: Float): Picture {
            val c = minOf(COLUMNS, s.size)
            val hz = LongArray(c); val now = FloatArray(c); val most = FloatArray(c); val floor = FloatArray(c)
            for (i in 0 until c) {
                val a = (i.toLong() * s.size / c).toInt(); val b = maxOf(a, ((i + 1L) * s.size / c).toInt() - 1)
                var n = Spectrum.NONE; var m = Spectrum.NONE; var f = 0f
                for (k in a..b) { n = maxOf(n, s.last[k]); m = maxOf(m, s.hold[k]); f += s.floor[k] }
                hz[i] = s.hzAt((a + b) / 2); now[i] = n; most[i] = m; floor[i] = f / (b - a + 1)
            }
            val cuts = (1 until s.spans.size).map { ((s.firstBin(it).toLong() * c + s.size - 1) / s.size).toInt() }
            return Picture(hz, now, most, floor, cuts, s.sweeps, perSecond)
        }
    }
}
