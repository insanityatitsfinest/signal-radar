package com.signalradar.app.scan

import kotlin.math.pow

enum class Source(val label: String) {
    BLE("BLE"),
    CLASSIC("Bluetooth"),
    WIFI("Wi-Fi"),
    LAN("Network"),
    ALPR("ALPR map"),
    PINEAPPLE("Pineapple"),
    /** Heard by the phone itself listening passively. Rooted edition only. */
    MONITOR("Listening"),
    /** A signal heard by a HackRF One plugged into the phone. */
    HACKRF("HackRF"),
    /** Heard by a USB Wi-Fi adapter plugged into the phone. */
    ADAPTER("USB Wi-Fi"),
}

enum class Confidence(val label: String) { LOW("Weak"), MEDIUM("Likely"), HIGH("Strong") }

enum class ThreatKind(val label: String) {
    FLOCK("Flock / ALPR camera"),
    HIDDEN_CAMERA("Possible hidden camera"),
    CAMERA("Camera"),
    SMART_GLASSES("Camera glasses"),
    BODY_CAM("Body cam / police gear"),
    TRACKER("Tracker"),
    TRANSMITTER("Unknown transmitter"),
}

data class Flag(val kind: ThreatKind, val confidence: Confidence, val reason: String)

data class Device(
    val key: String,
    val source: Source,
    val address: String,
    val name: String?,
    val vendor: String?,
    val category: String,
    val rssi: Int?,
    val smoothRssi: Float?,
    /** Expected RSSI at 1 m, used for the distance estimate. */
    val measuredPower: Int,
    val firstSeen: Long,
    val lastSeen: Long,
    val seenCount: Int,
    val randomizedAddress: Boolean,
    val details: List<Pair<String, String>>,
    val flags: List<Flag>,
    val rttCapable: Boolean = false,
    val rttMeters: Double? = null,
    val rttAt: Long = 0,
    val geoLat: Double? = null,
    val geoLon: Double? = null,
    val geoDistanceM: Double? = null,
    val geoBearingDeg: Double? = null,
    /** Direction found with a 360° sweep (true bearing, degrees). */
    val estBearingDeg: Float? = null,
    /** True when [measuredPower] came from the user's own 1 m calibration. */
    val calibrated: Boolean = false,
    /** The built-in 1 m estimate, kept so a calibration can be undone. */
    val defaultPower: Int = 0,
    val bearingAt: Long = 0,
    val signalAt: Long = lastSeen,
    val recentServices: List<String> = emptyList(),
    /** What it said about itself the last time it was read over a connection. */
    val learned: Learned? = null,
    val model: String? = null,
    /** The latest raw Bluetooth LE broadcast. */
    val broadcast: ByteArray? = null,
    /** Whether it accepts Bluetooth LE connections. Null when that isn't known. */
    val connectable: Boolean? = null,
) {
    fun audibleAt(now: Long): Boolean =
        smoothRssi != null && now - signalAt in 0L..15_000L

    fun bearingAtTime(now: Long): Float? =
        estBearingDeg?.takeIf { now - bearingAt in 0L..120_000L && now - signalAt in 0L..30_000L }

    /** Maker, model and kind of device, for the line under the name. */
    val summary: String
        get() = listOfNotNull(vendor?.let { shortVendor(it) }, model?.takeUnless { displayName.contains(it, true) }, category)
            .distinct().joinToString(" · ")

    val displayName: String
        get() = name?.takeIf { it.isNotBlank() }
            ?: vendor?.let { "${shortVendor(it)} device" }
            ?: "Unknown device"

    val topFlag: Flag? get() = flags.maxByOrNull { it.confidence.ordinal }

    fun hasThreat(minConfidence: Confidence) = flags.any { it.confidence >= minConfidence }

    val estDistanceM: Double?
        get() = geoDistanceM
            ?: rttMeters?.takeIf { System.currentTimeMillis() - rttAt < 15_000 }
            ?: smoothRssi?.let { Rssi.distance(it, measuredPower) }

    val distanceIsMeasured: Boolean
        get() = geoDistanceM != null || (rttMeters != null && System.currentTimeMillis() - rttAt < 15_000)

    /** Not heard recently enough for its signal strength to say where it is now. */
    val isStale: Boolean
        get() {
            val maxAge = when (source) {
                Source.ALPR, Source.LAN -> return false
                Source.WIFI -> 150_000L // Android only allows a Wi-Fi scan about every 30 s
                Source.PINEAPPLE, Source.MONITOR, Source.ADAPTER -> 120_000L
                Source.BLE, Source.CLASSIC, Source.HACKRF -> 30_000L
            }
            return System.currentTimeMillis() - lastSeen > maxAge
        }

    /** Distance to show right now, or null when the last reading is too old to mean anything. */
    val freshDistanceM: Double?
        get() = if (isStale) null else estDistanceM
}

