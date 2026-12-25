package com.signalradar.app.ui

import com.signalradar.app.scan.GattCatalog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source

internal fun localSummary(d: Device): String = when {
    d.isStale -> "This reading is old. Wait for a fresh observation before judging proximity."
    d.geoDistanceM != null -> "This is a mapped location. It does not confirm a current radio signal."
    d.rssi == null -> "There is no current signal strength to estimate proximity."
    d.distanceIsMeasured -> "The range comes from a timing measurement. It cannot establish direction alone."
    else -> "The range is estimated from signal strength. Walls and reflections can change it. " +
        if (d.bearingAtTime(System.currentTimeMillis()) == null) "Direction is unknown." else "The sweep bearing is temporary."
}

internal fun securityNote(mode: String?) = when (mode) {
    "Open" -> "No recognized encryption advertised. Verify the router settings."
    "WEP (insecure)", "WPA" -> "Legacy security advertised. Review WPA2 or WPA3 settings on your router."
    "Enhanced Open (OWE)" -> "Enhanced Open advertised. Check the network identity before connecting."
    "WPA2", "WPA3", "Enterprise (802.1X)" -> "Encryption advertised. Firmware and authentication settings remain unverified."
    else -> "Security mode unknown."
}

internal fun advertisedServices(d: Device): List<String> =
    d.details.filter { it.first == "Services" }.flatMap { it.second.lines() }
        .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

@Composable
fun DeviceReview(d: Device, foreground: Boolean, explore: () -> Unit = {}) {
    if (d.source != Source.WIFI && d.source != Source.BLE) return
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Security overview", color = Palette.green)
        if (d.source == Source.WIFI) {
            val mode = d.details.firstOrNull { it.first == "Security" }?.second
            Text((mode ?: "Unknown") + " · " + securityNote(mode))
        } else {
            d.details.firstOrNull { it.first == "Label source" || it.first == "Name source" }?.let { Text(it.second) }
            val advertised = advertisedServices(d)
            Text("Advertised BLE services · ${advertised.size}", color = Palette.green)
            Text("Visible without connecting. Connect to see everything it offers.")
            if (advertised.isEmpty()) Text("No service IDs in this advertisement. The device may still provide services.")
            else androidx.compose.foundation.text.selection.SelectionContainer {
                Text(advertised.joinToString("\n\n") { GattCatalog.describeService(it) }, color = Palette.text)
            }
            val connectable = d.details.firstOrNull { it.first == "Connectable" }?.second
            Text("Connectable · " + (connectable ?: "Unknown") + ". Service availability alone cannot confirm a vulnerability.")
            GattPanel(d, foreground, connectable != "no", explore)
        }
    }
}

@Composable
internal fun GattResult(result: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(result, color = Palette.text)
    }
}
