package com.signalradar.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.signalradar.app.data.*
import com.signalradar.app.net.Prefs
import com.signalradar.app.scan.*
import kotlinx.coroutines.*

@Composable
fun SummaryBar(groups: Map<String,List<Device>>, segment: String?, open: () -> Unit, select: (String) -> Unit) {
    val profile by ScanEngine.profile.collectAsState()
    val known = groups["Trusted"].orEmpty().size
    val review = groups["Review"].orEmpty().size
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = Palette.surface2)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1.25f).clickable(onClick = open).padding(vertical = 6.dp)) {
                Text(profile, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, color = Palette.text)
                Text("History ›", color = Palette.green, fontSize = 12.sp)
            }
            listOf(Triple("Trusted", known, Palette.green), Triple("Other", groups["Other"].orEmpty().size, Palette.ble),
                Triple("Review", review, Palette.amber)).forEach { (label, number, tint) ->
                Column(Modifier.weight(1f)
                    .background(if (segment == label) tint.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent,
                        androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .clickable { select(label) }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(number.toString(), color = tint, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(label, fontSize = 11.sp, color = Palette.muted)
                }
            }
        }
        Text(if (segment == null) "Live Bluetooth and Wi-Fi · Tap a count to filter" else "Showing $segment · Tap again to clear",
            color = Palette.muted, fontSize = 11.sp, modifier = Modifier.padding(start = 14.dp, bottom = 8.dp))
    }
}

