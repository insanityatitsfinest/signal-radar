package com.signalradar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.signalradar.app.scan.*
import kotlinx.coroutines.*

@Composable
fun GattDirectory() {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(horizontal = 14.dp)) { Text("GATT reference") }
    if (!open) return
    val ctx = LocalContext.current
    Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Palette.bg, contentColor = Palette.text) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(16.dp)) {
                var query by remember { mutableStateOf("") }
                var rows by remember { mutableStateOf(emptyList<CodeRow>()) }
                LaunchedEffect(Unit) {
                    rows = withContext(Dispatchers.Default) { Vendors.load(ctx.applicationContext); directoryRows() }
                }
                TextButton(onClick = { open = false }) { Text("Close") }
                Text("GATT reference", color = Palette.green)
                Text("${rows.size} Bluetooth codes, explained where their meaning is public.")
                Text("Services describe functions. They cannot prove a brand or model.", color = Palette.muted)
                OutlinedTextField(query, { query = it }, label = { Text("Name or code") }, singleLine = true)
                val found = remember(rows, query) { rows.filter { it.matches(query) } }
                if (found.isEmpty() && rows.isNotEmpty()) Text("Not on any public list. It's probably a maker's private code.")
                LazyColumn(Modifier.weight(1f)) {
                    items(found) { r ->
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(r.info.name)
                            r.info.meaning?.let { Text(it, color = Palette.muted) }
                            Text(GattCatalog.shortCode(r.code) + " · " + if (r.service) "Service" else "Item", color = Palette.ble)
                        }
                    }
                }
            }
        }
    }
}

internal class CodeRow(val code: String, val info: GattInfo, val service: Boolean) {
    fun matches(query: String): Boolean {
        val q = query.trim()
        val id = GattCatalog.number(q)
        return q.isEmpty() || info.name.contains(q, true) || code.contains(q.removePrefix("0x"), true) ||
            (id != null && id == GattCatalog.number(code)) || info.meaning?.contains(q, true) == true
    }
}

internal fun directoryRows(): List<CodeRow> =
    GattCatalog.services.keys.sorted().map { "%04x".format(it).let { c -> CodeRow(c, GattCatalog.service(c), true) } } +
        GattCatalog.characteristics.keys.sorted().map { "%04x".format(it).let { c -> CodeRow(c, GattCatalog.characteristic(c), false) } } +
        GattMakers.all().map { (code, info, service) -> CodeRow(code, info, service) }
