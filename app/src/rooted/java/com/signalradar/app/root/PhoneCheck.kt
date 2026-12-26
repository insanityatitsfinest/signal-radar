package com.signalradar.app.root

enum class Fit(val label: String) { YES("Works"), MAYBE("Might work"), NO("Not on this phone"), UNKNOWN("Not checked") }
data class Verdict(val fit: Fit, val why: String)

/** Reads the helper's facts about the phone and says, tool by tool, what to expect. */
class PhoneCheck(private val facts: List<List<String>>) {
    private fun of(k: String) = facts.firstOrNull { it[0] == k }?.getOrNull(1)
    private fun option(name: String) = facts.firstOrNull { it[0] == "option" && it.getOrNull(1) == name }?.getOrNull(2)
    val sdk = facts.firstOrNull { it[0] == "android" }?.getOrNull(2)?.toIntOrNull() ?: 0
    val kernel = of("kernel").orEmpty()
    /** A Qualcomm driver that can be switched to listening. */
    val hasSwitch = of("wifi mode switch").let { it != null && it != "missing" }
    /** Whether that driver was built with listening in it: "yes", "no" or "unknown". The switch alone doesn't tell. */
    private val listeningCode = of("wifi listening code") ?: "unknown"
    /** The phone's own chip, which has several ports. Its driver claims listening for all of them, but only with Wi-Fi off. */
    private val ownRadio = if (hasSwitch) facts.firstOrNull { it[0] == "wifi" && it.getOrNull(1) == "wlan0" }?.getOrNull(4) ?: "0" else null
    /** Radios that can listen while normal Wi-Fi stays on: name to driver. */
    val extraRadios = facts.filter { it[0] == "wifi" && it.getOrNull(3) == "can listen" && it.getOrNull(4) != ownRadio }.map { it[1] to it.getOrElse(2) { "" } }
    private val madeForIt = Regex("nethunter|kali", RegexOption.IGNORE_CASE).containsMatchIn(kernel)

    fun verdict(t: Tool): Verdict = when (t) {
        Tool.SCAN -> if (sdk >= 30) Verdict(Fit.YES, "Needs only root.") else Verdict(Fit.MAYBE, "Made for Android 11 and newer.")
        Tool.BLUETOOTH -> Verdict(Fit.YES, "Needs only root. A few ROMs keep the log somewhere else, and the tool says so.")
        Tool.PAIRS -> if (of("pairing file") == "yes") Verdict(Fit.YES, "Needs only root.") else Verdict(Fit.NO, "This ROM keeps its pairing list somewhere else.")
        Tool.TRAFFIC, Tool.LINK -> Verdict(Fit.YES, "Needs only root.")
        Tool.LISTEN -> when {
            extraRadios.isNotEmpty() -> Verdict(Fit.YES, "${extraRadios.first().first} can listen while your Wi-Fi stays on.")
            hasSwitch && listeningCode == "no" -> Verdict(Fit.NO, "Your kernel's Wi-Fi driver was built without the listening mode. A kernel built with it adds it.")
            hasSwitch && madeForIt -> Verdict(Fit.YES, "Your kernel is made for this. Wi-Fi is off while it runs.")
            hasSwitch -> Verdict(Fit.MAYBE, (if (listeningCode == "yes") "Your kernel's Wi-Fi driver has the listening mode." else "Your kernel has the switch for it.") + " Some kernels then hear one channel only, or nothing. Trying it is the only way to know.")
            else -> Verdict(Fit.NO, "This kernel has no way to listen. A kernel made for it (such as a NetHunter one for your exact phone and ROM) adds it.")
        }
        Tool.USB -> Verdict(Fit.YES, when {
            option("USB_SERIAL_CP210X") == "yes" && option("MAC80211") == "no" -> "ESP32 boards and sniffer sticks work. For USB Wi-Fi adapters the app brings its own drivers: see USB Wi-Fi adapter in Tools."
            option("MAC80211") == "yes" -> "Your kernel can run some USB Wi-Fi adapters by itself. The app brings drivers for more: see USB Wi-Fi adapter in Tools."
            else -> "Shows what your kernel can use."
        })
    }

    val listening: String get() = when {
        !hasSwitch -> if (extraRadios.isNotEmpty()) "Yes, on ${extraRadios.first().first}" else "Not in this kernel"
        listeningCode == "yes" -> "Yes, built into the Wi-Fi driver"
        listeningCode == "no" -> "No, the Wi-Fi driver was built without it"
        else -> "Has the switch, couldn't tell more"
    }

    /** The few lines that say what kernel this is and whether it can listen, together so one screenshot has them. */
    fun summary(): List<Pair<String, String>> = listOfNotNull(
        facts.firstOrNull { it[0] == "android" }?.let { "Android" to it.getOrElse(1) { "" } },
        "Kernel" to kernel,
        of("kernel built")?.ifBlank { null }?.let { "Kernel built" to it.replace(Regex("^#\\d+ |\\b(SMP|PREEMPT)\\b ?"), "").trim() },
        "Wi-Fi listening mode" to listening,
    )

    /** What the phone said, for reading or sharing. Nothing in it identifies the phone or its owner. */
    fun plain(): List<Pair<String, String>> = buildList {
        facts.firstOrNull { it[0] == "model" }?.let { add("Phone" to it.drop(1).joinToString(" / ")) }
        addAll(summary())
        of("chip")?.ifBlank { null }?.let { add("Processor" to if (it == "kona") "kona (Snapdragon 865)" else it) }
        of("selinux")?.let { add("SELinux" to it) }
        add("Passive listening switch" to if (hasSwitch) "Found" else "Not in this kernel")
        facts.filter { it[0] == "wifi" }.forEach { add("Wi-Fi radio ${it[1]}" to listOfNotNull(it.getOrNull(2)?.ifBlank { null }, it.getOrNull(3)?.ifBlank { null }?.takeIf { _ -> it.getOrNull(4) != ownRadio }).joinToString(", ").ifEmpty { "normal use only" }) }
        of("wifi problem")?.let { add("Wi-Fi driver" to it) }
        if (of("kernel options") == "hidden") add("Kernel options" to "Hidden by this kernel")
        for ((o, label) in listOf("USB_SERIAL_CP210X" to "CP210x boards", "USB_SERIAL_CH341" to "CH340 boards", "USB_ACM" to "USB serial sticks", "MAC80211" to "USB Wi-Fi adapters", "BT_HCIBTUSB" to "USB Bluetooth adapters"))
            option(o)?.let { add(label to if (it == "yes") "Kernel has the driver" else "No driver in this kernel") }
        of("bluetooth log")?.let { add("Android's Bluetooth log" to if (it == "full") "Already on" else "Off") }
    }

    companion object {
        /** Asked for often, and not possible here whatever root allows. */
        fun impossible(sdk: Int) = listOfNotNull(
            "Listening in on other people's Bluetooth connections" to "The phone's Bluetooth chip only passes on what is meant for this phone, plus broadcasts. It takes a sniffer stick, such as an nRF52840 dongle.",
            "Raw radio signals" to "The Wi-Fi and Bluetooth chips don't hand out raw samples. An SDR receiver on USB does.",
            ("Unlimited Bluetooth scanning with the screen off" to "Android pauses open scans when the screen is off and root has no switch for that. Background scanning here asks for the most common kinds of broadcast instead, so it can miss a few.").takeIf { sdk >= 33 },
        )
    }
}
