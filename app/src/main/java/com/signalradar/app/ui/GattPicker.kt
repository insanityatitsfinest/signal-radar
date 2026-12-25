package com.signalradar.app.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.gatt.GattSession
import com.signalradar.app.scan.*
import kotlinx.coroutines.delay

/** The version people see in Android's app info, so they can tell whether an update went on. */
@Composable
internal fun appVersion(): String {
    val ctx = LocalContext.current
    return remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "unknown" }
}

/** The way in, shown at the top of the Radar, Devices and Tools screens. */
@Composable
internal fun GattBanner(onClick: () -> Unit) {
    Card(
        onClick = onClick, colors = CardDefaults.cardColors(containerColor = Palette.greenDim),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("GATT explorer", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.text)
                Text("Look inside a Bluetooth device", fontSize = 12.sp, color = Palette.text)
            }
            Text("›", fontSize = 22.sp, color = Palette.text)
        }
    }
}

/** Near the top of every Bluetooth device's page: the way in, or why there isn't one and what to do. */
@Composable
internal fun GattEntry(d: Device, devices: List<Device>, explore: () -> Unit) {
    val ctx = LocalContext.current
    val paired = remember(d.address) { runCatching { GattSession.paired(ctx, d.address) != null }.getOrDefault(false) }
    val twin = devices.firstOrNull { it.source != d.source && it.address == d.address }
    val access = GattAccess.of(d, twin, paired) ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        if (access.open) {
            Button(onClick = explore, modifier = Modifier.fillMaxWidth()) { Text("Open GATT explorer") }
            Text("Read its values, watch them change and send your own.", fontSize = 12.sp, color = Palette.muted)
        } else {
            Text("GATT explorer can't open this one" + if (access.canTry) " yet" else "", fontWeight = FontWeight.SemiBold, color = Palette.amber)
            Text(access.reason.orEmpty(), fontSize = 13.sp, color = Palette.text)
            Text(access.next.orEmpty(), fontSize = 13.sp, color = Palette.muted)
            if (access.canTry) OutlinedButton(onClick = explore) { Text("Try the GATT explorer anyway") }
        }
    }
}

/** One of the phone's own paired devices, heard right now or not. */
internal class PairedDevice(val address: String, val name: String, val classicOnly: Boolean)

@SuppressLint("MissingPermission")
private fun pairedDevices(ctx: Context): List<PairedDevice> = runCatching {
    GattSession.adapter(ctx)?.bondedDevices.orEmpty().map { b ->
        PairedDevice(b.address, runCatching { b.alias }.getOrNull()?.takeIf { it.isNotBlank() } ?: b.name ?: "Unnamed device", b.type == BluetoothDevice.DEVICE_TYPE_CLASSIC)
    }.sortedBy { it.name.lowercase() }
}.getOrDefault(emptyList())

@Composable
internal fun GattPickerScreen(devices: List<Device>, warnings: @Composable () -> Unit, onBack: () -> Unit, open: (address: String, name: String) -> Unit) {
    val ctx = LocalContext.current
    var paired by remember { mutableStateOf(pairedDevices(ctx)) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); paired = pairedDevices(ctx) } }
    BackHandler(onBack = onBack)
    GattPickerView(devices, paired, warnings, onBack, open)
}

@Composable
internal fun GattPickerView(
    devices: List<Device>, paired: List<PairedDevice>, warnings: @Composable () -> Unit, onBack: () -> Unit, open: (String, String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var showClosed by rememberSaveable { mutableStateOf(false) }
    val mine = paired.map { it.address }.toSet()
    val bluetooth = devices.filter { it.source == Source.BLE || it.source == Source.CLASSIC }
    // A gadget heard both ways is one row, and the LE side is the one to open.
    val heard = bluetooth.groupBy { it.address }.map { (_, l) -> l.firstOrNull { it.source == Source.BLE } ?: l.first() }
    fun Device.access() = GattAccess.of(this, bluetooth.firstOrNull { it.source != source && it.address == address }, address in mine)
    val q = query.trim()
    fun hit(vararg s: String?) = q.isEmpty() || s.any { it?.contains(q, true) == true }
    val yours = paired.filter { hit(it.name, it.address) }
    val nearby = heard.filter { it.address !in mine && hit(it.displayName, it.summary, it.address) }
        // Named things first, then roughly by strength, so rows don't jump around under a finger.
        .sortedWith(compareBy<Device> { it.name == null && it.learned == null }.thenByDescending { ((it.smoothRssi ?: -100f) / 10).toInt() }.thenBy { it.displayName })
    val (can, cannot) = nearby.partition { it.access()?.open == true }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow(onBack)
            Column {
                Text("GATT explorer", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.green)
                Text("Pick a device to look inside", fontSize = 13.sp, color = Palette.muted)
            }
        }
        warnings()
        OutlinedTextField(query, { query = it }, placeholder = { Text("Search by name") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { SectionTitle("Paired with your phone") }
            if (yours.isEmpty()) item { Hint(if (q.isEmpty()) "Nothing paired yet. You can still open devices nearby." else "No match.") }
            items(yours, key = { "p" + it.address }) { p ->
                val live = heard.firstOrNull { it.address == p.address }
                if (p.classicOnly && live?.source != Source.BLE)
                    PickRow(p.name, "Classic Bluetooth only, so it has no GATT to explore", null, onClick = null)
                else PickRow(live?.displayName ?: p.name, live?.summary ?: "Not heard right now. Wake it up and keep it close.", live?.rssi) { open(p.address, live?.displayName ?: p.name) }
            }
            item { SectionTitle("Nearby (${can.size})") }
            if (can.isEmpty()) item { Hint(if (q.isEmpty()) "Looking for devices… Wake yours up and keep it close." else "No match.") }
            items(can, key = { "n" + it.address }) { d -> PickRow(d.displayName, d.summary, d.rssi) { open(d.address, d.displayName) } }
            if (cannot.isNotEmpty()) {
                item {
                    TextButton(onClick = { showClosed = !showClosed }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(if (showClosed) "Hide devices that can't be opened" else "Show ${cannot.size} that can't be opened, and why")
                    }
                }
                if (showClosed) items(cannot, key = { "x" + it.address }) { d ->
                    val a = d.access()
                    PickRow(d.displayName, listOfNotNull(a?.reason, a?.next).joinToString(" "), d.rssi, "Try anyway", if (a?.canTry == true) ({ open(d.address, d.displayName) }) else null)
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, fontSize = 13.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))

@Composable
private fun PickRow(name: String, about: String, rssi: Int?, action: String = "Open", onClick: (() -> Unit)?) {
    Card(
        onClick = { onClick?.invoke() }, enabled = onClick != null,
        colors = CardDefaults.cardColors(containerColor = Palette.surface, disabledContainerColor = Palette.surface, disabledContentColor = Palette.muted),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(about, fontSize = 12.sp, color = Palette.muted)
                rssi?.let { Text("$it dBm", fontSize = 12.sp, color = Palette.ble) }
            }
            if (onClick != null) Text(action, color = Palette.green, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
