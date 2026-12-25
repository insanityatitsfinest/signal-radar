package com.signalradar.pro

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.*
import android.net.wifi.WifiInfo
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val mint = Color(0xff68edc3)
private val muted = Color(0xffadc1d7)
private val navy = Color(0xff081320)

fun channel(mhz:Int) = when(mhz) {
    2484 -> 14
    5935 -> 2
    in 2412..2472 -> (mhz-2407)/5
    in 5005..5895 -> (mhz-5000)/5
    in 5955..7115 -> (mhz-5950)/5
    else -> null
}

private val profiles = mapOf(
    "1800" to "Generic access", "1801" to "Generic attribute",
    "180a" to "Device information", "180d" to "Heart rate",
    "180f" to "Battery", "1812" to "Human interface",
    "181a" to "Environmental sensing", "1816" to "Cycling speed and cadence",
    "1826" to "Fitness machine", "1805" to "Current time"
)

@Composable internal fun Panel(label:String, body:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().background(Color(0xff132436),RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(9.dp)) {
        Text(label,color=mint,fontSize=12.sp,letterSpacing=1.3.sp)
        body()
    }
}

@SuppressLint("MissingPermission")
class MainActivity: ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("inventory",0) }
    private var linked by mutableStateOf(false)
    private var active by mutableStateOf(false)
    private var gatt: BluetoothGatt? = null
    private var detail by mutableStateOf("")
    private var pending by mutableStateOf(false)
    private var revision by mutableIntStateOf(0)
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        linked=it
        if(!it) detail="Allow Nearby devices in App info to view paired devices."
    }
    override fun onResume() {
        super.onResume()
        linked=checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
        active=true
    }
    override fun onPause() {
        active=false
        closeLink()
        super.onPause()
    }
    private fun closeLink() {
        runCatching { gatt?.close() }
        gatt=null
        if(pending) detail="Connection stopped"
        pending=false
    }
    private var pairedLevels by mutableStateOf(listOf<Float>())
    private fun inspect(device:BluetoothDevice) {
        pairedLevels=emptyList()
        closeLink()
        detail="Connecting…"
        pending=true
        val callback=object:BluetoothGattCallback(){
            override fun onConnectionStateChange(g:BluetoothGatt,status:Int,state:Int) {
                runOnUiThread {
                    if(gatt===g && (status!=0 || state!=BluetoothProfile.STATE_CONNECTED ||
                        !runCatching { g.discoverServices() }.getOrDefault(false))) {
                        closeLink()
                        detail="Cannot read services. Check power and BLE support."
                    }
                }
            }
            override fun onReadRemoteRssi(g:BluetoothGatt,rssi:Int,status:Int) {
                runOnUiThread {
                    if(gatt===g) {
                        if(status==0 && rssi in -126..0) pairedLevels=pairedLevels+rssi.toFloat()
                        if(status!=0 || pairedLevels.size>=10) {pending=false;closeLink()}
                        else window.decorView.postDelayed({
                            if(gatt===g && !runCatching{g.readRemoteRssi()}.getOrDefault(false)) {
                                pending=false;closeLink()
                            }
                        },850)
                    }
                }
            }
            override fun onServicesDiscovered(g:BluetoothGatt,status:Int) {
                runOnUiThread {
                    if(gatt===g) {
                        val result=if(status==0) g.services.joinToString("\n") {
                            val id=it.uuid.toString()
                            val name=if(id.startsWith("0000") && id.endsWith("-0000-1000-8000-00805f9b34fb")) profiles[id.substring(4,8)] else null
                            name ?: id
                        } else ""
                        if(!runCatching{g.readRemoteRssi()}.getOrDefault(false)) { pending=false;closeLink() }
                        detail=(device.name ?: "Paired device")+"\n"+result.ifBlank { "No services available" }
                    }
                }
            }
        }
        gatt=runCatching { device.connectGatt(this,false,callback,BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        val current=gatt
        if(current==null) { closeLink(); detail="Connection unavailable"; return }
        window.decorView.postDelayed({
            if(current===gatt) { val empty=detail=="Connecting…";pending=false; closeLink(); if(empty) detail="Connection timed out" }
        },15000)
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=mint,background=navy,onBackground=Color.White)) {
                Surface(color=navy,modifier=Modifier.fillMaxSize()) {
                    Dashboard()
                }
            }
        }
    }
    @Composable private fun Dashboard() {
        var tab by remember { mutableIntStateOf(5) }
        val monitor=remember { Monitor(applicationContext) }
        var bands by remember { mutableStateOf(listOf<String>()) }
        var lastFreq by remember { mutableIntStateOf(0) }
        var samples by remember { mutableStateOf(listOf<Int>()) }
        var wifi by remember { mutableStateOf<WifiInfo?>(null) }
        var paired by remember { mutableStateOf(listOf<BluetoothDevice>()) }
        var usb by remember { mutableStateOf(mapOf<String,String>()) }
        var event by remember { mutableStateOf("") }
        var previous by remember { mutableStateOf(setOf<String>()) }
        LaunchedEffect(active,linked,revision) {
            if(!active) return@LaunchedEffect
            val cm=getSystemService(ConnectivityManager::class.java)
            val manager=getSystemService(UsbManager::class.java)
            val adapter=getSystemService(BluetoothManager::class.java)?.adapter
            var last:Network?=null
            while(true) {
                val network=cm.activeNetwork
                if(network!=last) samples=emptyList()
                last=network
                wifi=cm.getNetworkCapabilities(network)?.transportInfo as? WifiInfo
                val freq=wifi?.frequency ?: 0
                if(freq!=lastFreq) {
                    val entry=java.text.DateFormat.getTimeInstance().format(java.util.Date())+" · "+if(freq==0) "Wi-Fi info unavailable" else "$freq MHz"
                    bands=(listOf(entry)+bands).take(8)
                    lastFreq=freq
                }
                wifi?.rssi?.takeIf { it in -126..0 }?.let { samples=(samples+it).takeLast(60) }
                paired=if(linked) runCatching { adapter?.bondedDevices?.sortedBy { it.name }.orEmpty() }.getOrDefault(emptyList()) else emptyList()
                usb=manager?.deviceList?.values.orEmpty().associate {
                    val key="%04X:%04X".format(it.vendorId,it.productId)
                    key to listOfNotNull(it.manufacturerName,it.productName).joinToString(" ").ifBlank { "USB peripheral" }
                }
                val present=usb.keys.map { "usb_"+it }.toSet()
                val lost=(previous-present).filter { prefs.getBoolean(it,false) }
                if(lost.isNotEmpty()) event="Saved USB model disconnected · "+lost.joinToString { it.removePrefix("usb_") }
                previous=present
                runCatching { monitor.sample(present,wifi?.rssi) }
                delay(if(monitor.economy) 8000L else 2000L)
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=18.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.height(6.dp))
            val sections=mapOf(5 to "Home",0 to "Wi-Fi",1 to "Bluetooth",2 to "USB",3 to "Root",6 to "Network",7 to "Firewall",8 to "Hardware",9 to "Security",10 to "Automation",11 to "AI",12 to "Reports",4 to "Saved",13 to "Station",14 to "Radios",15 to "Privacy",16 to "Lab")
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text("SignalRadar  PRO",fontSize=23.sp,modifier=Modifier.weight(1f))
                Box {
                    TextButton(onClick={menu=true}) { Text("Sections ▾") }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        sections.forEach { (index,name) ->
                            DropdownMenuItem(text={Text(name)},onClick={tab=index;menu=false})
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                sections.forEach { (i,s) ->
                    FilterChip(selected=tab==i,onClick={tab=i},label={Text(s,fontSize=12.sp)})
                }
            }
            val scroll=remember(tab) { ScrollState(0) }
            Column(Modifier.weight(1f).verticalScroll(scroll),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                if(event.isNotBlank()) Panel("ALERT") {
                    Text(event)
                    TextButton(onClick={event=""}) { Text("Dismiss") }
                }
                if(monitor.alert.isNotEmpty()) Panel("UPDATE") {
                    Text(monitor.alert)
                    TextButton(onClick={monitor.alert=""}){Text("Dismiss")}
                }
                when(tab) {
                    13 -> Station(monitor)
                    14 -> Radios(active)
                    15 -> Guard(monitor)
                    16 -> Lab(monitor,active)
                    in 5..12 -> Suite(tab,monitor){tab=it}
                    0 -> {
                        Panel("CURRENT WI-FI  /  RSSI") {
                            val info=wifi
                            if(info==null) Text("No Wi-Fi details on the default network. Check Wi-Fi or VPN settings.")
                            else {
                                Text(samples.lastOrNull()?.let { "$it dBm" } ?: "Waiting…",fontSize=38.sp)
                                Text("${info.frequency} MHz   ·   Channel ${channel(info.frequency) ?: "—"}")
                                Text("Link speed   ${info.linkSpeed} Mbps",color=muted)
                                Text("RX ${info.rxLinkSpeedMbps} · TX ${info.txLinkSpeedMbps} Mbps")
                                Text("Maximum supported RX ${info.maxSupportedRxLinkSpeedMbps} · TX ${info.maxSupportedTxLinkSpeedMbps} Mbps")
                            }
                            OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))}) { Text("Wi-Fi settings") }
                        }
                        if(bands.isNotEmpty()) Panel("LINK CHANGES  /  THIS SESSION") {
                            Text(bands.joinToString("\n"))
                            Text("Channel changes can occur without roaming.",color=muted)
                        }
                        Panel("SIGNAL HISTORY") {
                            Canvas(Modifier.fillMaxWidth().height(140.dp)) {
                                for(i in 0..4) drawLine(muted.copy(alpha=.2f),Offset(0f,size.height*i/4),Offset(size.width,size.height*i/4))
                                fun point(i:Int)=Offset(size.width*i/59,size.height*(-samples[i]-30).coerceIn(0,70)/70)
                                for(i in 1 until samples.size) drawLine(mint,point(i-1),point(i),3.dp.toPx())
                                if(samples.isNotEmpty()) drawCircle(mint,4.dp.toPx(),point(samples.lastIndex))
                            }
                            if(samples.size>=5) Text("Range ${samples.min()} to ${samples.max()} dBm · ${samples.count{it < -75}} readings below −75 dBm")
                            Text("−30 to −100 dBm   ·   Last 60 readings",color=muted)
                        }
                    }
                    1 -> {
                        Panel("PAIRED DEVICES  /  ${paired.size}") {
                            if(!linked) Button(onClick={request.launch(Manifest.permission.BLUETOOTH_CONNECT)}) { Text("Allow Nearby devices") }
                            else Text("Select a paired BLE device to list its GATT services. No values are written.",color=muted)
                            OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))}) { Text("Bluetooth settings") }
                            if(detail.isNotBlank()) Text(detail)
                            if(pairedLevels.isNotEmpty()) {
                                Text("Paired link · ${pairedLevels.last().toInt()} dBm")
                                Trace(pairedLevels)
                            }
                        }
                        if(linked) Panel("BLUETOOTH CONTROLLER") {
                            val radio=getSystemService(BluetoothManager::class.java)?.adapter
                            Text(runCatching {
                                if(radio==null || !radio.isEnabled) "Bluetooth unavailable or off"
                                else "LE 2M PHY · ${radio.isLe2MPhySupported}\nCoded PHY · ${radio.isLeCodedPhySupported}\nExtended advertising · ${radio.isLeExtendedAdvertisingSupported}\nHardware filtering · ${radio.isOffloadedFilteringSupported}"
                            }.getOrDefault("Controller details unavailable"))
                        }
                        if(linked) paired.forEach { device ->
                            val name=device.name ?: "Paired Bluetooth"
                            Panel(device.address) {
                                Text(name,fontSize=20.sp)
                                Bookmark("bt_"+device.address,name,revision)
                                if(device.type!=BluetoothDevice.DEVICE_TYPE_CLASSIC)
                                    OutlinedButton(enabled=!pending,onClick={inspect(device)}) { Text("List services") }
                            }
                        }
                    }
                    2 -> {
                        Panel("USB HOST  /  ${usb.size} MODELS") {
                            Text("Connect your adapter using USB OTG. Detection confirms USB presence only. Wi-Fi support depends on the phone driver.",color=muted)
                        }
                        usb.forEach { (id,name) ->
                            Panel("VID:PID   $id") {
                                Text(name)
                                Bookmark("usb_"+id,name,revision)
                            }
                        }
                    }
                    3 -> RootDashboard()
                    else -> {
                        val saved=remember(revision) { prefs.all.filterValues { it==true }.keys.sorted() }
                        Panel("LOCAL INVENTORY  /  ${saved.size}") {
                            Text("Save items from Bluetooth or USB. USB alerts appear here while the app is open. Identical USB models share one entry.",color=muted)
                        }
                        saved.forEach { id ->
                            val name=prefs.getString("name_"+id,"").orEmpty()
                            Panel(id.replace('_',' ')) {
                                Text(name)
                                if(id.startsWith("usb_")) Text(if(id in previous) "Attached" else "Detached")
                                Bookmark(id,name,revision)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
    @Composable private fun Bookmark(id:String,name:String,version:Int) {
        val saved=remember(id,version) { prefs.getBoolean(id,false) }
        TextButton(onClick={
            val edit=prefs.edit()
            if(saved) edit.remove(id).remove("name_"+id)
            else edit.putBoolean(id,true).putString("name_"+id,name)
            edit.apply()
            revision++
        }) { Text(if(saved) "Remove from saved" else "Save to inventory") }
    }
}
