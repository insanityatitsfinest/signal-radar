package com.signalradar.app.wifi

import com.signalradar.app.scan.Classifier
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source
import com.signalradar.app.scan.Vendors

object AirDevices {
    /** The same kind of entries the rest of the app uses, so they show on the radar and in the lists. */
    fun of(map: AirMap, now: Long, source: Source, prefix: String, heardBy: String): List<Device> = map.read {
        val fresh = { last: Long -> now - last < 180_000 }
        nets.values.filter { fresh(it.last) }.map { n ->
            val vendor = Vendors.ouiVendor(n.id)
            Device(
                key = "$prefix${n.id}", source = source, address = n.id, name = n.name, vendor = vendor, category = "Access point",
                rssi = n.rssi?.toInt(), smoothRssi = n.rssi, measuredPower = if ((n.channel ?: 1) > 14) -41 else -35,
                firstSeen = n.first, lastSeen = n.last, seenCount = n.frames, randomizedAddress = Vendors.isLocallyAdministered(n.id),
                details = listOfNotNull(
                    "Address" to n.id, vendor?.let { "Maker" to it }, "Network" to (n.name ?: "Hidden"), n.channel?.let { "Channel" to "$it" },
                    n.locked?.let { "Password" to if (it) "Yes" else "No, it's open" }, "Gadgets seen using it" to "${n.users.size}", "Heard by" to heardBy,
                ),
                flags = Classifier.merge(Classifier.textFlags(n.name), Classifier.vendorFlags(vendor), Classifier.macFlags(n.id)),
            )
        } + users.values.filter { fresh(it.last) }.map { u ->
            val hidden = Vendors.isLocallyAdministered(u.id)
            val vendor = if (hidden) null else Vendors.ouiVendor(u.id)
            val net = u.net?.let { nets[it] }
            Device(
                key = "$prefix${u.id}", source = source, address = u.id, name = null, vendor = vendor, category = "Wi-Fi gadget",
                rssi = u.rssi?.toInt(), smoothRssi = u.rssi, measuredPower = -45,
                firstSeen = u.first, lastSeen = u.last, seenCount = u.frames, randomizedAddress = hidden,
                details = listOfNotNull(
                    "Address" to u.id + if (hidden) "  (made up by the gadget for privacy)" else "", vendor?.let { "Maker" to it },
                    u.net?.let { "Using network" to (net?.name ?: it) }, u.asks.takeIf { it.isNotEmpty() }?.let { "Looking for" to it.joinToString(", ") },
                    "Heard by" to heardBy,
                ),
                flags = Classifier.merge(Classifier.vendorFlags(vendor), if (hidden) emptyList() else Classifier.macFlags(u.id)),
            )
        }
    }
}
