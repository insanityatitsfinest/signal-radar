package com.signalradar.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.scan.Vendors
import com.signalradar.app.scan.ageText
import com.signalradar.app.scan.shortVendor
import com.signalradar.app.wifi.AirMap

private class NetRow(val id: String, val name: String?, val channel: Int?, val rssi: Int?, val users: Int, val last: Long, val locked: Boolean?)
private class UserRow(val id: String, val net: String?, val rssi: Int?, val asks: List<String>, val last: Long)

internal fun makerOf(mac: String) = if (Vendors.isLocallyAdministered(mac)) null else Vendors.ouiVendor(mac)?.let { shortVendor(it) }

/** What a listener heard: access points, and the gadgets using them. [between] goes under the warning and above the lists. */
@Composable
internal fun AirLists(map: AirMap, tick: Long, open: (String) -> Unit, between: @Composable () -> Unit = {}) {
    var by by rememberSaveable { mutableStateOf("nets") }
    val now = System.currentTimeMillis()
    val flood = remember(tick, map) { map.kickFlood(now) }
    val netRows = remember(tick, map) { map.read { nets.values.sortedByDescending { it.rssi ?: -200f }.map { NetRow(it.id, it.name, it.channel, it.rssi?.toInt(), it.users.size, it.last, it.locked) } } }
    val userRows = remember(tick, map) { map.read { users.values.sortedByDescending { it.rssi ?: -200f }.map { u -> UserRow(u.id, u.net?.let { nets[it]?.name ?: it }, u.rssi?.toInt(), u.asks.toList(), u.last) } } }
    Column {
        if (flood != null) InfoCard("Something is forcing gadgets off Wi-Fi",
            "${flood.second} disconnect messages in 10 seconds on ${netRows.firstOrNull { it.id == flood.first }?.name ?: flood.first}. That can be a faulty router, or someone knocking cameras offline.", Palette.red)
        between()
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = by == "nets", onClick = { by = "nets" }, label = { Text("Access points (${netRows.size})") })
            FilterChip(selected = by == "users", onClick = { by = "users" }, label = { Text("Gadgets (${userRows.size})") })
        }
        if (by == "nets") netRows.take(150).forEach { n ->
            AirRow(n.name ?: "Hidden network", listOfNotNull(makerOf(n.id), n.channel?.let { "channel $it" }, "${n.users} using it", if (n.locked == false) "open" else null).joinToString(" · "), n.rssi, ageText(now - n.last)) { open(n.id) }
        } else userRows.take(150).forEach { u ->
            AirRow(makerOf(u.id)?.let { "$it gadget" } ?: "Gadget with a private address", listOfNotNull(u.net?.let { "on $it" }, u.asks.takeIf { it.isNotEmpty() }?.let { "looking for " + it.joinToString(", ") }).joinToString(" · ").ifEmpty { "not on a network" }, u.rssi, ageText(now - u.last)) { open(u.id) }
        }
    }
}

@Composable
internal fun AirRow(title: String, about: String, rssi: Int?, age: String, onClick: (() -> Unit)?) =
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(about, fontSize = 12.sp, color = Palette.muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            rssi?.let { Text("$it dBm", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.pineapple) }
            Text(age, fontSize = 12.sp, color = Palette.muted)
        }
    }
