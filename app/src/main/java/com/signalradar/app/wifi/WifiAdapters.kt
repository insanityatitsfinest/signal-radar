package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe

/** Tells which chip is inside a plugged-in USB Wi-Fi adapter, and whether the app can use it. */
object WifiAdapters {
    /** [why] says what's in the way when the app can't use it. */
    class Known(val chip: String, val why: String?) { val works get() = why == null }

    private val chips: Map<Int, String> by lazy {
        val m = HashMap<Int, String>()
        WifiAdapters::class.java.getResourceAsStream("/wifi/adapters.txt")?.bufferedReader()?.forEachLine { line ->
            if (line.isBlank() || line[0] == '#') return@forEachLine
            val w = line.trim().split(' ')
            for (group in w.drop(1)) {
                val vendor = group.substringBefore(':').toInt(16) shl 16
                group.substringAfter(':').split(',').forEach { m[vendor or it.toInt(16)] = w[0] }
            }
        }
        m
    }
    private val drivers = mapOf<String, (UsbPipe, Int, Boolean) -> WifiAdapter>(
        "MT7612U" to { p, _, _ -> Mt7612u(p) },
        "RTL8812AU" to { p, out, fast -> Rtl8812au(p, out, fast) },
        "RTL8821AU" to { p, out, _ -> Rtl8821au(p, out) },
        "RTL8188EU" to { p, out, _ -> Rtl8188eu(p, out) },
        "RTL8192EU" to { p, out, _ -> Rtl8192eu(p, out) },
        "RTL8192CU" to { p, out, _ -> Rtl8192cu(p, out) },
    )
    private val wifiWords = Regex("802\\.11|wlan|wi-?fi|wireless (lan|network)|\\bWUA|11ac|11n", RegexOption.IGNORE_CASE)

    fun look(vendor: Int, product: Int, name: String? = null): Known? {
        if (vendor == 0x0BDA && product == 0x1A2B) return Known("Realtek", "It still pretends to be a disc with Windows software, which some adapters do until a computer switches them over. The app can't do that.")
        val chip = chips[vendor shl 16 or product]
        return when {
            chip in drivers -> Known(chip!!, null)
            chip != null -> Known(chip, "The chip inside, $chip, isn't one the app can use yet.")
            name != null && wifiWords.containsMatchIn(name) -> Known("unknown", "The app doesn't know which chip is inside, so it can't use it.")
            else -> null
        }
    }

    /** [outPipes] is how many outgoing pipes the adapter has, [fast] says it's on a USB 3 connection. */
    fun driver(vendor: Int, product: Int, pipe: UsbPipe, outPipes: Int, fast: Boolean): WifiAdapter? = drivers[chips[vendor shl 16 or product]]?.invoke(pipe, outPipes, fast)

    const val WORKS_WITH = "MT7612U, RTL8812AU, RTL8811AU, RTL8821AU, RTL8188EUS, RTL8192EU and RTL8192CU"
}
