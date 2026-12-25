package com.signalradar.app.scan

/**
 * Makers' own codes that people have worked out and published. Only names that a public source supports are here.
 *
 * Puffco: names from github.com/TheMoi1/PuffcoBLE and github.com/Fr0st3h/Puffco-Reverse-Engineering-Writeup.
 *   The Lorax codes also match github.com/SoyMilkIsOk/puffco-py. The "PUP" codes appear in the first one only.
 * Silicon Labs' update service: the same two, plus github.com/magikh0e/ha-puffco-peak.
 */
object GattMakers {
    data class Owner(val maker: String, val type: String)

    private val puffco = Owner("Puffco", "Vaporizer")

    private fun info(name: String, meaning: String?, readable: Boolean = false, personal: Boolean = false) =
        GattInfo(name, meaning, GattOrigin.MAKER, unofficial = true, readable = readable, personal = personal)

    private const val PUP = "420b9b40-457d-4abe-a3bf-71609d79581b"
    private const val LORAX = "e276967f-ea8a-478a-a92e-d78f5dd15dd5"
    private const val FIRST_GEN = "06caf9c0-74d3-454f-9be9-e30cd999c17a"
    private const val FIRST_GEN_ITEMS = "f9a98c15-c651-4f34-b656-d100bf58"

    private val services = mapOf(
        PUP to info("Puffco device details", "Puffco's own service for firmware, serial number and similar facts."),
        LORAX to info("Puffco app control", "How Puffco's app reads and controls the device: heat, profiles, lights and battery."),
        FIRST_GEN to info("Puffco controls (older firmware)", "Heat, battery, profiles and lights, on older Puffco firmware."),
        "1d14d6ee-fd63-4fa1-bfa4-8f47b42119f0" to info("Firmware updates (Silicon Labs)", "How the device gets new firmware. Silicon Labs makes the Bluetooth chip."),
    )

    private val items = mapOf(
        "c830ee3e-0e32-4780-a51d-b1b0b38089a4" to info("Trigger", "Called \"trigger\" in public code. What it starts isn't documented."),
        "58b0a7aa-d89f-4bf2-961d-0d892d7439d8" to info("Firmware version", "Which version of Puffco's software it runs.", readable = true),
        "4daad5ae-8a9e-417d-924d-b237ac64ad9c" to info("Firmware fingerprint", "A check code for the installed software, used to confirm it's intact.", readable = true),
        "a5fa5a5d-f28e-47d9-b95b-f82c06177503" to info("Serial number", "The number that identifies this exact unit.", readable = true, personal = true),
        "2dab0217-8a4e-4de8-83c7-8fded59f4599" to info("Device info", "General facts about the unit.", readable = true, personal = true),
        "c364cf1d-117f-4a3b-baae-3e2fce5a248f" to info("Command", "Where Puffco's app sends general commands."),
        "baeb965b-58ac-43bf-9cc5-bfb448ec2e72" to info("Command reply", "Where the device answers those commands."),
        "0d7ec9f3-efe4-4e51-aea0-3a1477a9c37e" to info("Startup software version", "Version of the small program that starts the device.", readable = true),
        "5c03d675-2588-490f-87dc-b88772934bbb" to info("Startup software fingerprint", "A check code for the startup program.", readable = true),

        "05434bca-cc7f-4ef6-bbb3-b1c520b9800c" to info("App control version", "Which version of the app connection it speaks.", readable = true),
        "60133d5c-5727-4f2c-9697-d842c5292a3c" to info("Command", "Where Puffco's app sends requests, such as start heating."),
        "8dc5ec05-8f7d-45ad-99db-3fbde65dbd9c" to info("Command reply", "Where the device answers those requests."),
        "43312cd1-7d34-46ce-a7d3-0a98fd9b4cb8" to info("Live events", "Sends changes as they happen, such as temperature."),

        "f7bf3564-fb6d-4e53-88a4-5e37e0326063" to info("Update control", "Starts and finishes a firmware update."),
        "984227f3-34fc-4045-a5d0-2c581f81a153" to info("Update data", "Carries the new firmware during an update."),
        "0d77cc11-4ac1-49f2-bfa9-cd96ac7a92f8" to info("Installed firmware version", "The version the update service reports.", readable = true),
        "4cc07bcf-0868-4b32-9dad-ba4cc41e5316" to info("Update software version", "Version of the updater itself.", readable = true),
        "4f4a2368-8cca-451e-bfff-cf0e2ee23e9f" to info("Update loader version", "Version of the program that loads updates.", readable = true),
        "25f05c0a-e917-46e9-b2a5-aa2be1245afe" to info("Startup software version", "Version of the Silicon Labs startup program.", readable = true),
    )

