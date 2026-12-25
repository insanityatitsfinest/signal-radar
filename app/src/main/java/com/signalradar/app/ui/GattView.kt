package com.signalradar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.gatt.GattNotes
import com.signalradar.app.gatt.GattSession
import com.signalradar.app.scan.*
import kotlinx.coroutines.*

/** The "connect and read" part of a Bluetooth device's page. */
@Composable
internal fun GattPanel(d: Device, foreground: Boolean, connectable: Boolean) {
    val ctx = LocalContext.current
    var loading by remember(d.key) { mutableStateOf(false) }
    var progress by remember(d.key) { mutableStateOf("") }
    var problem by remember(d.key) { mutableStateOf("") }
    var report by remember(d.key) { mutableStateOf<GattReport?>(null) }
    LaunchedEffect(loading, foreground, d.key) {
        if (!foreground) { loading = false; return@LaunchedEffect }
        if (!loading) return@LaunchedEffect
        problem = ""; report = null; progress = "Connecting…"
        try {
            readEverything(ctx, d.address, { progress = it }) { report = it }
        } catch (e: TimeoutCancellationException) {
            problem = "It stopped answering. Check it's awake and close to you, then try again."
        } catch (e: CancellationException) {
            throw e
        } catch (e: GattSession.Ended) {
            problem = e.message.orEmpty()
        } catch (e: SecurityException) {
            problem = "Android blocked this. Allow the Nearby devices permission."
        } catch (e: Exception) {
            problem = "Bluetooth isn't available. Try again."
        }
        loading = false
    }
    val paired = remember(d.address, loading) { runCatching { GattSession.paired(ctx, d.address) != null }.getOrDefault(false) }
    Text("Quick look: reads what the device shares and never changes it. This phone remembers its maker, model and type to name it in your list.")
    if (!paired) Text("It isn't paired with your phone. Connect only if it's yours or you have permission.", fontSize = 13.sp, color = Palette.amber)
    OutlinedButton(enabled = foreground && (loading || connectable), onClick = { loading = !loading }) {
        Text(if (loading) "Cancel" else "Connect and read device info")
    }
    if (loading) Text(progress, color = Palette.muted)
    if (problem.isNotBlank()) GattResult(problem)
    report?.let { GattReportView(it) }
}

private suspend fun readEverything(ctx: android.content.Context, address: String, step: (String) -> Unit, show: (GattReport) -> Unit) {
    withContext(Dispatchers.IO) { Vendors.load(ctx.applicationContext) }
    val peer = GattSession.paired(ctx, address)
        ?: ScanEngine.bluetoothDevice(address)
        ?: throw GattSession.Ended("Android can't find this device right now. Bring it closer and try again.")
    val session = GattSession(ctx, peer)
    var report: GattReport? = null
    try {
        report = session.open()
        show(report)
        val all = report.toRead()
        for ((i, item) in all.withIndex()) {
            step("Reading ${i + 1} of ${all.size}: ${item.info.name}")
            report = try {
                val r = session.read(item.place)
                report!!.with(item.place, r.bytes?.takeIf { _ -> r.ok }, if (r.ok) null else GattReport.problem(r.status))
            } catch (e: SecurityException) {
                report!!.with(item.place, null, "Android keeps this one private")
            }
            show(report)
        }
    } finally {
        session.close()
        // Also when reading stopped halfway: whatever it did say still names the device.
        report?.let { ScanEngine.learn(address, it.learned()) }
    }
}

@Composable
internal fun OriginTag(info: GattInfo) = Tag(
    info.origin.label,
    when (info.origin) {
        GattOrigin.STANDARD -> Palette.green
        GattOrigin.COMPANY, GattOrigin.MAKER -> Palette.ble
        GattOrigin.PRIVATE -> Palette.muted
    },
)

