package com.signalradar.app.ui

import android.bluetooth.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Source
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

internal fun securityNote(mode: String?) = when {
    mode == null -> "Security information unavailable."
    mode.startsWith("Open", true) -> "Possibly open. Verify encryption in the router settings."
    mode.startsWith("WEP") || mode == "WPA" -> "Legacy protection reported. Review WPA2 or WPA3 options on your router."
    else -> "Reported protection: $mode. Check your router for firmware updates."
}

@Composable
internal fun RadioInfo(d: Device) {
    if (d.source == Source.WIFI) {
        Text(securityNote(d.details.firstOrNull { it.first == "Security" }?.second) +
            " This does not verify vulnerabilities.", Modifier.padding(16.dp), color = Palette.text)
        return
    }
    if (d.source != Source.BLE) return
    val context = LocalContext.current.applicationContext
    var running by remember(d.address) { mutableStateOf(false) }
    var status by remember(d.address) { mutableStateOf("For your paired BLE devices. Lists services only. No characteristic reads or writes.") }
    LaunchedEffect(d.address, running) {
        if (!running) return@LaunchedEffect
        status = "Checking pairing…"
        try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            val peer = adapter?.bondedDevices?.firstOrNull { it.address.equals(d.address, true) }
            status = when {
                adapter?.isEnabled != true -> "Enable Bluetooth first."
                peer == null -> "No matching paired device. Check pairing in Android settings."
                else -> {
                    status = "Discovering services…"
                    withTimeout(15000L) { services(context, peer) }
                }
            }
        } catch (_: TimeoutCancellationException) {
            status = "Timed out. Bring the device closer and retry."
        } catch (e: CancellationException) {
            status = "Cancelled."
            throw e
        } catch (_: SecurityException) {
            status = "Allow Nearby devices in Android settings."
        } catch (_: Exception) {
            status = "Bluetooth unavailable. Check the device and retry."
        } finally {
            running = false
        }
    }
    Column(Modifier.padding(16.dp)) {
        OutlinedButton(onClick = { running = !running }) {
            Text(if (running) "Cancel" else "Bluetooth GATT services")
        }
        Text(status, color = Palette.text)
    }
}

@android.annotation.SuppressLint("MissingPermission")
private suspend fun services(context: android.content.Context, peer: BluetoothDevice): String {
    val result = MutableStateFlow<String?>(null)
    val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
                result.compareAndSet(null, "Connection ended (status $status).")
            else if (newState == BluetoothProfile.STATE_CONNECTED &&
                !runCatching { gatt.discoverServices() }.getOrDefault(false))
                result.compareAndSet(null, "Service discovery unavailable.")
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            result.compareAndSet(null, if (status != BluetoothGatt.GATT_SUCCESS) "Discovery failed ($status)."
                else runCatching {
                    gatt.services.joinToString("\n") { service ->
                        val label = when (service.uuid.toString()) {
                            "0000180f-0000-1000-8000-00805f9b34fb" -> "Battery"
                            "0000180a-0000-1000-8000-00805f9b34fb" -> "Device information"
                            "0000180d-0000-1000-8000-00805f9b34fb" -> "Heart rate"
                            else -> service.uuid.toString()
                        }
                        "$label · ${service.characteristics.size} characteristics"
                    }.ifEmpty { "No services reported." }
                }.getOrDefault("Services unavailable."))
        }
    }
    val client = peer.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        ?: return "Could not connect."
    return try { result.filterNotNull().first() } finally {
        runCatching { client.disconnect() }
        runCatching { client.close() }
    }
}
