package com.signalradar.app.scan

/** Turns the bytes a device returns into text people can read. */
object GattValues {
    /** Standard items worth reading: fixed facts and simple levels, never streams or controls. */
    val standard = setOf(
        0x2A00, 0x2A01, 0x2A04, 0x2A07, 0x2A19, 0x2A23, 0x2A24, 0x2A25, 0x2A26, 0x2A27, 0x2A28, 0x2A29,
        0x2A2B, 0x2A38, 0x2A50, 0x2A6D, 0x2A6E, 0x2A6F, 0x2AA6, 0x2AC9,
    )

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)

    /** Readable text, or null when the bytes aren't text. */
    fun text(b: ByteArray): String? {
        val end = b.indexOf(0).let { if (it < 0) b.size else it }
        if ((end until b.size).any { b[it].toInt() != 0 }) return null
        val s = b.copyOf(end).decodeToString()
        if (s.isBlank() || '\uFFFD' in s || s.any { it.isISOControl() && !it.isWhitespace() }) return null
        return s.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            .trim().take(64).ifBlank { null }
    }

    fun hex(b: ByteArray): String = b.take(32).joinToString(" ") { "%02X".format(it) } + if (b.size > 32) " …" else ""

    /** The value in plain words, or null when nobody has published how to read this code. */
    fun decode(uuid: String, b: ByteArray): String? {
        if (b.isEmpty()) return "Empty"
        return when (GattCatalog.number(uuid)) {
            0x2A01 -> if (b.size >= 2) GattText.appearance(u16(b, 0)).let { if (it == "Unknown") "Not set" else it } else null
            0x2A04 -> if (b.size >= 8) timing(b) else null
            0x2A07 -> "${b[0]} dBm"
            0x2A19 -> u8(b, 0).let { if (it <= 100) "$it%" else null }
            0x2A2B -> if (b.size >= 7 && u16(b, 0) != 0) "%04d-%02d-%02d %02d:%02d".format(u16(b, 0), u8(b, 2), u8(b, 3), u8(b, 4), u8(b, 5)) else null
            0x2A38 -> listOf("Other", "Chest", "Wrist", "Finger", "Hand", "Ear lobe", "Foot").getOrNull(u8(b, 0))
            0x2A50 -> if (b.size >= 7) product(b) else null
            0x2A6D -> if (b.size >= 4) "%.1f hPa".format((u16(b, 0).toLong() or (u16(b, 2).toLong() shl 16)) / 1000.0) else null
            0x2A6E -> if (b.size >= 2) (u16(b, 0).toShort() / 100.0).let { "%.1f °F (%.1f °C)".format(it * 9 / 5 + 32, it) } else null
            0x2A6F -> if (b.size >= 2) "%.0f%%".format(u16(b, 0) / 100.0) else null
            0x2AA6 -> when (u8(b, 0)) { 0 -> "No"; 1 -> "Yes"; else -> null }
            0x2AC9 -> if (u8(b, 0) == 0) "Yes" else null
            0x2A23 -> hex(b)
            in textCodes -> text(b)
            in GattStreams.codes -> GattStreams.decode(GattCatalog.number(uuid)!!, b)
            else -> null
        }
    }

    private val textCodes = setOf(0x2A00, 0x2A24, 0x2A25, 0x2A26, 0x2A27, 0x2A28, 0x2A29)

    /**
     * What bytes with no published meaning could stand for: every reading that gives a sensible answer.
     * These are guesses and are shown as guesses.
     */
    fun guesses(b: ByteArray, now: Long = System.currentTimeMillis()): List<Pair<String, String>> = buildList {
        if (b.isEmpty()) return@buildList
        text(b)?.let { add("Text" to it) }
        if (b.size == 1 && b[0] in 0..1) add("On or off" to if (b[0].toInt() == 1) "On" else "Off")
        if (b.size in listOf(1, 2, 4, 8)) {
            var v = 0L
            for (i in b.indices) v = v or ((b[i].toLong() and 0xFF) shl (8 * i))
            val signed = when (b.size) { 1 -> b[0].toLong(); 2 -> v.toShort().toLong(); 4 -> v.toInt().toLong(); else -> v }
            add("Whole number" to if (signed == v || b.size == 8) "$v" else "$v, or $signed")
            if (b.size == 4) {
                val f = Float.fromBits(v.toInt())
                if (f.isFinite() && kotlin.math.abs(f) in 0.001f..10_000_000f) add("Decimal" to "%.3f".format(f).trimEnd('0').trimEnd('.', ','))
                if (v * 1000 in 1_420_070_400_000L..now + 366L * 86_400_000L)
                    add("Date" to java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(v * 1000)))
            }
        }
    }

    private fun timing(b: ByteArray): String {
        val min = u16(b, 0); val max = u16(b, 2); val timeout = u16(b, 6)
        if (min == 0xFFFF || max == 0xFFFF) return "No preference"
        fun ms(v: Int) = "%.2f".format(v * 1.25).trimEnd('0').trimEnd('.', ',')
        val every = if (min == max) ms(min) else "${ms(min)} to ${ms(max)}"
        return "Every $every ms" + if (timeout in 10..3200) ", gives up after ${"%.1f".format(timeout / 100.0)} s" else ""
    }

    private fun product(b: ByteArray): String {
        val id = u16(b, 1)
        val company = if (u8(b, 0) == 1) Vendors.company(id)?.let { shortVendor(it) } else null
        val list = when (u8(b, 0)) { 1 -> "Bluetooth"; 2 -> "USB"; else -> "Unknown" }
        return (company ?: "$list company 0x%04X".format(id)) + ", product 0x%04X, version 0x%04X".format(u16(b, 3), u16(b, 5))
    }
}

