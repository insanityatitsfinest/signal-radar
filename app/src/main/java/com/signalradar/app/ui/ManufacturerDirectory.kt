package com.signalradar.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.signalradar.app.scan.Vendors
import com.signalradar.app.data.csvCell
import kotlinx.coroutines.*

internal fun filterDirectory(rows: List<Vendors.Entry>, text: String, tab: Int): List<Vendors.Entry> {
    val q = text.trim()
    val id = q.uppercase().removePrefix("0X").replace(":", "").replace("-", "")
    return rows.filter { (tab == 0 || it.bluetooth == (tab == 1)) &&
        (q.isEmpty() || it.name.contains(q, true) || (id.isNotEmpty() && it.code.startsWith(id))) }
}

@Composable
fun ManufacturerDirectory() {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(horizontal = 14.dp)) { Text("Manufacturer directory") }
    if (open) Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Palette.bg, contentColor = Palette.text) {
            Directory { open = false }
        }
    }
}

@Composable
private fun Directory(close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var records by remember { mutableStateOf<List<Vendors.Entry>?>(null) }
    var matches by remember { mutableStateOf<List<Vendors.Entry>?>(null) }
    var message by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { records = withContext(Dispatchers.IO) { Vendors.directory(ctx.applicationContext) } }
    LaunchedEffect(records, query, tab) {
        val rows = records ?: return@LaunchedEffect
        matches = null
        val search = query
        val filter = tab
        matches = withContext(Dispatchers.Default) { filterDirectory(rows, search, filter) }
        list.scrollToItem(0)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch {
            try {
                message = "Saving…"
                val count = withContext(Dispatchers.IO) {
                    val rows = records ?: Vendors.directory(ctx.applicationContext)
                    requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
                        out.appendLine("Organization,Registry,Identifier")
                        rows.forEach { out.appendLine(csvCell(it.name) + "," + it.source + "," + it.displayId) }
                    }
                    rows.size
                }
                message = "Saved $count assignments."
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { message = "Could not save CSV. Choose another location." }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = close) { Text("Close") }
            TextButton(enabled = records != null && message != "Saving…", onClick = { export.launch("SignalRadar-Manufacturers.csv") }) { Text("Export all CSV") }
        }
        Text("Manufacturer directory", fontSize = 21.sp, color = Palette.green)
        Text("IEEE prefixes cover Wi-Fi and other hardware. An organization can have many IDs. Registrations do not prove a device’s brand.", fontSize = 12.sp, color = Palette.muted)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Company, 0x004C or AA:BB:CC") })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "Bluetooth", "Wi-Fi / MAC").forEachIndexed { i, name ->
                FilterChip(tab == i, { tab = i }, label = { Text(name) })
            }
        }
        Text(matches?.let { "${it.size} of ${records?.size} assignments" } ?: "Loading…", color = Palette.ble)
        if (message.isNotEmpty()) Text(message)
        LazyColumn(Modifier.weight(1f), state = list) {
            items(matches.orEmpty(), key = { it.code }) { row ->
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(row.name)
                    Text(row.source + "   ·   " + row.displayId, color = Palette.muted, fontSize = 13.sp)
                }
            }
        }
    }
}
