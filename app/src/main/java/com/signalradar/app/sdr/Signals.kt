package com.signalradar.app.sdr

import java.util.Locale
import kotlin.math.abs

/** One signal the HackRF hears. Strengths are in dB. */
data class Found(
    val id: Int, val hz: Long, val widthHz: Long, val steady: Boolean,
    /** Above the background. */
    val over: Float,
    /** Share of the time it's there, 0 to 1. */
    val presence: Float,
    val firstSeen: Long, val lastSeen: Long,
    /** How much stronger than at the comparison spot, or null when there is none. */
    val than: Float? = null,
    val video: VideoCheck.Result? = null,
) {
    val band: Band get() = Bands.at(hz)
    /** Where it is, no finer than makes sense for its width. */
    val place: String get() = Bands.frequency(if (widthHz >= 1_000_000) (hz + 500_000) / 1_000_000 * 1_000_000 else hz)
    val isVideo get() = video == VideoCheck.Result.NTSC || video == VideoCheck.Result.PAL
}

/** What a signal probably is and whether it deserves a look. Everything but [certain] ones is a guess and says so. */
class Meaning(val title: String, val text: String, val certain: Boolean, /** 0 everyday, 1 worth knowing, 2 worth a look, 3 found something. */ val interest: Int) {
    companion object {
        fun of(f: Found): Meaning {
            val b = f.band
            val than = f.than
            val near = than != null && than >= if (b.use == Use.BROADCAST || b.use == Use.TOWER) 20f else 15f
            val much = than?.let { "%.0f dB stronger here than at your comparison spot".format(Locale.US, it) }
            return when {
                f.isVideo -> Meaning("Analog video transmitter",
                    "It carries the line rhythm of ${if (f.video == VideoCheck.Result.PAL) "European" else "American"} analog video. That's a wireless camera, a baby monitor, a video sender or a racing drone. The app doesn't show the picture.", true, 3)
                near && b.use == Use.PHONE -> Meaning(b.name, "$much. A phone or cell gadget is probably close by. Your own phone counts, so try airplane mode and look again.", false, 2)
                near -> Meaning(b.name, "$much. Whatever sends it is probably close by.", false, 2)
                b.use == Use.PHONE && f.over >= 25 -> Meaning(b.name, "A phone, tracker or cell camera is probably transmitting close by. Your own phone counts, so try airplane mode and look again.", false, 1)
                f.steady && f.over >= 20 && b.use == Use.GADGET -> Meaning(b.name, "It's on all the time. Most gadgets here only send short chirps, so a camera, microphone or monitor is possible.", false, 2)
                f.steady && f.over >= 20 && b.use == Use.WIRELESS && f.widthHz < 12_000_000 ->
                    Meaning(b.name, "It's on all the time. Wi-Fi and Bluetooth come and go, so a wireless camera, monitor or video link is possible.", false, 2)
                f.steady && f.over >= 20 && b.use == Use.AIR && f.widthHz >= 3_000_000 -> Meaning(b.name, "A wide signal that's on all the time is unusual here. Some imported wireless cameras use this band.", false, 2)
                f.steady && f.over >= 25 && b.use == Use.OTHER && f.hz > 50_000_000 -> Meaning(b.name, "It's on all the time in a band that's usually quiet.", false, 1)
                else -> Meaning(b.name, b.about, false, 0)
            }
        }
    }
}

/** Keeps signals apart and remembers them from one pass to the next. */
class SignalList {
    private val list = ArrayList<Found>()
    val all: List<Found> get() = list.toList()
    /** Set from the screen. The list belongs to the radio's thread, so that empties it. */
    @Volatile var clearSoon = false

    fun update(s: Spectrum, hits: List<Finder.Hit>, spot: Spot?, now: Long) {
        if (clearSoon) { clearSoon = false; list.clear() }
        val used = HashSet<Int>()
        for (h in hits) {
            val from = s.hzAt(h.firstBin); val to = s.hzAt(h.lastBin)
            if (to < 1_000_000) continue // below what a HackRF is made for
            // The strongest part marks the place of a narrow signal. A wide one is lumpy, so take its middle.
            val hz = if (to - from > 1_000_000) (from + to) / 2 else from + Math.round((h.centre - h.firstBin) * s.binHz); val width = to - from + s.binHz.toLong()
            val old = list.filter { it.id !in used && (abs(it.hz - hz) <= maxOf(it.widthHz, width) / 2 + 2 * s.binHz) }.minByOrNull { abs(it.hz - hz) }
            val than = spot?.compare(from, to, h.peak)
            val f = if (old == null) Found(ids.incrementAndGet(), hz, width, h.steady, h.over, h.presence, now, now, than)
            else {
                // Settle on a place instead of jumping about with every pass.
                val k = if (old.steady == h.steady) 0.3 else 1.0
                old.copy(hz = old.hz + ((hz - old.hz) * k).toLong(), widthHz = old.widthHz + ((width - old.widthHz) * k).toLong(), steady = h.steady,
                    over = old.over + 0.4f * (h.over - old.over), presence = h.presence, lastSeen = now, than = than)
            }
            if (old != null) list.remove(old)
            list += f; used += f.id
        }
        // A piece that has since turned out to be part of something bigger.
        val whole = list.filter { it.id in used }
        list.removeAll { o -> now - o.lastSeen > KEEP || o.id !in used && whole.any { abs(it.hz - o.hz) < it.widthHz / 2 } }
    }

    fun setVideo(id: Int, r: VideoCheck.Result) { val i = list.indexOfFirst { it.id == id }; if (i >= 0) list[i] = list[i].copy(video = r) }

    private companion object { const val KEEP = 120_000L; val ids = java.util.concurrent.atomic.AtomicInteger() }
}

/** What was heard at one place, to hold another place against. */
class Spot(s: Spectrum, val at: Long) {
    private val shape = Spectrum(s.spans, s.fine)
    private val most = FloatArray(s.size) { maxOf(s.hold[it], s.average[it], s.floor[it]) }

    /** How much stronger [level] is than anything heard there between the two frequencies. Null if that part wasn't covered. */
    fun compare(fromHz: Long, toHz: Long, level: Float): Float? {
        val a = shape.binAt(fromHz) ?: return null
        val b = shape.binAt(toHz) ?: return null
        var top = Spectrum.NONE
        for (i in maxOf(0, a - 2)..minOf(most.size - 1, b + 2)) top = maxOf(top, most[i])
        return if (top == Spectrum.NONE) null else level - top
    }
}

/** What a short signal could have been. Always a guess: the app only knows where, how long and how often. */
fun chirpGuess(c: Chirp): String {
    val mhz = c.hz / 1e6
    val repeated = c.times >= 3
    return when {
        mhz in 312.0..318.0 && repeated -> "Maybe a car key or garage remote being pressed"
        mhz in 312.0..318.0 -> "Maybe a tire sensor or a car key"
        mhz in 344.0..346.0 -> "Maybe a door or motion sensor of a home alarm"
        mhz in 386.0..394.0 -> "Maybe a garage or gate remote"
        mhz in 433.0..435.0 && repeated -> "Maybe a remote, or a weather station's sensor"
        mhz in 433.0..435.0 -> "Maybe a tire sensor, weather station or other gadget"
        mhz in 902.0..928.0 && c.widthHz > 90_000 && c.lasted > 0.02 -> "Maybe LoRa or a smart meter"
        mhz in 902.0..928.0 -> "Maybe a smart meter, alarm sensor or smart home gadget"
        else -> Bands.at(c.hz).name
    }
}
