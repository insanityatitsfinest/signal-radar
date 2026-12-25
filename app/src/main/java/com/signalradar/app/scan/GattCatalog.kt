package com.signalradar.app.scan

/** Who gave a Bluetooth code its meaning, so the app never presents a guess as a fact. */
enum class GattOrigin(val label: String) {
    STANDARD("Bluetooth standard"),
    COMPANY("Registered to a company"),
    MAKER("Maker's own"),
    PRIVATE("Private"),
}

/** What a Bluetooth service or characteristic code stands for, in plain words. */
data class GattInfo(
    val name: String,
    val meaning: String?,
    val origin: GattOrigin,
    /** The name comes from people who studied the device, not from its maker. */
    val unofficial: Boolean = false,
    /** Safe and useful to read: a fixed fact such as a name, version or level. */
    val readable: Boolean = false,
    /** Identifies one exact unit, like a serial number. Kept covered until the user asks. */
    val personal: Boolean = false,
)

/** Names for Bluetooth service and characteristic codes. Never shorten a proprietary UUID. */
object GattCatalog {
    // Enough to be useful before (or without) the full table in assets/gatt_names.txt.
    private val basics = mapOf(
        0x2A00 to "Device Name", 0x2A01 to "Appearance", 0x2A04 to "Peripheral Preferred Connection Parameters",
        0x2A05 to "Service Changed", 0x2A19 to "Battery Level", 0x2A24 to "Model Number String",
        0x2A25 to "Serial Number String", 0x2A26 to "Firmware Revision String",
        0x2A27 to "Hardware Revision String", 0x2A28 to "Software Revision String",
        0x2A29 to "Manufacturer Name String", 0x2A50 to "PnP ID",
    )
    private val basicServices = mapOf(
        0x1800 to "Generic Access", 0x1801 to "Generic Attribute",
        0x180A to "Device Information", 0x180F to "Battery",
    )

    @Volatile var characteristics: Map<Int, String> = basics
        private set
    @Volatile var services: Map<Int, String> = basicServices
        private set
    @Volatile private var members: Map<Int, String> = emptyMap()
    @Volatile private var groups: Map<Int, String> = emptyMap()
    @Volatile private var longServices: Map<String, String> = emptyMap()
    @Volatile private var longCharacteristics: Map<String, String> = emptyMap()

    /** Reads the lines of assets/gatt_names.txt: kind, code and name, separated by tabs. */
    fun load(lines: Sequence<String>) {
        val s = HashMap(basicServices)
        val c = HashMap(basics)
        val m = HashMap<Int, String>()
        val o = HashMap<Int, String>()
        val ls = HashMap<String, String>()
        val lc = HashMap<String, String>()
        for (line in lines) {
            val p = line.split('\t')
            if (p.size != 3) continue
            val (kind, code, name) = p
            val id = if (code.length == 4) code.toIntOrNull(16) else null
            when (kind) {
                "S" -> if (id != null) s[id] = name else ls[code] = name
                "C" -> if (id != null) c[id] = name else lc[code] = name
                "M" -> if (id != null) m[id] = name
                "O" -> if (id != null) o[id] = name
            }
        }
        services = s; characteristics = c; members = m; groups = o
        longServices = ls; longCharacteristics = lc
    }

    private val standard = Regex("0000([0-9a-f]{4})-0000-1000-8000-00805f9b34fb")

    fun number(uuid: String): Int? {
        val s = uuid.trim().lowercase().removePrefix("0x")
        return (if (s.length == 4) s else standard.matchEntire(s)?.groupValues?.get(1))?.toIntOrNull(16)
    }

    /** "0x2A19" for a standard code, or the whole code when it's a private one. */
    fun shortCode(uuid: String): String = number(uuid)?.let { "0x%04X".format(it) } ?: uuid.trim().lowercase()

    fun member(id: Int): String? = members[id]

    fun service(uuid: String): GattInfo {
        val id = number(uuid)
        if (id == null) {
            val key = uuid.trim().lowercase()
            GattMakers.service(key)?.let { return it }
            longServices[key]?.let { return GattInfo(it, GattText.longServices[key], GattOrigin.MAKER) }
            return GattInfo("Private service", "The maker's own code, with no public meaning.", GattOrigin.PRIVATE)
        }
        services[id]?.let { return GattInfo(GattText.serviceNames[id] ?: it, GattText.services[id], GattOrigin.STANDARD) }
        return shared(id, "service")
    }