fun shortVendor(v: String): String {
    val cut = v.split(",", " Co.", " Inc", " Ltd", " LLC", " Corp", " Technology", " Technologies", " GmbH", " S.p.A")[0].trim()
    return if (cut.length > 28) cut.take(26) + "…" else cut
}

object Rssi {
    /**
     * Path-loss exponent for the log-distance model. Indoors, walls, furniture and people soak up signal
     * (about 3.0); outdoors with a clear view it's closer to free space (about 2.2).
     */
    @Volatile var indoors: Boolean = true
    val exponent: Double get() = if (indoors) 3.0 else 2.2

    fun distance(rssi: Float, measuredPower: Int, n: Double = exponent): Double =
        10.0.pow((measuredPower - rssi) / (10.0 * n)).coerceIn(0.1, 999.0)

    /** 0..1 strength, for bars and meters. */
    fun strength(rssi: Float): Float = ((rssi + 100f) / 65f).coerceIn(0f, 1f)

    fun formatDistance(m: Double?): String = when {
        m == null -> "—"
        m < 10 -> String.format("%.1f m", m)
        m < 1000 -> "${m.toInt()} m"
        else -> String.format("%.1f km", m / 1000)
    }

    /** Round distance for radar ring labels: "1 m", "25 m", "2 km". */
    fun formatRound(m: Double): String = when {
        m >= 1000 -> if (m % 1000 == 0.0) "${(m / 1000).toInt()} km" else String.format("%.1f km", m / 1000)
        m >= 1 && m % 1 == 0.0 -> "${m.toInt()} m"
        else -> String.format("%.1f m", m)
    }

    private val STEPS = doubleArrayOf(
        1.0, 2.0, 3.0, 5.0, 7.0, 10.0, 15.0, 20.0, 25.0, 30.0, 40.0, 50.0, 75.0, 100.0, 150.0, 200.0,
        300.0, 500.0, 750.0, 1000.0,
    )

    private fun stepDown(v: Double) = STEPS.lastOrNull { it <= v } ?: 1.0
    private fun stepUp(v: Double) = STEPS.firstOrNull { it >= v } ?: 1000.0

    /**
     * Signal strength can't give a precise distance (walls, bodies and antennas move it a lot), so show
     * a range: roughly 0.6x to 1.7x the estimate. Measured distances (map, Wi-Fi RTT) stay exact.
     */
    fun formatRange(m: Double?, measured: Boolean = false): String {
        if (m == null) return "—"
        if (measured) return formatDistance(m)
        val lo = m * 0.6
        val hi = m * 1.7
        return when {
            hi <= 1.0 -> "under 1 m"
            lo < 1.0 -> "under ${formatRound(stepUp(hi))}"
            hi >= 1000 -> "over ${formatRound(stepDown(lo))}"
            else -> {
                val a = stepDown(lo)
                val b = stepUp(hi).let { if (it <= a) stepUp(a + 0.1) else it }
                "${formatRound(a).removeSuffix(" m")}–${formatRound(b)}"
            }
        }
    }
}

fun hex(b: ByteArray, max: Int = 32): String {
    val sb = StringBuilder()
    for (i in 0 until minOf(b.size, max)) {
        sb.append(String.format("%02X", b[i]))
        if (i % 2 == 1 && i < b.size - 1) sb.append(' ')
    }
    if (b.size > max) sb.append("…")
    return sb.toString()
}

fun ageText(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 2 -> "now"
        s < 60 -> "${s}s ago"
        s < 3600 -> "${s / 60}m ago"
        else -> "${s / 3600}h ago"
    }
}
