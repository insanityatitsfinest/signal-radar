package com.signalradar.app.root

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Vendors
import com.signalradar.app.scan.ageText
import com.signalradar.app.scan.shortVendor
import com.signalradar.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What each tool is for and what it changes while it runs, in the words people see. */
internal fun Tool.about(): Pair<String, String> = when (this) {
    Tool.SCAN -> "Android lets apps scan Wi-Fi 4 times in 2 minutes. Root scans as often as you like, so the radar follows you as you walk." to
        "No setting is changed. Uses more battery."
    Tool.BLUETOOTH -> "Shows what your phone and your Bluetooth gadgets say to each other, whichever app is talking. Start it, open the gadget's own app, then come back." to
        "Bluetooth restarts when you start and stop, so earbuds and watches drop for a few seconds. Android's Bluetooth log is on meanwhile and goes back to how it was."
    Tool.PAIRS -> "What Android remembers about every Bluetooth device: its chip, version, encryption strength and when you last used it." to
        "Only reads. Pairing keys are never read or shown."
    Tool.LISTEN -> "Hears access points and the gadgets using them, even ones that never show up in a normal scan, such as a camera on a hidden network." to
        "Only listens. Nothing is sent, and what gadgets say to each other isn't read or saved."
    Tool.TRAFFIC -> "Which servers your apps talk to, how much, and which gadgets announce themselves on your Wi-Fi." to
        "Only listens to this phone's own traffic. Use it on networks you own or may inspect."
    Tool.LINK -> "Signal at each antenna, real speed and lost packets for your own Wi-Fi, and how busy the channels around you are." to "Only reads."
    Tool.USB -> "What's plugged into the USB port and whether your phone's kernel can use it: ESP32 boards, sniffer sticks, Wi-Fi adapters." to "Only reads."
}

@Composable
fun RootScreen(devices: List<Device>, onBack: () -> Unit, open: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler { if (page != null) page = null else onBack() }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Undo.load(ctx) }
    val tool = Tool.entries.firstOrNull { it.name == page }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow { if (page != null) page = null else onBack() }
            Text(tool?.title ?: "Root tools", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.green)
        }
        if (tool == null) Overview { page = it.name } else ToolPage(tool, devices, open)
    }
}

private fun fitColor(f: Fit) = when (f) { Fit.YES -> Palette.green; Fit.MAYBE -> Palette.amber; Fit.NO -> Palette.red; Fit.UNKNOWN -> Palette.muted }

@Composable
private fun Box2(content: @Composable ColumnScope.() -> Unit) =
    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) { Column(Modifier.padding(14.dp), content = content) }

@Composable
private fun Small(text: String, color: Color = Palette.muted, modifier: Modifier = Modifier) = Text(text, fontSize = 13.sp, color = color, modifier = modifier)

@Composable
private fun Pair2(name: String, value: String) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
    Text(name, fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(0.42f))
    Text(value, fontSize = 13.sp, color = Palette.text, modifier = Modifier.weight(0.58f))
}

@Composable
private fun Overview(go: (Tool) -> Unit) {
    val ctx = LocalContext.current
    val root by Root.state.collectAsState()
    val facts by RootTools.facts.collectAsState()
    val checking by RootTools.checking.collectAsState()
    val trouble by RootTools.checkProblem.collectAsState()
    val left by Undo.left.collectAsState()
    val states by RootTools.states.collectAsState()
    val check = remember(facts) { facts?.let { PhoneCheck(it) } }
    var details by rememberSaveable { mutableStateOf(false) }
    val leftovers = left.isNotEmpty() && states.values.none { it.running }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        if (leftovers) item {
            InfoCard("Something wasn't put back", left.joinToString(". ") { Undo.plain(it) } + ". Tap to put it back.", Palette.amber) { RootTools.tidyUp(ctx) }
        }
        item {
            Box2 {
                Text("Root", fontWeight = FontWeight.Bold)
                Small(root.text, when (root) { is RootState.Ready -> Palette.green; RootState.NotAsked, RootState.Asking -> Palette.muted; else -> Palette.amber })
                Spacer(Modifier.height(8.dp))
                Button(enabled = !checking, onClick = { RootTools.check(ctx) }) { Text(if (checking) "Checking…" else if (check == null) "Check what this phone can do" else "Check again") }
                if (trouble != null && root is RootState.Ready) Small(trouble!!, Palette.amber)
                if (check != null) {
                    Spacer(Modifier.height(6.dp))
                    check.summary().forEach { (k, v) -> Pair2(k, v) }
                    TextButton(onClick = { details = !details }) { Text(if (details) "Hide phone details" else "Show phone details") }
                    if (details) {
                        (check.plain() - check.summary().toSet()).forEach { (k, v) -> Pair2(k, v) }
                        TextButton(onClick = {
                            val text = check.plain().joinToString("\n") { "${it.first}: ${it.second}" } + "\n" + Tool.entries.joinToString("\n") { "${it.title}: ${check.verdict(it).fit.label}" }
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share phone details"))
                        }) { Text("Share these details") }
                    }
                }
            }
        }
        items(Tool.entries, key = { it.name }) { t ->
            val v = check?.verdict(t)
            Card(onClick = { go(t) }, colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (states.getValue(t).running) Tag("Running", Palette.green) else if (v != null) Tag(v.fit.label, fitColor(v.fit))
                    }
                    Small(t.about().first, Palette.text)
                    if (v != null) Small(v.why)
                }
            }
        }
        item { SectionTitle("What root can't add") }
        items(PhoneCheck.impossible(Build.VERSION.SDK_INT)) { (what, why) -> Box2 { Text(what, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Small(why) } }
    }
}

