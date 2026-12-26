package com.signalradar.app.root

import com.signalradar.app.wifi.cleanText
import com.signalradar.app.scan.GattCatalog
import com.signalradar.app.scan.Vendors

/** What Android remembers about a device your phone has met. Keys are never read, only whether there is one. */
data class PairedInfo(val address: String, val facts: Map<String, String>) {
    val name get() = facts["Aliase"]?.ifBlank { null } ?: facts["Name"]?.ifBlank { null } ?: "Unnamed device"
    val paired get() = facts["classic key"] == "yes" || facts["LE key"] == "yes"

    fun plain(): List<Pair<String, String>> = buildList {
        val keys = listOfNotNull("classic".takeIf { facts["classic key"] == "yes" }, "LE".takeIf { facts["LE key"] == "yes" })
        add("Pairing" to if (keys.isEmpty()) "Met before, not paired now" else "Paired (${keys.joinToString(" and ")})")
        when (facts["DevType"]) { "1" -> "Classic"; "2" -> "LE"; "3" -> "Classic and LE"; else -> null }?.let { add("Speaks" to it) }
        facts["AddrType"]?.takeIf { facts["DevType"] != "1" }?.let { add("Address" to if (it == "0") "Fixed, from its maker" else "Private, made up by the device") }
        facts["Manufacturer"]?.toIntOrNull()?.let { id -> Vendors.company(id)?.let { add("Bluetooth chip by" to it) } }
        facts["LmpVer"]?.toIntOrNull()?.let { v -> version(v)?.let { add("Bluetooth version" to it) } }
        facts["ModelName"]?.let { add("Model" to it) }
        facts["SdpDiModel"]?.toIntOrNull()?.let { add("Product number" to "0x%04X".format(it)) }
        facts["MaxSessionKeySize"]?.toIntOrNull()?.takeIf { it in 1..16 }?.let {
            add("Encryption strength" to if (it >= 16) "Full (16 bytes)" else "Weak ($it of 16 bytes)")
        }
        facts["Service"]?.split(' ')?.mapNotNull { GattCatalog.number(it) }?.distinct()?.mapNotNull { profile(it) }?.distinct()?.takeIf { it.isNotEmpty() }
            ?.let { add("Can do" to it.joinToString(", ")) }
        facts["Timestamp"]?.toLongOrNull()?.takeIf { it > 1_000_000_000 }?.let { add("Last used" to com.signalradar.app.data.stamp(it * 1000)) }
    }

    companion object {
        /** The only lines ever copied out of Android's file. Everything else, the keys above all, stays there. */
        val SAFE = setOf(
            "Name", "Aliase", "DevType", "AddrType", "DevClass", "Manufacturer", "LmpVer", "LmpSubVer", "ModelName",
            "SdpDiModel", "SdpDiManufacturer", "MaxSessionKeySize", "Service", "Timestamp",
        )
        private val HEADER = Regex("\\[([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})]")

        /** Runs on the root side: file lines in, "address, item, value" out. */
        fun pick(lines: Sequence<String>): Sequence<Triple<String, String, String>> = sequence {
            var at: String? = null
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("[")) { at = HEADER.matchEntire(line)?.groupValues?.get(1)?.uppercase(); if (at != null) yield(Triple(at, "met", "yes")); continue }
                val a = at ?: continue
                val cut = line.indexOf('=')
                if (cut <= 0) continue
                val k = line.substring(0, cut).trim()
                when {
                    k == "LinkKey" -> yield(Triple(a, "classic key", "yes"))
                    k == "LE_KEY_PENC" || k == "LE_KEY_LENC" -> yield(Triple(a, "LE key", "yes"))
                    k in SAFE -> yield(Triple(a, k, cleanText(line.substring(cut + 1), 1000) ?: ""))
                }
            }
        }

        fun gather(rows: List<Triple<String, String, String>>): List<PairedInfo> = rows.groupBy { it.first }
            .map { (a, l) -> PairedInfo(a, l.associate { it.second to it.third }) }
            .sortedWith(compareByDescending<PairedInfo> { it.paired }.thenBy { it.name.lowercase() })

        fun version(v: Int): String? = when (v) {
            in 0..3 -> "2.0 or older"; 4 -> "2.1"; 5 -> "3.0"; 6 -> "4.0"; 7 -> "4.1"; 8 -> "4.2"; 9 -> "5.0"; 10 -> "5.1"; 11 -> "5.2"; 12 -> "5.3"; 13 -> "5.4"; 14 -> "6.0"
            else -> null
        }

        private fun profile(id: Int): String? = when (id) {
            0x1101 -> "serial data"; 0x1105, 0x1106 -> "file transfer"; 0x1108, 0x1112, 0x111E, 0x111F -> "calls"
            0x110A, 0x110B, 0x110D -> "music"; 0x110C, 0x110E, 0x110F -> "music buttons"; 0x1115, 0x1116, 0x1117 -> "sharing internet"
            0x1124, 0x1812 -> "keyboard, mouse or controller"; 0x112D -> "SIM access"; 0x112E, 0x112F, 0x1130 -> "contacts"
            0x1132, 0x1133, 0x1134 -> "messages"; 0x180D -> "heart rate"; 0x180F -> "battery level"; 0x184E, 0x1850 -> "LE Audio"
            else -> null
        }
    }
}
