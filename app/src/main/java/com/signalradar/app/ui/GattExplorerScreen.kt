package com.signalradar.app.ui

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.signalradar.app.gatt.*
import com.signalradar.app.scan.*

/** What the explorer screen can ask for. Kept apart from the connection so the screen can be tested without a radio. */
class ExplorerActions(
    val connect: () -> Unit = {}, val disconnect: () -> Unit = {}, val pair: () -> Unit = {},
    val readAll: () -> Unit = {}, val refresh: () -> Unit = {}, val largerMessages: () -> Unit = {},
    val radioMode: (Int) -> Unit = {}, val pace: (Int) -> Unit = {},
    val read: (Int) -> Unit = {}, val watch: (Int, Boolean) -> Unit = { _, _ -> },
    val send: (Int, ByteArray, GattModel.Send) -> Unit = { _, _, _ -> },
    val sendNote: (Int, Int, ByteArray) -> Unit = { _, _, _ -> },
    val ways: (GattItem) -> List<GattModel.Send> = { emptyList() },
    val clearLog: () -> Unit = {}, val logText: () -> String = { "" },
)

@Composable
fun GattExplorerScreen(address: String, d: Device?, fallbackName: String? = null, onBack: () -> Unit) {
    val model: GattModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val link by model.link.collectAsState()
    val log by model.log.collectAsState()
    val name = d?.displayName ?: fallbackName ?: "Device"
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) model.background(true)
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) model.background(false)
        }
        owner.lifecycle.addObserver(watcher)
        onDispose { owner.lifecycle.removeObserver(watcher) }
    }
    val actions = remember(model, address, name) {
        ExplorerActions(
            connect = { model.connect(address) }, disconnect = model::disconnect, pair = model::pair, readAll = model::readEverything,
            refresh = model::refreshList, largerMessages = model::largerMessages, radioMode = model::radioMode, pace = model::pace,
            read = model::read, watch = model::watch, send = model::send, sendNote = model::sendNote, ways = model::ways,
            clearLog = model::clearLog, logText = { model.logText(name) },
        )
    }
    val ctx = LocalContext.current
    val paired = remember(address, link.pairing) { runCatching { GattSession.paired(ctx, address) != null }.getOrDefault(false) }
    // Picking one of your own paired devices is the go-ahead. Anything else waits for the Connect button.
    LaunchedEffect(address) { if (paired && model.link.value.phase == Link.Phase.IDLE) model.connect(address) }
    val leave = { model.close(); onBack() }
    androidx.activity.compose.BackHandler(onBack = leave)
    ExplorerView(name, paired, d?.broadcast, link, log, actions, leave)
}

@Composable
internal fun ExplorerView(
    name: String, paired: Boolean, broadcast: ByteArray?, link: Link, log: List<LogLine>, act: ExplorerActions, onBack: () -> Unit,
) {
    var showLog by rememberSaveable { mutableStateOf(false) }
    var sending by remember { mutableStateOf<Target?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var closed by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    val notes by GattNotes.all.collectAsState()
    val ready = link.phase == Link.Phase.READY
    val busy = link.doing != null

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow(onBack)
            Column(Modifier.weight(1f)) {
                Text("GATT explorer", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.green)
                Text(name, fontSize = 13.sp, color = Palette.muted, maxLines = 1)
            }
            TextButton(onClick = { showLog = true }) { Text("Log (${log.size})") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "link") { ConnectionCard(paired, link, busy, act) }
            if (broadcast != null) item(key = "broadcast") { BroadcastCard(broadcast) }
            val report = link.report
            if (report == null) {
                item(key = "intro") {
                    Text(
                        "Connect to list everything this device offers. You can read values, watch them change and send your own. " +
                            "Nothing is sent to the device unless you confirm it.", color = Palette.muted, fontSize = 13.sp,
                    )
                }
            } else {
                item(key = "count") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${report.sections.size} services, ${report.itemCount} items", color = Palette.green, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Button(enabled = ready && !busy, onClick = act.readAll) { Text("Read everything") }
                    }
                }
                items(report.sections.size, key = { "s$it" }) { i ->
                    val s = report.sections[i]
                    val open = i !in closed
                    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Column(Modifier.fillMaxWidth().clickable { closed = if (open) closed + i else closed - i }) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OriginTag(s.info)
                                    Spacer(Modifier.weight(1f))
                                    Text(if (open) "Hide" else "Show ${s.items.size}", color = Palette.green, fontSize = 13.sp)
                                }
                                Text(notes[s.uuid] ?: s.info.name, color = Palette.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                s.info.meaning?.let { Text(it, fontSize = 13.sp, color = Palette.muted) }
                            }
                            Code(s.uuid)
                            if (s.info.origin == GattOrigin.PRIVATE) NameButton(s.uuid in notes) { naming = s.uuid }
                            if (open) s.items.forEach { item ->
                                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Palette.surface2)
                                ExplorerItem(s, item, notes[item.uuid], link.live[item.place], ready && !busy, act, { sending = it }) { naming = item.uuid }
                            }
                        }
                    }
                }
            }
        }
    }
    sending?.let { t -> SendDialog(t, act.ways(t.item), { sending = null }) { bytes, how ->
        if (t.note != null) act.sendNote(t.item.place, t.note, bytes) else act.send(t.item.place, bytes, how)
        sending = null
    } }
    naming?.let { uuid -> NameDialog(uuid, notes[uuid].orEmpty()) { naming = null } }
    if (showLog) LogDialog(name, log, act) { showLog = false }
}