    // The older firmware numbers its items after one shared prefix. Names only; the values need Puffco's own app.
    private val firstGen = mapOf(
        0x00 to "Manufacture date", 0x01 to "Unit ID", 0x02 to "Firmware build", 0x20 to "Battery charge",
        0x21 to "Battery voltage", 0x22 to "What it's doing now", 0x23 to "Time in this state", 0x24 to "Total time for this state",
        0x25 to "Heater temperature", 0x26 to "Heater target temperature", 0x27 to "Current light color",
        0x28 to "Heater power", 0x29 to "Heater duty", 0x2A to "Heater voltage", 0x2B to "Heater current",
        0x2C to "Safety temperature estimate", 0x2D to "Heater resistance", 0x2E to "Charging current",
        0x2F to "Total heat cycles", 0x30 to "Total heating time", 0x31 to "Charging state", 0x32 to "Time spent charging",
        0x33 to "Time until full", 0x34 to "Battery temperature", 0x35 to "Up time", 0x36 to "Magnetic field",
        0x37 to "Input current", 0x38 to "Battery capacity", 0x39 to "Battery current", 0x3A to "Dabs left on this charge",
        0x3B to "Dabs per day", 0x3C to "Raw heater temperature", 0x3D to "Raw heater target", 0x3E to "Charging source",
        0x3F to "Chamber type", 0x40 to "Mode command", 0x41 to "Selected heat profile", 0x42 to "Stealth mode",
        0x43 to "Forget paired phones", 0x44 to "Clock", 0x45 to "Temperature override", 0x46 to "Time override",
        0x47 to "Lantern pattern", 0x48 to "Lantern color", 0x49 to "Lantern time", 0x4A to "Lantern on or off",
        0x4B to "Light brightness", 0x4C to "Ready mode profile", 0x4D to "Device name", 0x4E to "First use date",
        0x4F to "Factory reset", 0x50 to "Stop pairing animation", 0x51 to "Trip heat cycles", 0x52 to "Trip heating time",
        0x53 to "Preview color", 0x60 to "Number of heat profiles", 0x61 to "Profile being edited", 0x62 to "Profile name",
        0x63 to "Profile temperature", 0x64 to "Profile time", 0x65 to "Profile color", 0x66 to "Profile light pattern",
        0x67 to "Boost temperature", 0x68 to "Boost time", 0x69 to "Profile threshold temperature",
        0x6A to "Preheat color", 0x6B to "Active color", 0xE0 to "Access key",
    )

    fun service(uuid: String): GattInfo? = services[uuid]

    fun characteristic(uuid: String): GattInfo? = items[uuid] ?: if (uuid.startsWith(FIRST_GEN_ITEMS))
        uuid.substring(FIRST_GEN_ITEMS.length).toIntOrNull(16)?.let { firstGen[it] }?.let { info(it, null) } else null

    /** The maker a service belongs to, when the service alone settles it. */
    fun owner(uuid: String): Owner? = puffco.takeIf { uuid == PUP || uuid == LORAX || uuid == FIRST_GEN }

    /** Every long code named here, for the reference screen. */
    fun all(): List<Triple<String, GattInfo, Boolean>> =
        services.map { Triple(it.key, it.value, true) } + items.map { Triple(it.key, it.value, false) }
}