// -------------------------------------------------------------------- one tool

@Composable
private fun ToolPage(t: Tool, devices: List<Device>, open: (String) -> Unit) {
    val states by RootTools.states.collectAsState()
    val s = states.getValue(t)
    val tick by RootTools.tick.collectAsState()
    val (what, changes) = t.about()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Box2 {
                Small(what, Palette.text)
                Small(changes, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Controls(t, s)
                if (s.running && s.note != null) { Small(s.note, Palette.green, Modifier.padding(top = 6.dp)) }
                if (s.problem != null) Small(s.problem, Palette.amber, Modifier.padding(top = 6.dp))
            }
        }
        when (t) {
            Tool.SCAN -> item { ScanFindings(s, devices) }
            Tool.BLUETOOTH -> bluetooth(tick)
            Tool.PAIRS -> pairs()
            Tool.LISTEN -> air(tick, s, open)
            Tool.TRAFFIC -> traffic(tick)
            Tool.LINK -> item { LinkFindings() }
            Tool.USB -> usb(s)
        }
    }
}

@Composable
private fun Choice(label: String, options: List<Pair<String, String>>, picked: String, enabled: Boolean, pick: (String) -> Unit) {
    Small(label)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (id, text) -> FilterChip(selected = picked == id, enabled = enabled, onClick = { pick(id) }, label = { Text(text) }) }
    }
}

@Composable
private fun OnOff(title: String, about: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
    Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Small(about) }
    Switch(checked = on, enabled = enabled, onCheckedChange = change)
}

