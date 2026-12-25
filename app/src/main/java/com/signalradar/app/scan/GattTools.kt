package com.signalradar.app.scan

/** Readings from standard live items: heart rate, temperature, cycling, blood pressure and similar. */
internal object GattStreams {
    val codes = setOf(0x2A1C, 0x2A35, 0x2A37, 0x2A53, 0x2A5B, 0x2A5E, 0x2A5F, 0x2A63, 0x2A9D, 0x2B7D, 0x2BC3, 0x2A4E, 0x2A06)

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    /** The 16-bit decimal used by medical devices: a 12-bit number and a 4-bit power of ten. */
    fun sfloat(raw: Int): Double? {
        if (raw in listOf(0x07FF, 0x0800, 0x07FE, 0x0802, 0x0801)) return null
        val m = (raw and 0xFFF).let { if (it >= 0x800) it - 0x1000 else it }
        val e = (raw shr 12).let { if (it >= 8) it - 16 else it }
        return m * Math.pow(10.0, e.toDouble())
    }

    private fun float32(b: ByteArray, i: Int): Double {
        val m = (u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)).let { if (it >= 0x800000) it - 0x1000000 else it }
        return m * Math.pow(10.0, b[i + 3].toDouble())
    }

    private fun f(v: Double?, unit: String) = v?.let { "%.1f".format(it).removeSuffix(".0").removeSuffix(",0") + unit } ?: "no reading"

    fun decode(id: Int, b: ByteArray): String? = try {
        val flags = u8(b, 0)
        when (id) {
            0x2A37 -> {
                val rate = if (flags and 1 == 0) u8(b, 1) else u16(b, 1)
                "$rate beats per minute" + when ((flags shr 1) and 3) { 2 -> ", not touching skin"; else -> "" }
            }
            0x2A1C -> float32(b, 1).let { t ->
                val c = if (flags and 1 == 0) t else (t - 32) * 5 / 9
                "%.1f °F (%.1f °C)".format(c * 9 / 5 + 32, c)
            }
            0x2A35 -> {
                val unit = if (flags and 1 == 0) " mmHg" else " kPa"
                "${f(sfloat(u16(b, 1)), "")} over ${f(sfloat(u16(b, 3)), unit)}"
            }
            0x2A5E, 0x2A5F -> "${f(sfloat(u16(b, 1)), "%")} oxygen, pulse ${f(sfloat(u16(b, 3)), " per minute")}"
            0x2A53 -> "%.1f mph, %d steps per minute".format(u16(b, 1) / 256.0 * 2.23694, u8(b, 3))
            0x2A5B -> listOfNotNull(
                if (flags and 1 != 0) "${u32(b, 1)} wheel turns" else null,
                if (flags and 2 != 0) "${u16(b, if (flags and 1 != 0) 7 else 1)} pedal turns" else null,
            ).joinToString(", ").ifEmpty { null }
            0x2A63 -> "${u16(b, 2).toShort()} watts"
            0x2A9D -> if (flags and 1 == 0) "%.1f lb (%.1f kg)".format(u16(b, 1) * 0.005 * 2.20462, u16(b, 1) * 0.005)
                else "%.1f lb".format(u16(b, 1) * 0.01)
            0x2B7D -> "Volume ${Math.round(u8(b, 0) / 2.55)}%" + if (u8(b, 1) == 1) ", muted" else ""
            0x2BC3 -> when (flags) { 0 -> "Microphone on"; 1 -> "Microphone muted"; 2 -> "Mute turned off by the device"; else -> null }
            0x2A4E -> when (flags) { 0 -> "Simple mode"; 1 -> "Full mode"; else -> null }
            0x2A06 -> when (flags) { 0 -> "No alert"; 1 -> "Mild alert"; 2 -> "High alert"; else -> null }
            else -> null
        }
    } catch (_: IndexOutOfBoundsException) {
        null
    }
}