/** Everything a device offers, in plain words first and codes last. */
@Composable
internal fun GattReportView(report: GattReport) {
    val notes by GattNotes.all.collectAsState()
    var naming by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("What's inside · ${report.sections.size} services, ${report.itemCount} items", color = Palette.green, fontWeight = FontWeight.Bold)
        Text("A service is a group of features. The items under it are what an app can read or control.", fontSize = 12.sp, color = Palette.muted)
        if (report.sections.any { s -> s.info.unofficial || s.items.any { it.info.unofficial } })
            Text("Names marked “Maker's own” come from people who studied the device, not from its maker.", fontSize = 12.sp, color = Palette.muted)
        report.sections.forEach { s ->
            Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    OriginTag(s.info)
                    Text(notes[s.uuid] ?: s.info.name, color = Palette.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    s.info.meaning?.let { Text(it, fontSize = 13.sp, color = Palette.muted) }
                    Code(s.uuid)
                    if (s.info.origin == GattOrigin.PRIVATE) NameButton(s.uuid in notes) { naming = s.uuid }
                    if (s.items.isEmpty()) Text("No items inside.", fontSize = 13.sp, color = Palette.muted)
                    s.items.forEach { item ->
                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Palette.surface2)
                        GattItemView(item, notes[item.uuid]) { naming = item.uuid }
                    }
                }
            }
        }
    }
    naming?.let { uuid -> NameDialog(uuid, notes[uuid].orEmpty()) { naming = null } }
}

@Composable
private fun GattItemView(item: GattItem, note: String?, rename: () -> Unit) {
    val info = item.info
    Text(note ?: info.name, color = Palette.text, fontWeight = FontWeight.SemiBold)
    ValueView(item)
    info.meaning?.let { Text(it, fontSize = 13.sp, color = Palette.muted) }
    Text("Apps can: " + item.uses.ifEmpty { "nothing listed" }, fontSize = 12.sp, color = Palette.muted)
    Code(item.uuid)
    if (info.origin == GattOrigin.PRIVATE) NameButton(note != null, rename)
}

/** The value with what it means, or what it could mean when the maker hasn't published it. */
@Composable
internal fun ValueView(item: GattItem, alternatives: Boolean = false) {
    item.problem?.let { Text(it, fontSize = 13.sp, color = Palette.amber) }
    val bytes = item.bytes ?: return
    var shown by remember(item.uuid, item.place) { mutableStateOf(!item.info.personal) }
    if (!shown) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hidden, because it identifies your exact device", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(1f))
            TextButton(onClick = { shown = true }) { Text("Show") }
        }
        return
    }
    val value = item.value
    var more by remember(item.uuid, item.place) { mutableStateOf(false) }
    SelectionContainer {
        Column {
            if (value != null) Text(value, color = Palette.ble, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            else {
                Text(
                    if (item.info.origin == GattOrigin.STANDARD) "Signal Radar can't translate this one yet. Best guesses:"
                    else "The maker hasn't published how to read this. Best guesses:",
                    fontSize = 12.sp, color = Palette.amber,
                )
                val guesses = GattValues.guesses(bytes)
                if (guesses.isEmpty()) Text("No clear match", color = Palette.text, fontSize = 14.sp)
                guesses.forEach { (kind, text) -> Text("$kind · $text", color = Palette.ble, fontSize = 14.sp) }
            }
            if (value == null || item.info.origin != GattOrigin.STANDARD)
                Text("Bytes · ${GattValues.hex(bytes).ifEmpty { "none" }}", fontSize = 11.sp, color = Palette.muted, fontFamily = FontFamily.Monospace)
            else if (more) {
                GattValues.guesses(bytes).forEach { (kind, text) -> Text("As ${kind.lowercase()} · $text", color = Palette.muted, fontSize = 13.sp) }
                Text("As bytes · ${GattValues.hex(bytes).ifEmpty { "none" }}", fontSize = 12.sp, color = Palette.muted, fontFamily = FontFamily.Monospace)
            }
        }
    }
    if (alternatives && value != null && item.info.origin == GattOrigin.STANDARD)
        TextButton(onClick = { more = !more }, contentPadding = PaddingValues(0.dp)) { Text(if (more) "Hide other formats" else "See it as text, number or bytes", fontSize = 12.sp) }
}

@Composable
internal fun Code(uuid: String) = SelectionContainer {
    Text(GattCatalog.shortCode(uuid), fontSize = 11.sp, color = Palette.muted.copy(alpha = 0.7f), fontFamily = FontFamily.Monospace)
}

@Composable
internal fun NameButton(named: Boolean, onClick: () -> Unit) =
    TextButton(onClick = onClick, contentPadding = PaddingValues(0.dp)) { Text(if (named) "Change my name for this" else "Give this my own name", fontSize = 13.sp) }

@Composable
internal fun NameDialog(uuid: String, current: String, close: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember(uuid) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Your name for this") },
        text = {
            Column {
                Text("Use this once you've worked out what it does. It shows on every device with the same code and stays on this phone.")
                OutlinedTextField(text, { text = it.take(80) }, singleLine = true, label = { Text("Name") })
            }
        },
        confirmButton = { TextButton(onClick = { GattNotes.set(ctx, uuid, text); close() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