@Composable
private fun Controls(t: Tool, s: ToolState) {
    val ctx = LocalContext.current
    val free = !s.running
    var every by rememberSaveable { mutableStateOf("10") }
    var background by rememberSaveable { mutableStateOf(false) }
    val facts by RootTools.facts.collectAsState()
    val extra = remember(facts) { facts?.let { PhoneCheck(it).extraRadios }.orEmpty() }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val radio = chosen ?: if (extra.isNotEmpty()) "extra" else "inside"
    // One channel first with the phone's own chip: changing channels is what trips kernels that aren't made for this.
    var planned by rememberSaveable { mutableStateOf<String?>(null) }
    val plan = planned ?: if (radio == "inside" && facts?.let { PhoneCheck(it).verdict(Tool.LISTEN).fit } != Fit.YES) "six" else "low"
    val single = plan in listOf("one", "six", "eleven")
    var stay by rememberSaveable { mutableStateOf("4") }
    var mobile by rememberSaveable { mutableStateOf("wifi") }
    var keep by rememberSaveable { mutableStateOf(false) }
    var ask by rememberSaveable { mutableStateOf(false) }

    when (t) {
        Tool.SCAN -> {
            Choice("Scan every", listOf("5" to "5 s", "10" to "10 s", "20" to "20 s", "60" to "1 min"), every, free) { every = it }
            OnOff("Keep going in the background", "Scans on with the screen off or another app open, until you stop it from the notification.", background, free) { background = it }
        }
        Tool.LISTEN -> {
            Choice("Listen with", listOf("inside" to "The phone's own chip", "extra" to "A radio that can do both"), radio, free) { chosen = it }
            Small(if (radio == "inside") "Wi-Fi is off while this runs, then comes back." else "Your normal Wi-Fi stays on. On most phones this is a USB adapter.")
            Choice("Channels", listOf("low" to "2.4 GHz", "high" to "5 GHz", "all" to "Both", "one" to "Only 1", "six" to "Only 6", "eleven" to "Only 11"), plan, free) { planned = it }
            if (single) { if (radio == "inside") Small("Start with one channel. If that works, try them all.") }
            else Choice("Time on each channel", listOf("3" to "3 s", "4" to "4 s", "8" to "8 s"), stay, free) { stay = it }
        }
        Tool.TRAFFIC -> {
            Choice("Listen on", listOf("wifi" to "Wi-Fi", "mobile" to "Mobile data"), mobile, free) { mobile = it }
            OnOff("Also record a file", "For Wireshark. It holds everything your phone sends and gets, some of it readable.", keep, free) { keep = it }
        }
        else -> {}
    }

    val start = {
        when (t) {
            Tool.SCAN -> RootTools.startScan(ctx, every.toInt(), background)
            Tool.BLUETOOTH -> RootTools.startBluetooth(ctx)
            Tool.PAIRS -> RootTools.loadPairs(ctx)
            Tool.LISTEN -> RootTools.startListening(ctx, radio == "inside", stay.toInt(), plan)
            Tool.TRAFFIC -> RootTools.startTraffic(ctx, mobile == "mobile", keep)
            Tool.LINK -> RootTools.startLink(ctx)
            Tool.USB -> RootTools.startUsb(ctx)
        }
    }
    // Without the notification there'd be no way to stop a tool from another app. The tool still runs if this is refused.
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start() }
    val begin = {
        val lasting = t == Tool.SCAN || t == Tool.BLUETOOTH || t == Tool.LISTEN || t == Tool.TRAFFIC
        if (lasting && Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        else start()
    }
    if (free) Button(onClick = { if (t == Tool.LISTEN && radio == "inside" || t == Tool.BLUETOOTH) ask = true else begin() }) { Text(if (t == Tool.PAIRS) "Read the list" else "Start") }
    else if (t != Tool.PAIRS) Button(enabled = !s.stopping, onClick = { RootTools.stop(t) }) { Text(if (s.stopping) "Stopping…" else "Stop") }

    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(if (t == Tool.LISTEN) "Switch the Wi-Fi chip to listening?" else "Restart Bluetooth?") },
        text = {
            Text(
                if (t == Tool.LISTEN) "Wi-Fi turns off until you stop. If your kernel isn't made for this, the phone may freeze and restart by itself. Nothing is lost, but save what you're doing first."
                else "Anything connected by Bluetooth drops for a few seconds now, and again when you stop.",
            )
        },
        confirmButton = { TextButton(onClick = { ask = false; begin() }) { Text("Start") } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
    )
}

@Composable
private fun SaveButton(label: String, name: String, file: () -> File?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { to ->
        if (to != null) scope.launch { said = copyOut(ctx, file(), to) }
    }
    OutlinedButton(onClick = { pick.launch(name) }) { Text(label) }
    said?.let { Small(it) }
}

private suspend fun copyOut(ctx: Context, from: File?, to: Uri): String = withContext(Dispatchers.IO) {
    try {
        ctx.contentResolver.openOutputStream(to)!!.use { o -> from!!.inputStream().use { it.copyTo(o) } }
        "Saved."
    } catch (_: Exception) { "Couldn't save the file." }
}

// -------------------------------------------------------------------- findings

@Composable
private fun ScanFindings(s: ToolState, devices: List<Device>) {
    val scans by RootTools.scans.collectAsState()
    if (!s.running && scans == 0) return
    Box2 {
        Pair2("Scans asked for", "$scans")
        Pair2("Access points heard now", "${devices.count { it.source == com.signalradar.app.scan.Source.WIFI && !it.isStale }}")
        Small("Go back to the radar to see them. Newer readings make the distances settle faster.")
    }
}

private val clock = SimpleDateFormat("h:mm:ss a", Locale.US)