/** Where a value is about to go: an item, or one of the notes attached to it. */
internal class Target(val service: GattInfo, val item: GattItem, val title: String, val note: Int? = null)

private const val CAN_WRITE = 0x04 or 0x08 or 0x40

@Composable
private fun ExplorerItem(
    s: GattSection, item: GattItem, note: String?, live: Int?, enabled: Boolean, act: ExplorerActions, send: (Target) -> Unit, rename: () -> Unit,
) {
    val private = item.info.origin == GattOrigin.PRIVATE
    val title = note ?: (if (private) item.label else null) ?: item.info.name
    Text(title, color = Palette.text, fontWeight = FontWeight.SemiBold)
    ValueView(item, alternatives = true)
    if (live != null) Text(if (live == 0) "Waiting for the first update…" else "$live live updates", fontSize = 12.sp, color = Palette.green)
    item.info.meaning?.let { Text(it, fontSize = 13.sp, color = Palette.muted) }
    Text("Apps can: " + abilities(item.bits), fontSize = 12.sp, color = Palette.muted)
    Code(item.uuid)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (item.bits and 0x02 != 0) OutlinedButton(enabled = enabled, onClick = { act.read(item.place) }) { Text("Read") }
        if (item.bits and 0x30 != 0) FilterChip(selected = live != null, enabled = enabled || live != null, onClick = { act.watch(item.place, live == null) },
            label = { Text(if (live != null) "Stop updates" else "Live updates") })
        if (item.bits and CAN_WRITE != 0) OutlinedButton(enabled = enabled, onClick = { send(Target(s.info, item, title)) }) { Text("Send a value") }
    }
    if (private) NameButton(note != null, rename)
    item.notes.forEachIndexed { i, n ->
        Column(Modifier.padding(start = 12.dp, top = 6.dp)) {
            Text(n.info.name, fontSize = 13.sp, color = Palette.text, fontWeight = FontWeight.SemiBold)
            val bytes = n.bytes
            when {
                n.value != null -> Text(n.value!!, fontSize = 14.sp, color = Palette.ble)
                n.problem != null -> Text(n.problem, fontSize = 12.sp, color = Palette.amber)
                bytes != null -> Text("Bytes · ${GattValues.hex(bytes).ifEmpty { "none" }}", fontSize = 12.sp, color = Palette.ble, fontFamily = FontFamily.Monospace)
                else -> Text("Not read yet", fontSize = 12.sp, color = Palette.muted)
            }
            n.info.meaning?.let { Text(it, fontSize = 12.sp, color = Palette.muted) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Code(n.uuid)
                // The live updates switch has its own button above.
                if (GattCatalog.number(n.uuid) != 0x2902) TextButton(enabled = enabled, onClick = { send(Target(s.info, item, "${n.info.name} on $title", i)) }) { Text("Send a value", fontSize = 12.sp) }
            }
        }
    }
}

private fun abilities(bits: Int): String = listOfNotNull(
    "read".takeIf { bits and 0x02 != 0 }, "send with a reply".takeIf { bits and 0x08 != 0 }, "send without a reply".takeIf { bits and 0x04 != 0 },
    "send signed".takeIf { bits and 0x40 != 0 }, "get live updates".takeIf { bits and 0x10 != 0 },
    "get confirmed updates".takeIf { bits and 0x20 != 0 }, "hear broadcasts".takeIf { bits and 0x01 != 0 }, "use extra abilities".takeIf { bits and 0x80 != 0 },
).joinToString(", ").ifEmpty { "nothing listed" }