    fun characteristic(uuid: String): GattInfo {
        val id = number(uuid)
        if (id == null) {
            val key = uuid.trim().lowercase()
            GattMakers.characteristic(key)?.let { return it }
            longCharacteristics[key]?.let { return GattInfo(it, null, GattOrigin.MAKER) }
            return GattInfo("Private item", null, GattOrigin.PRIVATE)
        }
        characteristics[id]?.let {
            return GattInfo(
                GattText.characteristicNames[id] ?: it.removeSuffix(" String"), GattText.characteristics[id], GattOrigin.STANDARD,
                readable = id in GattValues.standard, personal = id == 0x2A25 || id == 0x2A23,
            )
        }
        return shared(id, "item")
    }

    private fun shared(id: Int, what: String): GattInfo =
        groups[id]?.let { GattInfo(it, "Set by an industry group that works with Bluetooth.", GattOrigin.STANDARD) }
            ?: members[id]?.let {
                GattInfo("${shortVendor(it)} $what", "Bluetooth gave this code to $it. Only they define what it does.", GattOrigin.COMPANY)
            }
            ?: GattInfo("Unregistered $what", "Not on Bluetooth's list. Many low-cost gadgets make up short codes like this.", GattOrigin.PRIVATE)

    fun serviceHint(services: List<String>): String? {
        val codes = services.mapNotNull { number(it.substringBefore(' ')) }
        val code = codes.firstOrNull { it in 0x1808..0x18FF && it !in listOf(0x180A, 0x180F) && Vendors.uuid16(it) != null }
            ?: return null
        return Vendors.uuid16(code)
    }

    // Google and Apple codes are built into other brands' products too, so they don't say who made a device.
    private val sharedBrands = listOf("Google", "Apple", "Bluetooth SIG", "Nordic", "Silicon Lab", "Texas Instr", "Qualcomm", "Broadcom")

    /** The company behind an advertised company code, when that points to the maker. */
    fun memberHint(services: List<String>): String? =
        services.mapNotNull { number(it.substringBefore(' ')) }.firstNotNullOfOrNull { members[it] }
            ?.takeUnless { m -> sharedBrands.any { m.startsWith(it, true) } }

    /** One line of the "Services" detail, such as "0x180F Battery Service" or a bare long code, in plain words. */
    fun describeService(line: String): String {
        val code = line.trim().substringBefore(' ')
        val info = service(code)
        return info.name + (info.meaning?.let { "\n$it" } ?: "") + "\n" + shortCode(code)
    }

    /** The kind of device a set of services points to, or null when they're too general to say. */
    fun typeFromServices(uuids: List<String>): String? {
        val codes = uuids.map { it.trim().substringBefore(' ') }
        codes.firstNotNullOfOrNull { GattMakers.owner(it.lowercase())?.type }?.let { return it }
        val ids = codes.mapNotNull { number(it) }.toSet()
        return GattText.types.entries.firstOrNull { it.key in ids }?.value
    }
}

/** What a device said about itself over a Bluetooth connection. Kept on the phone so its name lasts. */
data class Learned(val name: String? = null, val maker: String? = null, val model: String? = null, val type: String? = null) {
    val isEmpty get() = name == null && maker == null && model == null && type == null

    /** "Sony WH-1000XM4", without repeating the maker when the model already starts with it. */
    val label: String?
        get() = when {
            model == null -> null
            maker == null || model.startsWith(shortVendor(maker), true) -> model
            else -> "${shortVendor(maker)} $model"
        }

    fun over(old: Learned?) = Learned(name ?: old?.name, maker ?: old?.maker, model ?: old?.model, type ?: old?.type)

    fun encode(address: String) = listOf(address, name, maker, model, type).joinToString("\t") { it.orEmpty().replace('\t', ' ') }