@Composable
fun NameEditor(d: Device, vm: JournalModel) {
    val profile by vm.profile.collectAsState()
    val pair by vm.names.collectAsState()
    if (pair.first != profile) return
    val existing = pair.second[d.key].orEmpty()
    var editing by remember(d.key, profile) { mutableStateOf(false) }
    var value by remember(existing, d.key, profile) { mutableStateOf(existing) }
    val busy by vm.busy.collectAsState()
    TextButton(onClick = { value = existing; editing = true }) {
        Text(if (existing.isEmpty()) "Name this device in $profile" else "Edit $profile name")
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Name in $profile") },
        text = { OutlinedTextField(value, { value = it.take(48) }, singleLine = true,
            label = { Text("Clear to use original name") }) },
        confirmButton = { TextButton(enabled = !busy, onClick = { vm.rename(profile, d.key, value); editing = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

@Composable
fun HistoryScreen(vm: JournalModel, devices: List<Device>) {
    val profile by vm.profile.collectAsState()
    val visits by vm.visits.collectAsState()
    val names by vm.names.collectAsState()
    val busy by vm.busy.collectAsState()
    val trust by ScanEngine.trusted.collectAsState()
    val saved = visits.second.takeIf { visits.first == profile }.orEmpty()
    var add by remember { mutableStateOf(false) }
    var newProfile by remember { mutableStateOf("") }
    var deleteProfile by remember(profile) { mutableStateOf(false) }
    var title by rememberSaveable(profile) { mutableStateOf("") }
    var selected by rememberSaveable(profile) { mutableLongStateOf(0L) }
    var baseline by rememberSaveable(profile) { mutableLongStateOf(0L) }
    var confirm by remember(profile) { mutableStateOf<Long?>(null) }
    val current = saved.find { it.id == selected } ?: saved.firstOrNull()
    val older = saved.filter { current != null && it.id < current.id }
    val previous = older.find { it.id == baseline }
    var report by remember(current, previous) { mutableStateOf<Report?>(null) }
    val message by vm.message.collectAsState()
    LaunchedEffect(current, previous) {
        if (current != null) try {
            report = Report(current, previous, vm.compare(previous, current))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            vm.message.value = "Could not read this scan."
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Scan history", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Prefs.profiles.forEach { p ->
                    FilterChip(profile == p, { ScanEngine.switchProfile(p) }, label = { Text(p) }, enabled = !busy)
                }
                TextButton(enabled = !busy, onClick = { add = true; newProfile = "" }) { Text("+ Profile") }
            }
            if (profile !in Prefs.builtIn) TextButton(enabled = !busy, onClick = { deleteProfile = true }) {
                Text("Delete custom profile", color = Palette.red)
            }
            Text("Names, trusted IDs and scans are separate for each profile. Only Save scan records fresh Bluetooth and Wi-Fi readings. Saved scans expire after 30 days.", color = Palette.muted, fontSize = 13.sp)
            OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Optional scan name") }, singleLine = true)
            Button(enabled = !busy && names.first == profile && devices.any { it.liveRadio() }, onClick = {
                vm.save(profile, title, devices, names.second, trust)
                title = ""; selected = 0; baseline = 0
            }, modifier = Modifier.fillMaxWidth()) { Text("Save scan") }
            message?.let { Text(it, color = Palette.amber) }
            if (saved.isEmpty()) Text("No saved scans in $profile yet.")
        }
        if (current != null) {
            item {
                ScanPicker("View scan", saved, current) { selected = it; baseline = 0 }
                if (older.isNotEmpty()) ScanPicker("Compare with", older, previous, true) { baseline = it }
                val ready = report
                if (ready != null) {
                    val counts = ready.rows.groupingBy { it.status }.eachCount()
                    Text(counts.entries.joinToString("    ") { "${it.value} ${it.key}" }, color = Palette.green, fontWeight = FontWeight.Bold)
                    Text("IDs can rotate. Missing means unseen. Exports include your labels and scan titles.", fontSize = 12.sp, color = Palette.muted)
                    ExportButtons(ready, vm)
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { confirm = current.id }) { Text("Delete scan") }
                    TextButton(onClick = { confirm = 0L }) { Text("Clear $profile history", color = Palette.red) }
                }
            }
            items(report?.rows.orEmpty(), key = { it.row.deviceId }) { change ->
                val r = change.row
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Palette.surface)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(change.status + "   ·   " + r.label, fontWeight = FontWeight.Bold,
                            color = when (change.status) { "New" -> Palette.ble; "Missing" -> Palette.amber; else -> Palette.text })
                        Text(listOfNotNull(r.source, r.deviceId.take(8), r.signal?.let { "$it dBm" },
                            change.delta?.let { "Δ $it dB" }, if (r.trusted) "Trusted" else null).joinToString("  ·  "), fontSize = 13.sp)
                        Text(r.assessment + "   ·   " + stamp(r.seen), color = Palette.muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (add) {
        val name = newProfile.trim()
        val valid = name.isNotEmpty() && Prefs.profiles.none { it.equals(name, true) }
        AlertDialog(onDismissRequest = { add = false }, title = { Text("Add profile") },
            text = { OutlinedTextField(newProfile, { newProfile = it.take(24) }, singleLine = true,
                label = { Text("Unique name") }, isError = name.isNotEmpty() && !valid) },
            confirmButton = { TextButton(enabled = valid && !busy, onClick = { vm.addProfile(name); add = false }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { add = false }) { Text("Cancel") } })
    }
    if (deleteProfile) AlertDialog(onDismissRequest = { deleteProfile = false },
        title = { Text("Delete $profile?") }, text = { Text("This removes its names, trusted IDs and saved scans permanently.") },
        confirmButton = { TextButton(enabled = !busy, onClick = { vm.deleteProfile(profile); deleteProfile = false }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleteProfile = false }) { Text("Cancel") } })
    confirm?.let { id ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (id == 0L) "Clear $profile history?" else "Delete this scan?") },
            text = { Text("This cannot be undone. Exported files are kept.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                if (id == 0L) vm.clear(profile) else vm.remove(id)
                confirm = null
            }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

@Composable
private fun ScanPicker(label: String, options: List<Visit>, chosen: Visit?, allowNone: Boolean = false, select: (Long) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    fun describe(v: Visit) = v.title + " · " + stamp(v.saved) + " (#" + v.id + ")"
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text(label + "   " + (chosen?.let { describe(it) } ?: "None") + " ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            if (allowNone) DropdownMenuItem(text = { Text("None") }, onClick = { select(0L); expanded = false })
            options.forEach { v -> DropdownMenuItem(text = { Text(describe(v)) }, onClick = { select(v.id); expanded = false }) }
        }
    }
}

@Composable
private fun ExportButtons(report: Report, vm: JournalModel) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Report?>(null) }
    fun write(uri: android.net.Uri?, pdf: Boolean) {
        val snapshot = pending
        pending = null
        if (uri == null) return
        if (snapshot == null) { vm.message.value = "Export interrupted. Select the scan again."; return }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { out ->
                        if (pdf) snapshot.pdf(out) else snapshot.csv(out)
                    }
                }
                vm.message.value = "Report saved."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                vm.message.value = "Export failed. Check storage or choose another location."
            }
        }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { write(it, true) }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { write(it, false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { pending = report; pdf.launch("SignalRadar-${report.visit.id}.pdf") }) { Text("Save PDF") }
        OutlinedButton(onClick = { pending = report; csv.launch("SignalRadar-${report.visit.id}.csv") }) { Text("Save CSV") }
    }
}