private fun LazyListScope.bluetooth(tick: Long) {
    item {
        val b = RootTools.bluetooth
        val story = b.story ?: return@item
        val (counts, linked) = remember(tick, b) { b.read { Triple(story.packets, story.broadcasts, story.broadcasters.size) to story.connected } }
        Box2 {
            Pair2("Messages", "%,d".format(counts.first))
            Pair2("Broadcasts heard", "%,d from %,d ".format(counts.second, counts.third) + if (counts.third == 1) "device" else "devices")
            Pair2("Connected now", linked.size.toString())
            if (counts.first > 0) {
                SaveButton("Save for Wireshark", "signal-radar-bluetooth.log") { b.file }
                Small("Pairing keys are blanked in the file. It still holds what your gadgets sent, such as typing on a Bluetooth keyboard.")
            }
        }
    }
    item {
        var kind by rememberSaveable { mutableStateOf<String?>(null) }
        var find by rememberSaveable { mutableStateOf("") }
        val b = RootTools.bluetooth
        val lines = remember(tick, b, kind, find) {
            b.read { lines.asReversed().asSequence().filter { l -> (kind == null || l.kind.name == kind) && (find.isBlank() || listOf(l.who, l.text, l.value).any { it?.contains(find.trim(), true) == true }) }.take(200).toList() }
        }
        Column {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("All") })
                BtKind.entries.forEach { k -> FilterChip(selected = kind == k.name, onClick = { kind = k.name }, label = { Text(k.label) }) }
            }
            OutlinedTextField(find, { find = it }, placeholder = { Text("Search by device, item or value") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
            if (lines.isEmpty()) Small("Nothing yet. Use a Bluetooth gadget or its app.", modifier = Modifier.padding(16.dp, 8.dp))
            lines.forEach { BtRow(it) }
        }
    }
}

@Composable
internal fun BtRow(l: BtLine) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)) {
    Row {
        Text(l.who ?: "Your phone", fontSize = 12.sp, color = if (l.sent) Palette.classic else Palette.ble, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(clock.format(Date(l.timeMs)), fontSize = 11.sp, color = Palette.muted)
    }
    Text(l.text, fontSize = 14.sp, color = if (l.kind == BtKind.PROBLEM) Palette.amber else Palette.text)
    l.value?.let { Text(it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.green) }
    l.more?.let { Small(it) }
}

private fun LazyListScope.pairs() {
    item {
        val list by RootTools.pairs.collectAsState()
        Column {
            list?.let { l ->
                val weak = l.count { it.paired && (it.facts["MaxSessionKeySize"]?.toIntOrNull() ?: 16) in 1..15 }
                Box2 {
                    Pair2("Paired", "${l.count { it.paired }}"); Pair2("Met before", "${l.count { !it.paired }}")
                    if (weak > 0) Small("$weak paired ${if (weak == 1) "device uses" else "devices use"} weak encryption.", Palette.amber)
                }
                l.forEach { PairRow(it) }
            }
        }
    }
}

@Composable
private fun PairRow(p: PairedInfo) {
    var shown by rememberSaveable(p.address) { mutableStateOf(false) }
    Box2 {
        Row(Modifier.fillMaxWidth().clickable { shown = !shown }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(p.name, fontWeight = FontWeight.SemiBold); Small(p.address) }
            Tag(if (p.paired) "Paired" else "Met", if (p.paired) Palette.green else Palette.muted)
        }
        if (shown) p.plain().forEach { (k, v) -> Pair2(k, v) }
    }
}