/** Descriptors: small notes attached to an item, such as its label or whether live updates are on. */
object GattNotesOnItems {
    val names = mapOf(
        0x2900 to "Extra abilities", 0x2901 to "Label from the device", 0x2902 to "Live updates switch", 0x2903 to "Broadcast switch",
        0x2904 to "Number format", 0x2905 to "Combined format", 0x2906 to "Allowed range", 0x2907 to "Linked report", 0x2908 to "Report number",
        0x2909 to "Number of switches", 0x290A to "Value trigger", 0x290B to "Sensor setup", 0x290C to "How it measures",
        0x290D to "Sensor trigger", 0x290E to "Time trigger", 0x290F to "Complete transport data", 0x2910 to "Measuring schedule", 0x2911 to "Range and accuracy",
    )

    private val meanings = mapOf(
        0x2900 to "Whether it supports checked sending.",
        0x2901 to "What the maker calls this item.",
        0x2902 to "Turns live updates on or off for your phone.",
        0x2904 to "How to turn the bytes into a number, and its unit.",
        0x2906 to "The lowest and highest value it accepts.",
        0x2908 to "Which keyboard, mouse or controller report this is.",
    )

    fun info(uuid: String): GattInfo {
        val id = GattCatalog.number(uuid)
        val name = id?.let { names[it] } ?: return GattInfo("Private note", "Added by the maker, with no public meaning.", GattOrigin.PRIVATE)
        return GattInfo(name, meanings[id], GattOrigin.STANDARD, readable = true)
    }

    fun decode(uuid: String, b: ByteArray): String? = when (GattCatalog.number(uuid)) {
        0x2900 -> if (b.isEmpty()) null else listOfNotNull(
            "checked sending".takeIf { b[0].toInt() and 1 != 0 }, "editable label".takeIf { b[0].toInt() and 2 != 0 },
        ).joinToString(", ").ifEmpty { "None" }.replaceFirstChar { it.uppercase() }
        0x2901 -> GattValues.text(b)
        0x2902 -> if (b.isEmpty()) null else when (b[0].toInt() and 3) { 0 -> "Off"; 1 -> "On"; 2 -> "On, with confirmation"; else -> "On, both kinds" }
        0x2903 -> if (b.isEmpty()) null else if (b[0].toInt() and 1 != 0) "On" else "Off"
        0x2904 -> NumberFormat.of(b)?.describe()
        else -> null
    }

    /** The "number format" descriptor, which lets the app read a private value the way its maker meant it. */
    data class NumberFormat(val type: Int, val exponent: Int, val unit: Int) {
        private val width = mapOf(2 to 1, 4 to 1, 6 to 2, 8 to 4, 12 to 1, 14 to 2, 16 to 4, 20 to 4)

        fun describe(): String {
            val kind = when (type) {
                1 -> "On or off"
                in listOf(2, 4, 6, 8, 10) -> "Whole number"
                in listOf(12, 14, 16, 18) -> "Whole number, can be negative"
                20, 21, 22, 23 -> "Decimal"
                25 -> "Text"
                27 -> "Mixed data"
                else -> "Unlisted format $type"
            }
            return listOfNotNull(kind, units[unit]?.takeIf { it.isNotEmpty() }?.let { "in$it".replace("in%", "in %") }).joinToString(" ")
        }

        fun read(b: ByteArray): String? {
            if (type == 1 && b.size == 1) return if (b[0].toInt() == 0) "Off" else "On"
            if (type == 25) return GattValues.text(b)
            if (width[type] != b.size) return null
            var v = 0L
            for (i in b.indices) v = v or ((b[i].toLong() and 0xFF) shl (8 * i))
            val number: Double = when (type) {
                12 -> b[0].toDouble()
                14 -> v.toShort().toDouble()
                16 -> v.toInt().toDouble()
                20 -> Float.fromBits(v.toInt()).toDouble()
                else -> v.toDouble()
            } * Math.pow(10.0, exponent.toDouble())
            return "%.4f".format(number).trimEnd('0').trimEnd('.', ',') + units[unit].orEmpty()
        }

