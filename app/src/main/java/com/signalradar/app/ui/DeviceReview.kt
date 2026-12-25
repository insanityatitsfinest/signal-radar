package com.signalradar.app.ui

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source
import kotlinx.coroutines.*

internal fun localSummary(d: Device): String = when {
    d.isStale -> "This reading is old. Wait for a fresh observation before judging proximity."
    d.geoDistanceM != null -> "This is a mapped location. It does not confirm a current radio signal."
    d.rssi == null -> "There is no current signal strength to estimate proximity."
    d.distanceIsMeasured -> "The range comes from a timing measurement. It cannot establish direction alone."
    else -> "The range is estimated from signal strength. Walls and reflections can change it. " +
        if (d.bearingAtTime(System.currentTimeMillis()) == null) "Direction is unknown." else "The sweep bearing is temporary."
}

internal fun securityNote(mode: String?) = when (mode) {
    "Open" -> "No recognized encryption advertised. Verify the router settings."
    "WEP (insecure)", "WPA" -> "Legacy security advertised. Review WPA2 or WPA3 settings on your router."
    "Enhanced Open (OWE)" -> "Enhanced Open advertised. Check the network identity before connecting."
    "WPA2", "WPA3", "Enterprise (802.1X)" -> "Encryption advertised. Firmware and authentication settings remain unverified."
    else -> "Security mode unknown."
}

internal fun characteristicSummary(label: String, id: String, characteristics: List<String>): String =
    buildString {
        appendLine(label)
        appendLine(id)
        append("Characteristics · " + characteristics.size)
        for (uuid in characteristics) append("\n  • " + uuid)
    }

@SuppressLint("MissingPermission")
private suspend fun services(ctx: Context, address: String): String {
    val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return "Bluetooth unavailable."
    val peer = adapter.bondedDevices.firstOrNull { it.address.equals(address, true) }
        ?: return "No matching paired device. Pair your accessory in Android settings first. Rotating addresses may not match."
    val reply = CompletableDeferred<String>()
    val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (reply.isCompleted) return
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
                reply.complete("Connection ended (status $status).")
            else if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (!runCatching { gatt.discoverServices() }.getOrDefault(false))
                    reply.complete("Service discovery unavailable.")
            }
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { reply.complete("Discovery failed ($status)."); return }
            reply.complete(runCatching {
                val ids = gatt.services
                if (ids.isEmpty()) "No services reported." else ids.joinToString("\n\n") { service ->
                    val id = service.uuid.toString()
                    val label = when (id) {
                        "0000180f-0000-1000-8000-00805f9b34fb" -> "Battery Service"
                        "0000180a-0000-1000-8000-00805f9b34fb" -> "Device Information"
                        "00001800-0000-1000-8000-00805f9b34fb" -> "Generic Access"
                        "00001801-0000-1000-8000-00805f9b34fb" -> "Generic Attribute"
                        else -> "Service"
                    }
                    characteristicSummary(label, id, service.characteristics.map { it.uuid.toString() })
                }
            }.getOrDefault("Services unavailable."))
        }
    }
    val connection = peer.connectGatt(ctx.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        ?: return "Could not start a connection."
    return try { withTimeout(15000L) { reply.await() } }
    finally {
        reply.cancel()
        runCatching { connection.disconnect() }
        runCatching { connection.close() }
    }
}

internal fun advertisedServices(d: Device): List<String> =
    d.details.filter { it.first == "Services" }.flatMap { it.second.lines() }
        .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

@Composable
fun DeviceReview(d: Device, foreground: Boolean) {
    val ctx = LocalContext.current
    if (d.source != Source.WIFI && d.source != Source.BLE) return
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Security overview", color = Palette.green)
        if (d.source == Source.WIFI) {
            val mode = d.details.firstOrNull { it.first == "Security" }?.second
            Text((mode ?: "Unknown") + " · " + securityNote(mode))
        } else {
            val advertised = advertisedServices(d)
            Text("Advertised BLE services · ${advertised.size}", color = Palette.green)
            Text("Visible without pairing or connecting. This is not the full GATT database.")
            if (advertised.isEmpty()) Text("No service IDs in this advertisement. The device may still provide services.")
            else androidx.compose.foundation.text.selection.SelectionContainer {
                Text(advertised.joinToString("\n"), color = Palette.text, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            val connectable = d.details.firstOrNull { it.first == "Connectable" }?.second
            Text("Connectable · " + (connectable ?: "Unknown") + ". Service availability alone cannot confirm a vulnerability.")
            var loading by remember(d.key) { mutableStateOf(false) }
            var result by remember(d.key) { mutableStateOf("") }
            LaunchedEffect(loading, foreground, d.key) {
                if (!foreground) { loading = false; return@LaunchedEffect }
                if (!loading) return@LaunchedEffect
                result = ""
                result = try { services(ctx, d.address) }
                    catch (e: TimeoutCancellationException) { "Timed out. Check the accessory is awake." }
                    catch (e: CancellationException) { throw e }
                    catch (e: SecurityException) { "Allow Nearby devices permission." }
                    catch (e: Exception) { "Bluetooth unavailable. Try again." }
                loading = false
            }
            Text("Paired accessories only. Connects briefly to list GATT services and characteristic UUIDs without reading or writing characteristic values.")
            OutlinedButton(enabled = foreground && (loading || connectable != "no"), onClick = { loading = !loading }) {
                Text(if (loading) "Cancel" else "Connect to paired device for GATT")
            }
            if (result.isNotBlank()) GattResult(result)
        }
    }
}

@Composable
internal fun GattResult(result: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(result, color = Palette.text)
    }
}