@Composable
private fun ConnectionCard(paired: Boolean, link: Link, busy: Boolean, act: ExplorerActions) {
    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val ready = link.phase == Link.Phase.READY
            Text(
                when (link.phase) {
                    Link.Phase.READY -> "Connected"; Link.Phase.CONNECTING -> "Connecting"; else -> "Not connected"
                },
                fontWeight = FontWeight.Bold, color = if (ready) Palette.green else Palette.text,
            )
            link.doing?.let { Text(it, fontSize = 13.sp, color = Palette.muted) }
            link.problem?.let { Text(it, fontSize = 13.sp, color = Palette.amber) }
            if (link.listChanged) Text("The device changed its list. Tap Refresh list to see it.", fontSize = 13.sp, color = Palette.amber)
            if (!paired && link.phase in listOf(Link.Phase.IDLE, Link.Phase.CLOSED))
                Text("This device isn't paired with your phone. Connect only if it's yours or you have permission. Its owner may notice.", fontSize = 13.sp, color = Palette.amber)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (link.phase) {
                    Link.Phase.IDLE -> Button(onClick = act.connect) { Text("Connect") }
                    Link.Phase.CLOSED -> Button(onClick = act.connect) { Text("Reconnect") }
                    Link.Phase.CONNECTING -> OutlinedButton(onClick = act.disconnect) { Text("Cancel") }
                    Link.Phase.READY -> {
                        OutlinedButton(onClick = act.disconnect) { Text("Disconnect") }
                        OutlinedButton(enabled = !busy, onClick = act.refresh) { Text("Refresh list") }
                    }
                }
                if (ready && link.pairing == BluetoothDevice.BOND_NONE) OutlinedButton(onClick = act.pair) { Text("Pair") }
            }
            if (!ready) return@Column
            Fact("Pairing", when (link.pairing) { BluetoothDevice.BOND_BONDED -> "Paired"; BluetoothDevice.BOND_BONDING -> "Pairing…"; else -> "Not paired" },
                "Some items only open once the device is paired.")
            Fact("Signal", link.signal?.let { "$it dBm" } ?: "Measuring…", "Closer to zero is stronger. It updates every two seconds.")
            Fact("Message size", "${link.messageSize} bytes", "How much fits in one message. ${(link.messageSize - 3).coerceAtLeast(0)} of them carry your data.")
            if (link.messageSize < 100) TextButton(enabled = !busy, onClick = act.largerMessages) { Text("Ask for larger messages") }
            Fact("Radio mode", listOfNotNull(link.sendPhy, link.receivePhy).distinct().joinToString(" out, ") { GattModel.phyName(it) }.let { if (" out, " in it) "$it in" else it.ifEmpty { "Unknown" } },
                "Fast moves data quicker. Long range reaches further but is slower. Both sides must support it.")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Standard" to BluetoothDevice.PHY_LE_1M_MASK, "Fast" to BluetoothDevice.PHY_LE_2M_MASK, "Long range" to BluetoothDevice.PHY_LE_CODED_MASK).forEach { (label, mask) ->
                    FilterChip(selected = GattModel.phyName(link.sendPhy) == label, enabled = !busy, onClick = { act.radioMode(mask) }, label = { Text(label) })
                }
            }
            Fact("Pace", GattModel.paceName(link.pace), "How often the two talk. Faster uses more battery on both.")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER, BluetoothGatt.CONNECTION_PRIORITY_BALANCED, BluetoothGatt.CONNECTION_PRIORITY_HIGH).forEach { p ->
                    FilterChip(selected = link.pace == p, onClick = { act.pace(p) }, label = { Text(GattModel.paceName(p)) })
                }
            }
        }
    }
}

@Composable
private fun Fact(name: String, value: String, meaning: String) = Column {
    Row { Text("$name · ", color = Palette.muted, fontSize = 14.sp); Text(value, color = Palette.ble, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    Text(meaning, fontSize = 12.sp, color = Palette.muted)
}

@Composable
internal fun BroadcastCard(raw: ByteArray) {
    var open by rememberSaveable { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }) {
                Column(Modifier.weight(1f)) {
                    Text("What it broadcasts", fontWeight = FontWeight.Bold, color = Palette.text)
                    Text("Sent to everyone nearby, without connecting.", fontSize = 12.sp, color = Palette.muted)
                }
                Text(if (open) "Hide" else "Show", color = Palette.green, fontSize = 13.sp)
            }
            if (open) SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val parts = remember(raw) { Broadcast.read(raw) }
                    if (parts.isEmpty()) Text("Nothing in the last broadcast.", fontSize = 13.sp, color = Palette.muted)
                    parts.forEach { p ->
                        Column {
                            Text("${p.name} · ${p.text}", fontSize = 14.sp, color = Palette.text)
                            Text(p.hex, fontSize = 11.sp, color = Palette.muted, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

/** Builds bytes from what's typed, shows exactly what goes out, and sends only after a clear yes. */
@Composable
internal fun SendDialog(t: Target, ways: List<GattModel.Send>, close: () -> Unit, send: (ByteArray, GattModel.Send) -> Unit) {
    val risk = remember(t) { if (t.note != null) GattWrite.Risk.UNKNOWN else GattWrite.risk(t.service, t.item.info) }
    var how by remember(t) { mutableStateOf(ways.firstOrNull() ?: GattModel.Send.CONFIRMED) }
    var bytes by remember(t) { mutableStateOf<ByteArray?>(null) }
    var checking by remember(t) { mutableStateOf(false) }
    var understood by remember(t) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (checking) "Send this to the device?" else "Send a value") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t.title, fontWeight = FontWeight.Bold)
                if (!checking) {
                    ValueEditor { bytes = it }
                    if (t.note == null && ways.size > 1) {
                        Text("How to send", fontSize = 12.sp, color = Palette.muted)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ways.forEach { w -> FilterChip(selected = how == w, onClick = { how = w }, label = { Text(w.label) }) }
                        }
                    }
                } else {
                    Text("Bytes · ${GattValues.hex(bytes!!)}", fontFamily = FontFamily.Monospace, color = Palette.ble)
                    Text(GattWrite.warning(risk), color = if (risk == GattWrite.Risk.NORMAL) Palette.text else if (risk == GattWrite.Risk.HIGH) Palette.red else Palette.amber)
                    if (risk == GattWrite.Risk.HIGH) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = understood, onCheckedChange = { understood = it })
                        Text("I know what this does and accept the risk", modifier = Modifier.clickable { understood = !understood })
                    }
                }
            }
        },
        confirmButton = {
            if (!checking) TextButton(enabled = bytes != null, onClick = { checking = true }) { Text("Next") }
            else TextButton(enabled = risk != GattWrite.Risk.HIGH || understood, onClick = { send(bytes!!, how) }) { Text("Send it") }
        },
        dismissButton = { TextButton(onClick = { if (checking) checking = false else close() }) { Text(if (checking) "Back" else "Cancel") } },
    )
}

