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
                var services by remember { mutableStateOf(emptyMap<Int,String>()) }
                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) { Vendors.load(ctx.applicationContext) }
                    services = Vendors.services()
                }
                TextButton(onClick = { open = false }) { Text("Close") }
                Text("GATT reference", color = Palette.green)
                Text("${services.size} service IDs · ${GattCatalog.characteristics.size} common characteristics")
                Text("Services describe functions. They cannot prove a brand or model.", color = Palette.muted)
                OutlinedTextField(query, { query = it }, label = { Text("Name or UUID") }, singleLine = true)
                val rows = remember(services, query) {
                    (services + GattCatalog.characteristics).toSortedMap().filter { (id, name) ->
                        name.contains(query.trim(), true) || GattCatalog.number(query) == id ||
                            "0x%04X".format(id).contains(query.trim(), true)
                    }.toList()
                }
                if (rows.isEmpty()) Text("No matching UUID in this reference.")
                LazyColumn(Modifier.weight(1f)) {
                    items(rows, key = { it.first }) { (id, name) ->
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(name)
                            Text("0x%04X · %s".format(id, if (id in services) "Service" else "Characteristic"), color = Palette.ble)
                        }
                    }
                }
            }
        }
    }
}