        companion object {
            fun of(b: ByteArray): NumberFormat? = if (b.size < 7) null
                else NumberFormat(b[0].toInt() and 0xFF, b[1].toInt(), (b[2].toInt() and 0xFF) or ((b[3].toInt() and 0xFF) shl 8))
        }
    }

    private val units = mapOf(
        0x2700 to "", 0x2701 to " m", 0x2702 to " kg", 0x2703 to " s", 0x2704 to " A", 0x2705 to " K", 0x2706 to " mol", 0x2707 to " cd",
        0x2722 to " Hz", 0x2723 to " N", 0x2724 to " Pa", 0x2725 to " J", 0x2726 to " W", 0x2728 to " V", 0x272A to " Ω", 0x272F to " °C",
        0x2731 to " lx", 0x2743 to " rad/s", 0x2713 to " m/s²", 0x2712 to " m/s", 0x2760 to " min", 0x2761 to " h", 0x2762 to " days",
        0x2763 to "°", 0x2780 to " bar", 0x27A6 to " km/h", 0x27A7 to " mph", 0x27A8 to " rpm", 0x27AC to " °F", 0x27AD to "%",
        0x27AF to " beats per minute", 0x27B0 to " mAh", 0x27A2 to " in", 0x27A3 to " ft", 0x27B8 to " lb", 0x27C3 to " dB", 0x27C4 to " ppm",
    )
}

/** Turns what someone types into the bytes to send. */
object GattWrite {
    enum class Kind(val label: String) { TEXT("Text"), NUMBER("Number"), SWITCH("On or off"), HEX("Hex bytes") }

    /** Bytes for [input], or an exception whose message says what to fix. */
    fun bytes(kind: Kind, input: String, size: Int = 1): ByteArray = when (kind) {
        Kind.TEXT -> input.toByteArray()
        Kind.SWITCH -> byteArrayOf(if (input == "on") 1 else 0)
        Kind.HEX -> {
            val clean = input.replace(Regex("0x|[\\s,:-]", RegexOption.IGNORE_CASE), "")
            require(clean.isNotEmpty() && clean.length % 2 == 0 && clean.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) {
                "Use pairs of 0-9 and A-F, like 01 FF."
            }
            clean.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
        Kind.NUMBER -> {
            val v = requireNotNull(input.trim().toLongOrNull()) { "Type a whole number." }
            val low = -(1L shl (8 * size - 1))
            val high = (1L shl (8 * size)) - 1
            require(v in low..high) { "With $size ${if (size == 1) "byte" else "bytes"}, use $low to $high." }
            ByteArray(size) { (v shr (8 * it)).toByte() }
        }
    }

    enum class Risk { NORMAL, UNKNOWN, HIGH }

    private val risky = Regex("firmware|update|reset|unlock|access key|bootloader|startup|dfu|ota\\b|oad|command|trigger|control point|override|forget", RegexOption.IGNORE_CASE)

    private val updaters = Regex("firmware update|dfu|\\(OAD\\)|bootloader|SMP", RegexOption.IGNORE_CASE)

    /** How careful to be before sending to this item. */
    fun risk(service: GattInfo, item: GattInfo): Risk = when {
        risky.containsMatchIn(item.name) || updaters.containsMatchIn(service.name) -> Risk.HIGH
        item.origin == GattOrigin.PRIVATE || item.origin == GattOrigin.COMPANY || item.unofficial -> Risk.UNKNOWN
        else -> Risk.NORMAL
    }

    fun warning(risk: Risk): String = when (risk) {
        Risk.HIGH -> "This one can start, reset, unlock or update the device. A wrong value could leave it stuck or stop it working for good."
        Risk.UNKNOWN -> "The maker hasn't published what this accepts. A wrong value could change settings or stop the device working."
        Risk.NORMAL -> "The device will act on this value right away."
    }
}

/** One piece of a Bluetooth LE broadcast, in plain words. */
data class BroadcastPart(val name: String, val text: String, val hex: String)

object Broadcast {
    private val names = mapOf(
        0x01 to "Flags", 0x02 to "Some services it has", 0x03 to "Services it has", 0x04 to "Some services it has", 0x05 to "Services it has",
        0x06 to "Some services it has", 0x07 to "Services it has", 0x08 to "Short name", 0x09 to "Name", 0x0A to "Transmit power",
        0x0D to "Device class", 0x10 to "Security ID", 0x12 to "Connection timing it wants", 0x14 to "Services it looks for",
        0x15 to "Services it looks for", 0x16 to "Service data", 0x17 to "Meant for one device", 0x18 to "Meant for one device",
        0x19 to "Device type", 0x1A to "Broadcast interval", 0x1B to "Its address", 0x1C to "Connection role", 0x20 to "Service data",
        0x21 to "Service data", 0x24 to "Web address", 0x27 to "Bluetooth features", 0x2A to "Mesh message", 0x2B to "Mesh beacon",
        0x2F to "Resolvable set ID", 0x30 to "Broadcast name", 0x31 to "Encrypted data", 0xFF to "Maker's data",
    )