data class GattItem(
    val uuid: String,
    val info: GattInfo,
    /** What apps can do with it, such as "read" or "live updates". */
    val uses: String,
    /** What the device answered, exactly as sent. */
    val bytes: ByteArray? = null,
    /** Why there's no value, when one was asked for. */
    val problem: String? = null,
    /** Place in the device's own list, so repeated codes stay apart. */
    val place: Int = 0,
    /** Android's property bits, for what can be done with it. */
    val bits: Int = 0,
    val notes: List<GattNote> = emptyList(),
) {
    /** How the maker says to read the number, when the device includes that. */
    private val format get() = notes.firstOrNull { GattCatalog.number(it.uuid) == 0x2904 }?.bytes?.let { GattNotesOnItems.NumberFormat.of(it) }

    val value: String? get() = bytes?.let { b ->
        // Versions and serial numbers in a maker's own code are often plain text, which needs no guessing.
        GattValues.decode(uuid, b) ?: format?.read(b)
            ?: if (info.origin == GattOrigin.MAKER && info.readable) GattValues.text(b) else null
    }

    /** The maker's own label for a private item, read from the device. */
    val label: String? get() = notes.firstOrNull { GattCatalog.number(it.uuid) == 0x2901 }?.value
}

/** A descriptor: a small note attached to an item. */
data class GattNote(val uuid: String, val info: GattInfo, val bytes: ByteArray? = null, val problem: String? = null) {
    val value: String? get() = bytes?.let { GattNotesOnItems.decode(uuid, it) }
}

/** One characteristic as Android lists it: code, property bits and its descriptors' codes. */
data class FoundItem(val uuid: String, val bits: Int, val notes: List<String> = emptyList())

data class GattSection(val uuid: String, val info: GattInfo, val items: List<GattItem>)

/** Everything a device lists over a Bluetooth connection, ready to show. */
data class GattReport(val sections: List<GattSection>) {
    val itemCount get() = sections.sumOf { it.items.size }

    val items get() = sections.flatMap { it.items }

    /** Everything that can be read, facts with a known meaning first. */
    fun toRead(): List<GattItem> = items.filter { "read" in it.uses }.sortedByDescending { it.info.readable }

    fun with(place: Int, bytes: ByteArray?, problem: String?) = change(place) { it.copy(bytes = bytes, problem = problem) }

    private fun change(place: Int, how: (GattItem) -> GattItem) = copy(sections = sections.map { s ->
        if (s.items.none { it.place == place }) s
        else s.copy(items = s.items.map { if (it.place == place) how(it) else it })
    })

    fun withNote(place: Int, index: Int, bytes: ByteArray?, problem: String?) = change(place) { item ->
        item.copy(notes = item.notes.mapIndexed { i, n -> if (i == index) n.copy(bytes = bytes, problem = problem) else n })
    }

    private fun value(id: Int): String? = items
        .firstOrNull { GattCatalog.number(it.uuid) == id && it.value != null }?.value?.takeIf { meaningful(it) }

    /** What the device says about itself, for naming it in the list. */
    fun learned(): Learned {
        val codes = sections.map { it.uuid }
        val owner = codes.firstNotNullOfOrNull { GattMakers.owner(it) }
        val stated = value(0x2A01)?.takeUnless { it == "Not set" || it.startsWith("Category") }
        return Learned(
            name = value(0x2A00), maker = value(0x2A29) ?: owner?.maker, model = value(0x2A24),
            type = owner?.type ?: stated ?: GattCatalog.typeFromServices(codes),
        )
    }

    companion object {
        /** [found]: each service's code with its characteristics' codes and Android property bits. */
        fun of(found: List<Pair<String, List<Pair<String, Int>>>>): GattReport =
            from(found.map { (s, items) -> s to items.map { FoundItem(it.first, it.second) } })

        fun from(found: List<Pair<String, List<FoundItem>>>): GattReport {
            var place = 0
            return GattReport(found.map { (service, items) ->
                GattSection(service, GattCatalog.service(service), items.map { f ->
                    GattItem(f.uuid, GattCatalog.characteristic(f.uuid), uses(f.bits), place = place++, bits = f.bits,
                        notes = f.notes.map { GattNote(it, GattNotesOnItems.info(it)) })
                })
            })
        }

        fun uses(bits: Int): String = listOfNotNull(
            "read".takeIf { bits and 0x02 != 0 },
            "write".takeIf { bits and 0x0C != 0 },
            "live updates".takeIf { bits and 0x30 != 0 },
        ).joinToString(", ")

        /** Android's GATT status codes, in words. */
        fun problem(status: Int): String = when (status) {
            2 -> "The device doesn't share this"
            3 -> "The device doesn't accept changes here"
            5, 8, 12, 15, 137 -> "Locked. Only its own app can read it"
            6 -> "The device doesn't support this"
            7 -> "The device couldn't continue a long value"
            13 -> "The value is the wrong length"
            133 -> "The connection failed (code 133). Try again closer to the device"
            143 -> "The device is too busy. Try again in a moment"
            else -> "No answer (code $status)"
        }
    }
}