/** Text, a number, on or off, or raw bytes. Reports the bytes, or null while what's typed isn't valid. */
@Composable
internal fun ValueEditor(onBytes: (ByteArray?) -> Unit) {
    var kind by remember { mutableStateOf(GattWrite.Kind.TEXT) }
    var text by remember { mutableStateOf("") }
    var size by remember { mutableIntStateOf(1) }
    val result = remember(kind, text, size) { if (text.isEmpty()) null else runCatching { GattWrite.bytes(kind, text, size) } }
    LaunchedEffect(result) { onBytes(result?.getOrNull()) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GattWrite.Kind.entries.forEach { k ->
            FilterChip(selected = kind == k, onClick = { kind = k; text = if (k == GattWrite.Kind.SWITCH) "on" else "" }, label = { Text(k.label) })
        }
    }
    when (kind) {
        GattWrite.Kind.SWITCH -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("on" to "On", "off" to "Off").forEach { (v, l) -> FilterChip(selected = text == v, onClick = { text = v }, label = { Text(l) }) }
        }
        else -> OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(kind.label) })
    }
    if (kind == GattWrite.Kind.NUMBER) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1, 2, 4).forEach { n -> FilterChip(selected = size == n, onClick = { size = n }, label = { Text(if (n == 1) "1 byte" else "$n bytes") }) }
    }
    result?.exceptionOrNull()?.message?.let { Text(it, fontSize = 13.sp, color = Palette.amber) }
    result?.getOrNull()?.let { Text("Bytes · ${GattValues.hex(it)}", fontSize = 12.sp, color = Palette.muted, fontFamily = FontFamily.Monospace) }
}

@Composable
internal fun LogDialog(name: String, log: List<LogLine>, act: ExplorerActions, close: () -> Unit) {
    val ctx = LocalContext.current
    var message by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) message = try {
            (ctx.contentResolver.openOutputStream(uri) ?: throw java.io.IOException()).use { it.write(act.logText().toByteArray()) }
            "Saved."
        } catch (_: Exception) { "Couldn't save there. Try another place." }
    }
    val time = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US) }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Palette.bg, contentColor = Palette.text) {
            Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Log", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.green, modifier = Modifier.weight(1f))
                    TextButton(onClick = close) { Text("Close") }
                }
                Text("Stays on this phone until you save or share it. It includes the device's name and values, so check it first.", fontSize = 12.sp, color = Palette.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = log.isNotEmpty(), onClick = { save.launch("signal-radar-gatt-log.txt") }) { Text("Save") }
                    OutlinedButton(enabled = log.isNotEmpty(), onClick = {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, act.logText().takeLast(100_000))
                        ctx.startActivity(Intent.createChooser(i, "Share the log"))
                    }) { Text("Share") }
                    TextButton(onClick = act.clearLog) { Text("Clear") }
                }
                if (message.isNotEmpty()) Text(message, color = Palette.amber)
                SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(log.asReversed()) { l ->
                            Row(Modifier.padding(vertical = 3.dp)) {
                                Text(time.format(java.util.Date(l.at)), fontSize = 11.sp, color = Palette.muted, fontFamily = FontFamily.Monospace)
                                Spacer(Modifier.width(8.dp))
                                Text(l.text, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