private fun LazyListScope.air(tick: Long, s: ToolState, open: (String) -> Unit) = item {
    val map = RootTools.air
    val channel by RootTools.channel.collectAsState()
    var by by rememberSaveable { mutableStateOf("nets") }
    val now = System.currentTimeMillis()
    val flood = remember(tick, map) { map.kickFlood(now) }
    val netRows = remember(tick, map) { map.read { nets.values.sortedByDescending { it.rssi ?: -200f }.map { NetRow(it.id, it.name, it.channel, it.rssi?.toInt(), it.users.size, it.last, it.locked) } } }
    val userRows = remember(tick, map) { map.read { users.values.sortedByDescending { it.rssi ?: -200f }.map { u -> UserRow(u.id, u.net?.let { nets[it]?.name ?: it }, u.rssi?.toInt(), u.asks.toList(), u.last) } } }
    if (!s.running && map.heard == 0L) return@item
    Column {
        if (flood != null) InfoCard("Something is forcing gadgets off Wi-Fi",
            "${flood.second} disconnect messages in 10 seconds on ${netRows.firstOrNull { it.id == flood.first }?.name ?: flood.first}. That can be a faulty router, or someone knocking cameras offline.", Palette.red)
        Box2 {
            Pair2("Frames heard", "%,d".format(map.heard))
            channel?.let { c -> Pair2("Channel now", c.toIntOrNull()?.let { "${AirFrames.channelOf(it)} ($it MHz)" } ?: "Can't be changed by this kernel, so only one is heard") }
            Small("They're on the radar and in Devices too, marked Listening.")
            if (!s.running) TextButton(onClick = { RootTools.clearAir() }) { Text("Clear") }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = by == "nets", onClick = { by = "nets" }, label = { Text("Access points (${netRows.size})") })
            FilterChip(selected = by == "users", onClick = { by = "users" }, label = { Text("Gadgets (${userRows.size})") })
        }
        if (by == "nets") netRows.take(150).forEach { n ->
            AirRow(n.name ?: "Hidden network", listOfNotNull(vendor(n.id), n.channel?.let { "channel $it" }, "${n.users} using it", if (n.locked == false) "open" else null).joinToString(" · "), n.rssi, ageText(now - n.last)) { open("M:${n.id}") }
        } else userRows.take(150).forEach { u ->
            AirRow(vendor(u.id)?.let { "$it gadget" } ?: "Gadget with a private address", listOfNotNull(u.net?.let { "on $it" }, u.asks.takeIf { it.isNotEmpty() }?.let { "looking for " + it.joinToString(", ") }).joinToString(" · ").ifEmpty { "not on a network" }, u.rssi, ageText(now - u.last)) { open("M:${u.id}") }
        }
    }
}

private class NetRow(val id: String, val name: String?, val channel: Int?, val rssi: Int?, val users: Int, val last: Long, val locked: Boolean?)
private class UserRow(val id: String, val net: String?, val rssi: Int?, val asks: List<String>, val last: Long)
private fun vendor(id: String) = if (Vendors.isLocallyAdministered(id)) null else Vendors.ouiVendor(id)?.let { shortVendor(it) }

@Composable
private fun AirRow(title: String, about: String, rssi: Int?, age: String, onClick: (() -> Unit)?) =
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); Small(about) }
        Column(horizontalAlignment = Alignment.End) { rssi?.let { Text("$it dBm", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.pineapple) }; Small(age) }
    }

private fun size(n: Long) = when { n < 1000 -> "$n B"; n < 1_000_000 -> "%.0f KB".format(n / 1e3); n < 1_000_000_000 -> "%.1f MB".format(n / 1e6); else -> "%.1f GB".format(n / 1e9) }

private fun LazyListScope.traffic(tick: Long) = item {
    val t = RootTools.traffic
    if (t.packets == 0L) return@item
    val ctx = LocalContext.current
    var by by rememberSaveable { mutableStateOf("talk") }
    val now = System.currentTimeMillis()
    val talks = remember(tick, t) { t.read { talks.values.sortedByDescending { it.sent + it.got }.take(150).map { TalkRow(it.name ?: it.address, it.sent, it.got, it.apps.toList(), it.protectedLink) } } }
    val near = remember(tick, t) { t.read { neighbours.values.sortedByDescending { it.last }.take(150).map { NearRow(it.mac, it.address, it.names.toList(), it.offers.toList(), it.last) } } }
    val asked = remember(tick, t) { t.read { lookups.entries.reversed().take(150).map { it.key to it.value } } }
    Column {
        Box2 {
            Pair2("Seen", "%,d packets, %s".format(t.packets, size(t.bytes)))
            val open = talks.count { !it.safe }
            if (open > 0) Small("$open of these ${if (open == 1) "connections isn't" else "connections aren't"} encrypted.", Palette.amber)
            if (RootTools.trafficFile != null && !RootTools.running(Tool.TRAFFIC)) SaveButton("Save for Wireshark", "signal-radar-traffic.pcap") { RootTools.trafficFile }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("talk" to "Servers (${talks.size})", "near" to "On this network (${near.size})", "asked" to "Names looked up (${asked.size})").forEach { (id, l) -> FilterChip(selected = by == id, onClick = { by = id }, label = { Text(l) }) }
        }
        when (by) {
            "talk" -> talks.forEach { r ->
                AirRow(r.name, listOfNotNull(r.apps.mapNotNull { appName(ctx, it) }.distinct().joinToString(", ").ifEmpty { null }, "sent ${size(r.sent)}, got ${size(r.got)}", if (r.safe) null else "not encrypted").joinToString(" · "), null, "", null)
            }
            "near" -> near.forEach { r ->
                AirRow(r.names.firstOrNull() ?: vendor(r.mac)?.let { "$it gadget" } ?: r.address ?: r.mac, listOfNotNull(r.address, vendor(r.mac), r.offers.joinToString(", ").ifEmpty { null }).joinToString(" · "), null, ageText(now - r.last), null)
            }
            else -> asked.forEach { (n, at) -> AirRow(n, "", null, ageText(now - at), null) }
        }
    }
}

