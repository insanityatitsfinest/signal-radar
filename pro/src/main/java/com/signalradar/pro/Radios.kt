package com.signalradar.pro

import android.app.*
import android.content.*
import android.os.*
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Date

import android.Manifest
import android.location.*
import android.nfc.NfcAdapter
import android.telephony.*
import android.hardware.usb.UsbManager
import android.content.pm.PackageManager
import kotlin.math.*

@Suppress("MissingPermission")
@android.annotation.SuppressLint("MissingPermission")
@Composable internal fun Radios(active:Boolean) {
    val a=LocalContext.current as Activity
    val pm=a.packageManager
    val phone=a.getSystemService(TelephonyManager::class.java)
    val gps=a.getSystemService(LocationManager::class.java)
    val nfc=remember { NfcAdapter.getDefaultAdapter(a) }
    var cell by remember { mutableStateOf("Waiting for modem") }
    var samples by remember { mutableStateOf(emptyList<Float>()) }
    var sky by remember { mutableStateOf<List<Triple<Float,Float,Boolean>>>(emptyList()) }
    var locate by remember { mutableStateOf(false) }
    var read by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf(listOf<String>()) }
    var status by remember { mutableStateOf("") }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locate=it[Manifest.permission.ACCESS_FINE_LOCATION]==true
        if(!locate) status="Precise location is needed for the satellite view."
    }
    LaunchedEffect(active) {
        if(active) while(true) {
            cell=runCatching {
                val values=phone?.signalStrength?.cellSignalStrengths.orEmpty().filter {it.dbm in -160..-1}
                values.firstOrNull()?.let { samples=(samples+it.dbm.toFloat()).takeLast(50) }
                values.joinToString("\n"){it.javaClass.simpleName.removePrefix("CellSignalStrength")+" · ${it.dbm} dBm · level ${it.level}/4"}.ifBlank{"No modem readings available"}
            }.getOrDefault("Modem readings restricted by Android")
            delay(5000)
        }
    }
    DisposableEffect(active,locate) {
        val callback=object:GnssStatus.Callback(){
            override fun onSatelliteStatusChanged(s:GnssStatus) {
                sky=(0 until s.satelliteCount).map { Triple(s.getAzimuthDegrees(it),s.getElevationDegrees(it),s.usedInFix(it)) }
            }
        }
        val listener=LocationListener { _ -> }
        if(active && locate) runCatching {
            check(gps.isProviderEnabled(LocationManager.GPS_PROVIDER))
            check(gps.registerGnssStatusCallback(a.mainExecutor,callback))
            gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,2000L,0f,listener)
            status="Waiting for satellite data"
        }.onFailure{status="GPS unavailable. Check location and permissions."}
        onDispose {
            runCatching{gps.unregisterGnssStatusCallback(callback)}
            runCatching{gps.removeUpdates(listener)}
        }
    }
    DisposableEffect(active,read) {
        if(active && read) runCatching {
            nfc?.enableReaderMode(a,{tag->
                val names=tag.techList.joinToString { it.substringAfterLast('.') }
                a.runOnUiThread { tags=(listOf("${Date()} · $names")+tags).take(20) }
            },NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V,null)
        }
        onDispose { if(read) runCatching{nfc?.disableReaderMode(a)} }
    }
    Panel("RADIO HARDWARE") {
        val features=mapOf("Wi-Fi" to PackageManager.FEATURE_WIFI,"Bluetooth LE" to PackageManager.FEATURE_BLUETOOTH_LE,"USB host" to PackageManager.FEATURE_USB_HOST,"NFC" to PackageManager.FEATURE_NFC,"GNSS" to PackageManager.FEATURE_LOCATION_GPS,"Cellular" to PackageManager.FEATURE_TELEPHONY)
        Text(features.entries.joinToString("\n"){it.key+" · "+if(pm.hasSystemFeature(it.value)) "Present" else "Not reported"})
        val devices=a.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty()
        Text(if(devices.any{it.vendorId==0x0bda && it.productId in listOf(0x2832,0x2838)}) "Possible RTL2832 USB receiver. Tuner and antenna unverified." else "No matching RTL2832 USB ID. Other receivers may use different IDs.")
    }
    Panel("CELLULAR  /  THIS PHONE") { Text(cell);if(samples.size>1) Trace(samples) }
    Panel("SATELLITE SKY") {
        Text("Uses GPS while this view is open. Coordinates are discarded.")
        Button(onClick={
            if(locate) {locate=false;sky=emptyList();status=""}
            else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
        }) { Text(if(locate) "Stop GPS" else "Start GPS") }
        Text(if(sky.isEmpty()) status else "${sky.size} visible · ${sky.count{it.third}} used in fix · north up")
        if(locate) Canvas(Modifier.fillMaxWidth().height(190.dp)){
            val radius=size.minDimension*.46f
            for(i in 1..3) drawCircle(Color(0xff38516d),radius*i/3,style=androidx.compose.ui.graphics.drawscope.Stroke(2f))
            sky.forEach { (az,el,used)->
                val theta=Math.toRadians(az.toDouble())
                val r=radius*(90-el)/90
                drawCircle(if(used) Color(0xff68edc3) else Color(0xff90a7c8),5.dp.toPx(),center+Offset(r*sin(theta).toFloat(),-r*cos(theta).toFloat()))
            }
        }
    }
    Panel("NFC  /  SESSION INVENTORY") {
        if(nfc?.isEnabled==true) Toggle("Read tag technologies",read){read=it}
        else Text("NFC unavailable or disabled")
        Text("Tap your own tags. Only time and supported technologies appear. No tag content is read by Pro.")
        tags.forEach { Text(it) }
    }
}