    fun read(raw: ByteArray): List<BroadcastPart> = buildList {
        var i = 0
        while (i < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0 || i + len >= raw.size) break
            val type = raw[i + 1].toInt() and 0xFF
            val b = raw.copyOfRange(i + 2, i + 1 + len)
            add(BroadcastPart(names[type] ?: "Part 0x%02X".format(type), text(type, b), GattValues.hex(b)))
            i += len + 1
        }
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun long(b: ByteArray, i: Int): String = b.copyOfRange(i, i + 16).reversedArray().joinToString("") { "%02x".format(it) }
        .let { "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }

    private fun text(type: Int, b: ByteArray): String = when {
        type == 0x01 && b.isNotEmpty() -> b[0].toInt().let { f ->
            listOfNotNull(
                "discoverable".takeIf { f and 3 != 0 }, "for a short time".takeIf { f and 1 != 0 },
                "Bluetooth LE only".takeIf { f and 4 != 0 }, "also classic Bluetooth".takeIf { f and 0x18 != 0 },
            ).joinToString(", ").ifEmpty { "None set" }.replaceFirstChar { it.uppercase() }
        }
        type in listOf(0x02, 0x03, 0x14) -> (0 until b.size / 2).joinToString(", ") { GattCatalog.service("%04x".format(u16(b, it * 2))).name }
        type in listOf(0x06, 0x07, 0x15) -> (0 until b.size / 16).joinToString(", ") { GattCatalog.service(long(b, it * 16)).name }
        type in listOf(0x08, 0x09, 0x30) -> GattValues.text(b) ?: "Not readable as text"
        type == 0x0A && b.isNotEmpty() -> "${b[0]} dBm"
        type == 0x16 && b.size >= 2 -> "For ${GattCatalog.service("%04x".format(u16(b, 0))).name}, ${b.size - 2} bytes"
        type == 0x21 && b.size >= 16 -> "For ${GattCatalog.service(long(b, 0)).name}, ${b.size - 16} bytes"
        type == 0x19 && b.size >= 2 -> GattText.appearance(u16(b, 0))
        type == 0x1A && b.size >= 2 -> "Every %.0f ms".format(u16(b, 0) * 0.625)
        type == 0x24 -> GattValues.text(b.drop(1).toByteArray()) ?: "Not readable as text"
        type == 0xFF && b.size >= 2 -> (Vendors.company(u16(b, 0)) ?: "Unlisted company 0x%04X".format(u16(b, 0))) + ", ${b.size - 2} bytes only they can explain"
        else -> "${b.size} bytes"
    }
}