    companion object {
        fun decode(line: String): Pair<String, Learned>? {
            val p = line.split('\t')
            if (p.size != 5 || p[0].isBlank()) return null
            fun at(i: Int) = p[i].ifBlank { null }
            return p[0] to Learned(at(1), at(2), at(3), at(4))
        }
    }
}

private val genericKinds = setOf("BLE device", "Bluetooth device", "Unknown", "Other")
private val emptyNames = setOf(
    "n/a", "na", "none", "null", "unknown", "default", "device", "ble", "bluetooth", "ble device", "bluetooth device",
    "device name", "empty", "manufacturer name", "manufacturer", "model number", "model", "test", "0", "arduino", "bt device",
)
private val codeLike = Regex("([0-9A-Fa-f]{2}[:\\-_ ]?){6}|[0-9A-Fa-f\\-]{12,}")

/** False for placeholders and bare codes that makers sometimes leave where a name should be. */
internal fun meaningful(s: String?): Boolean =
    !s.isNullOrBlank() && s.trim().lowercase() !in emptyNames && !codeLike.matches(s.trim()) && s.any { it.isLetterOrDigit() }

internal fun resolveRadio(d: Device, peer: Device?): Device {
    if (d.source != Source.BLE && d.source != Source.CLASSIC) return d
    val same = peer?.takeIf { !d.randomizedAddress && !it.randomizedAddress &&
        it.source != d.source && it.source in listOf(Source.BLE, Source.CLASSIC) &&
        it.address.equals(d.address, true) && it.address.isNotBlank() }
    val learned = d.learned ?: same?.learned
    val owner = d.recentServices.firstNotNullOfOrNull { GattMakers.owner(it.trim().lowercase()) }
    val notes = d.details.toMutableList()

    val saidMaker = learned?.maker?.takeIf { meaningful(it) }
    val maker = saidMaker ?: owner?.maker ?: d.vendor ?: if (!d.randomizedAddress) Vendors.ouiVendor(d.address) else null
    when (maker) {
        null -> {}
        saidMaker -> notes += "Maker source" to "Reported by the device"
        owner?.maker -> notes += "Maker source" to "Recognized from its Bluetooth services"
    }
    val model = learned?.model?.takeIf { meaningful(it) }
    model?.let { notes += "Model" to it }
    val kind = d.category.takeUnless { it in genericKinds }
        ?: learned?.type ?: owner?.type ?: GattCatalog.typeFromServices(d.recentServices)
    val known = Learned(null, saidMaker ?: owner?.maker, model, null)

    val reported = d.name?.takeIf { it.isNotBlank() }
    val otherName = same?.name?.takeIf { it.isNotBlank() }
    val title = when {
        reported != null && meaningful(reported) -> reported
        otherName != null && meaningful(otherName) -> {
            notes += "Name source" to "Same public address on ${same!!.source.label}"; otherName
        }
        meaningful(learned?.name) -> { notes += "Name source" to "Read from the device"; learned!!.name!! }
        known.label != null -> { notes += "Name source" to "Maker and model read from the device"; known.label!! }
        reported != null -> reported
        otherName != null -> { notes += "Name source" to "Same public address on ${same!!.source.label}"; otherName }
        else -> {
            val hint = GattCatalog.serviceHint(d.recentServices)
            val company = GattCatalog.memberHint(d.recentServices)
            val suffix = d.address.takeLast(5)
            val brand = (maker ?: company)?.let { shortVendor(it) }
            val evidence = when {
                learned?.type != null && kind == learned.type -> "Type read from the device · $kind"
                hint != null -> "Service match · $hint"
                kind != null -> "Category estimate · $kind"
                maker != null -> "Registered company only"
                company != null -> "Uses a Bluetooth code registered to $company"
                d.randomizedAddress -> "Private or unverified address. No advertised name."
                else -> "No name or matching registry entry"
            }
            notes += "Label source" to evidence
            val type = kind ?: hint?.let { "$it service" } ?: if (brand == null) "Unnamed ${d.source.label}" else "device"
            listOfNotNull(brand, type).joinToString(" ") + " · " + suffix
        }
    }
    return d.copy(name = title, vendor = maker, category = kind ?: d.category, model = model, learned = learned, details = notes)
}
