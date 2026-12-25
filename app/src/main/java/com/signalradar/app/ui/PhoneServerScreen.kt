package com.signalradar.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.signalradar.app.gatt.*
import com.signalradar.app.scan.*

@Composable
fun PhoneServerScreen(onBack: () -> Unit) {
    val model: PhoneServer = androidx.lifecycle.viewmodel.compose.viewModel()
    val s by model.server.collectAsState()
    val log by model.log.collectAsState()
    val ctx = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) model.background(true)
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) model.background(false)
        }
        owner.lifecycle.addObserver(watcher)
        onDispose { owner.lifecycle.removeObserver(watcher) }
    }
    var picked by rememberSaveable { mutableStateOf(listOf("Battery")) }
    var showName by rememberSaveable { mutableStateOf(false) }
    var custom by remember { mutableStateOf<Role?>(null) }
    var making by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Offer?>(null) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val leave = { model.stop(); onBack() }
    BackHandler(onBack = leave)

    fun begin() = model.start(Roles.ready.filter { it.label in picked } + listOfNotNull(custom), showName)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> denied = !ok; if (ok) begin() }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow(leave)
            Text("Phone as a Bluetooth device", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.green, modifier = Modifier.weight(1f))
            TextButton(onClick = { showLog = true }) { Text("Log (${log.size})") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(
                    if (s.on) "Other devices can find and connect to your phone now. It stops when you leave this screen."
                    else "Your phone can pretend to be a gadget, so you can test apps or practice with the explorer on a second phone. " +
                        "Anyone nearby can connect while it's on. A device that connects can see your phone's Bluetooth name.",
                    fontSize = 13.sp, color = Palette.muted,
                )
            }
            if (!s.on) {
                items(Roles.ready.size) { i ->
                    val r = Roles.ready[i]
                    Pick(r.label, r.about, r.label in picked) { picked = if (r.label in picked) picked - r.label else picked + r.label }
                }
                item {
                    val c = custom
                    if (c == null) OutlinedButton(onClick = { making = true }) { Text("Add my own service") }
                    else Pick("My own service", GattCatalog.shortCode(c.service), true) { custom = null }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Broadcast my phone's name")
                            Text("Off keeps the name out of what everyone nearby can see.", fontSize = 12.sp, color = Palette.muted)
                        }
                        Switch(checked = showName, onCheckedChange = { showName = it })
                    }
                }
                item {
                    s.problem?.let { Text(it, color = Palette.amber) }
                    if (denied) Text("Android needs the Nearby devices permission for this. You can allow it in the app's settings.", color = Palette.amber)
                    Button(enabled = !s.starting && (picked.isNotEmpty() || custom != null), onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED) begin()
                        else ask.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
                    }) { Text(if (s.starting) "Starting…" else "Start") }
                }
            } else {
                item { Button(onClick = model::stop) { Text("Stop") } }
                item {
                    Text(if (s.guests.isEmpty()) "Nobody is connected yet" else "Connected · ${s.guests.size}", fontWeight = FontWeight.Bold, color = Palette.green)
                    s.guests.forEach { (address, name) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name, Modifier.weight(1f))
                            TextButton(onClick = { model.drop(address) }) { Text("Disconnect") }
                        }
                    }
                }
                items(s.roles.size) { i -> RoleCard(s.roles[i], s.watching) { editing = it } }
            }
        }
    }
    if (making) CustomDialog({ making = false }) { custom = it; making = false }
    editing?.let { o -> ChangeDialog(o, { editing = null }) { model.change(o.uuid, it); editing = null } }
    if (showLog) LogDialog("this phone", log, ExplorerActions(clearLog = model::clearLog, logText = model::logText)) { showLog = false }
}

@Composable
private fun Pick(label: String, about: String, on: Boolean, change: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = change), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = on, onCheckedChange = { change() })
        Column { Text(label, fontWeight = FontWeight.SemiBold); Text(about, fontSize = 12.sp, color = Palette.muted) }
    }

@Composable
internal fun RoleCard(r: Role, watching: Map<String, Set<String>>, edit: (Offer) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(r.label, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Code(r.service)
            r.items.forEach { o ->
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Palette.surface2)
                Text(o.name, fontWeight = FontWeight.SemiBold)
                Text(GattValues.decode(o.uuid, o.bytes)?.takeIf { o.bytes.isNotEmpty() } ?: GattValues.text(o.bytes) ?: if (o.bytes.isEmpty()) "Nothing yet" else GattValues.hex(o.bytes), color = Palette.ble, fontSize = 16.sp)
                Text("Others can: " + listOfNotNull("read it".takeIf { o.readable }, "change it".takeIf { o.writable }, "get live updates".takeIf { o.live }).joinToString(", "), fontSize = 12.sp, color = Palette.muted)
                val n = watching[o.uuid].orEmpty().size
                if (n > 0) Text("$n getting live updates", fontSize = 12.sp, color = Palette.green)
                Code(o.uuid)
                OutlinedButton(onClick = { edit(o) }) { Text("Change the value") }
            }
        }
    }
}

@Composable
private fun ChangeDialog(o: Offer, close: () -> Unit, save: (ByteArray) -> Unit) {
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    AlertDialog(
        onDismissRequest = close, title = { Text(o.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueEditor { bytes = it }
                bytes?.let { b -> GattValues.decode(o.uuid, b)?.let { Text("Others will read: $it", color = Palette.ble) } }
            }
        },
        confirmButton = { TextButton(enabled = bytes != null, onClick = { save(bytes!!) }) { Text("Use it") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun CustomDialog(close: () -> Unit, save: (Role) -> Unit) {
    var service by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var read by remember { mutableStateOf(true) }
    var write by remember { mutableStateOf(true) }
    var live by remember { mutableStateOf(true) }
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    var problem by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, title = { Text("My own service") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(service, { service = it }, singleLine = true, label = { Text("Service code (blank makes one)") })
                OutlinedTextField(item, { item = it }, singleLine = true, label = { Text("Item code (blank makes one)") })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = read, onClick = { read = !read }, label = { Text("Read") })
                    FilterChip(selected = write, onClick = { write = !write }, label = { Text("Change") })
                    FilterChip(selected = live, onClick = { live = !live }, label = { Text("Live updates") })
                }
                Text("Starting value", fontSize = 12.sp, color = Palette.muted)
                ValueEditor { bytes = it }
                if (problem.isNotEmpty()) Text(problem, color = Palette.amber)
            }
        },
        confirmButton = { TextButton(onClick = {
            try { save(Roles.custom(service, item, read, write, live, bytes ?: ByteArray(0))) } catch (e: IllegalArgumentException) { problem = e.message.orEmpty() }
        }) { Text("Add") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
