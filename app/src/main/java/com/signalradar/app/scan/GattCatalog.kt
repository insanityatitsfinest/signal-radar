package com.signalradar.app.scan

/** Common Bluetooth SIG assigned characteristics. Never shorten a proprietary UUID. */
object GattCatalog {
    val characteristics = mapOf(
        0x2A00 to "Device Name", 0x2A01 to "Appearance", 0x2A02 to "Peripheral Privacy Flag",
        0x2A03 to "Reconnection Address", 0x2A04 to "Peripheral Preferred Connection Parameters",
        0x2A05 to "Service Changed", 0x2A06 to "Alert Level", 0x2A07 to "Tx Power Level",
        0x2A08 to "Date Time", 0x2A19 to "Battery Level", 0x2A1C to "Temperature Measurement",
        0x2A23 to "System ID", 0x2A24 to "Model Number String", 0x2A25 to "Serial Number String",
        0x2A26 to "Firmware Revision String", 0x2A27 to "Hardware Revision String",
        0x2A28 to "Software Revision String", 0x2A29 to "Manufacturer Name String",
        0x2A2B to "Current Time", 0x2A35 to "Blood Pressure Measurement",
        0x2A37 to "Heart Rate Measurement", 0x2A38 to "Body Sensor Location",
        0x2A39 to "Heart Rate Control Point", 0x2A49 to "Blood Pressure Feature",
        0x2A4A to "HID Information", 0x2A4B to "Report Map", 0x2A4C to "HID Control Point",
        0x2A4D to "Report", 0x2A4E to "Protocol Mode", 0x2A50 to "PnP ID",
        0x2A53 to "RSC Measurement", 0x2A5B to "CSC Measurement", 0x2A63 to "Cycling Power Measurement",
        0x2A6D to "Pressure", 0x2A6E to "Temperature", 0x2A6F to "Humidity",
        0x2A9D to "Weight Measurement", 0x2ACC to "Fitness Machine Feature",
        0x2ACD to "Treadmill Data", 0x2AD2 to "Indoor Bike Data",
        0x2B29 to "Client Supported Features", 0x2B2A to "Database Hash",
        0x2B3A to "Server Supported Features"
    )
    private val standard = Regex("0000([0-9a-f]{4})-0000-1000-8000-00805f9b34fb")
    fun number(uuid: String): Int? {
        val s = uuid.trim().lowercase().removePrefix("0x")
        return (if (s.length == 4) s else standard.matchEntire(s)?.groupValues?.get(1))?.toIntOrNull(16)
    }
    fun serviceHint(services: List<String>): String? {
        val codes = services.mapNotNull { number(it.substringBefore(' ')) }
        val code = codes.firstOrNull { it in 0x1808..0x18FF && it !in listOf(0x180A, 0x180F) && Vendors.uuid16(it) != null }
            ?: return null
        return Vendors.uuid16(code)
    }
}

internal fun resolveRadio(d: Device, peer: Device?): Device {
    if (d.source != Source.BLE && d.source != Source.CLASSIC) return d
    val same = peer?.takeIf { !d.randomizedAddress && !it.randomizedAddress &&
        it.source != d.source && it.source in listOf(Source.BLE, Source.CLASSIC) &&
        it.address.equals(d.address, true) && it.address.isNotBlank() }
    val reported = d.name?.takeIf { it.isNotBlank() }
    val otherName = same?.name?.takeIf { it.isNotBlank() }
    val maker = d.vendor ?: if (!d.randomizedAddress) Vendors.ouiVendor(d.address) else null
    val notes = d.details.toMutableList()
    val title = when {
        reported != null -> return if (maker == d.vendor) d else d.copy(vendor = maker)
        otherName != null -> { notes += "Name source" to "Same public address on ${same!!.source.label}"; otherName }
        !d.gattName.isNullOrBlank() -> { notes += "Name source" to "Paired device GATT"; d.gattName }
        else -> {
            val hint = GattCatalog.serviceHint(d.recentServices)
            val kind = d.category.takeUnless { it in setOf("BLE device","Bluetooth device","Unknown","Other") }
            val suffix = d.address.takeLast(5)
            val brand = maker?.let { shortVendor(it) }
            val evidence = when {
                hint != null -> "Service match · $hint"
                kind != null -> "Category estimate · $kind"
                brand != null -> "Registered company only"
                d.randomizedAddress -> "Private or unverified address. No advertised name."
                else -> "No name or matching registry entry"
            }
            notes += "Label source" to evidence
            val type = kind ?: hint?.let { "$it service" } ?: if (brand == null) "Unnamed ${d.source.label}" else "device"
            listOfNotNull(brand, type).joinToString(" ") + " · " + suffix
        }
    }
    return d.copy(name = title, vendor = maker, details = notes)
}