private class TalkRow(val name: String, val sent: Long, val got: Long, val apps: List<Int>, val safe: Boolean)
private class NearRow(val mac: String, val address: String?, val names: List<String>, val offers: List<String>, val last: Long)

private val appNames = HashMap<Int, String?>()
private fun appName(ctx: Context, uid: Int): String? = appNames.getOrPut(uid) {
    if (uid < 10000) return@getOrPut "Android"
    val pm = ctx.packageManager
    pm.getPackagesForUid(uid)?.firstOrNull()?.let { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) }
}

@Composable
private fun LinkFindings() {
    val l by RootTools.link.collectAsState()
    val signals by RootTools.signals.collectAsState()
    if (l.own.isEmpty() && l.air.isEmpty()) return
    Column {
        if (l.own.isNotEmpty()) Box2 {
            Text("Your connection", fontWeight = FontWeight.Bold)
            l.own["signal"]?.let { Pair2("Signal", "$it dBm") }
            l.own["antennas"]?.let { Pair2("At each antenna", it.split(',').joinToString(" and ") + " dBm") }
            l.own["rate down"]?.let { Pair2("Speed down", "$it Mbit/s") }
            l.own["rate up"]?.let { Pair2("Speed up", "$it Mbit/s") }
            val sent = l.own["sent"]?.toLongOrNull() ?: 0; val again = l.own["retries"]?.toLongOrNull()
            if (again != null && sent > 0) Pair2("Sent again", if (again <= sent) "%.1f%% of packets".format(again * 100.0 / sent) else "%.1f times per packet".format(again.toDouble() / sent))
            l.own["failed"]?.let { Pair2("Given up on", it) }
            l.own["lost beacons"]?.let { Pair2("Beacons missed", it) }
            if (signals.size > 1) SignalLine(signals)
        }
        if (l.air.isNotEmpty()) {
            SectionTitle("How busy each channel is")
            l.air.sortedBy { it[0].toIntOrNull() ?: 0 }.forEach { a ->
                val f = a[0].toIntOrNull() ?: return@forEach
                val busy = a[3].toIntOrNull()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Channel ${AirFrames.channelOf(f)}" + if (a[2] == "1") " (yours)" else "", fontSize = 13.sp, modifier = Modifier.width(130.dp))
                    LinearProgressIndicator(progress = { (busy ?: 0) / 100f }, modifier = Modifier.weight(1f), color = if ((busy ?: 0) > 60) Palette.amber else Palette.green)
                    Text((busy?.let { "$it%" } ?: "—") + (a[1].toIntOrNull()?.let { "  noise $it" } ?: ""), fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun SignalLine(v: List<Int>) = Canvas(Modifier.fillMaxWidth().height(56.dp).padding(top = 8.dp)) {
    val lo = v.min() - 3f; val hi = v.max() + 3f
    val pts = v.mapIndexed { i, y -> Offset(size.width * i / (v.size - 1), size.height * (hi - y) / (hi - lo)) }
    for (i in 1 until pts.size) drawLine(Palette.green, pts[i - 1], pts[i], strokeWidth = 4f)
}

private fun LazyListScope.usb(s: ToolState) = item {
    val list by RootTools.usb.collectAsState()
    if (s.running) Column {
        if (list.isEmpty()) Small("Nothing plugged in. Connect it with a USB-C (OTG) adapter.", modifier = Modifier.padding(16.dp, 8.dp))
        list.forEach { u ->
            Box2 {
                Text(u.title, fontWeight = FontWeight.SemiBold)
                Small(listOf(u.maker, u.name).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { "No name" } + "  ·  ${u.vendor}:${u.product}")
                Small(u.verdict(), Palette.text, Modifier.padding(top = 4.dp))
            }
        }
    }
}
