package com.signalradar.pro

import android.app.*
import android.content.*
import android.net.*
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

internal data class AppRow(val pkg:String,val title:String,val uid:Int)
internal suspend fun Context.visibleApps()=withContext(Dispatchers.IO) {
    val pm=packageManager
    pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
        .map { it.activityInfo.applicationInfo }
        .filter { it.packageName!=packageName && it.uid>=10000 }
        .distinctBy { it.packageName }
        .map { AppRow(it.packageName,it.loadLabel(pm).toString(),it.uid) }
        .sortedBy { it.title.lowercase() }
}

// Drop selected apps' traffic by routing it to an unread local TUN.
// No forwarding, payload reads, packet logs, or server connection.
class Firewall:VpnService() {
    companion object {
        var status by mutableStateOf("Off")
        var running by mutableStateOf(false)
    }
    private var tunnel:ParcelFileDescriptor?=null
    private var watched=false
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private val callback=object:ConnectivityManager.NetworkCallback(){
        override fun onCapabilitiesChanged(network:Network,caps:NetworkCapabilities) {
            android.os.Handler(mainLooper).post { if(watched) applyRules(caps) }
        }
        override fun onLost(network:Network) {
            android.os.Handler(mainLooper).post { if(watched) applyRules(cm.getNetworkCapabilities(cm.activeNetwork)) }
        }
    }
    private var applied=""
    private fun applyRules(caps:NetworkCapabilities?) {
        val prefs=getSharedPreferences("rules",0)
        val profile=when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true -> "Mobile"
            else -> "Other"
        }
        val apps=prefs.getStringSet("Always",emptySet()).orEmpty()+prefs.getStringSet(profile,emptySet()).orEmpty()
        val signature=profile+apps.sorted().toString()
        if(signature==applied) return
        try {
            if(apps.isEmpty()) {
                tunnel?.close();tunnel=null
                status="$profile · waiting, no matching rules"
            } else {
                val b=Builder().setSession("SignalRadar Pro").addAddress("192.0.2.1",32)
                    .addAddress("2001:db8::1",128).addRoute("0.0.0.0",0).addRoute("::",0)
                for(pkg in apps) b.addAllowedApplication(pkg)
                val next=requireNotNull(b.establish())
                tunnel?.close()
                tunnel=next
                status="$profile · ${apps.size} selected"
            }
            applied=signature
        } catch(e:Exception) {
            status="Unable to apply rules. Check VPN access and remove uninstalled apps."
            stopSelf()
        }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action!="start") { stopSelf();return START_NOT_STICKY }
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("block","App firewall",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,3,Intent(this,Firewall::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        startForeground(72,Notification.Builder(this,"block").setSmallIcon(R.drawable.radar)
            .setContentTitle("SignalRadar Pro firewall").setContentText("Tap to stop and restore access")
            .setContentIntent(stop).setOngoing(true).build())
        running=true
        if(!watched) {
            watched=true
            cm.registerDefaultNetworkCallback(callback)
        }
        applyRules(cm.getNetworkCapabilities(cm.activeNetwork))
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        if(watched) runCatching {cm.unregisterNetworkCallback(callback)}
        watched=false
        runCatching {tunnel?.close()}
        running=false
        if(!status.startsWith("Unable")) status="Off"
        super.onDestroy()
    }
}
@Composable internal fun FirewallPanel() {
    val c=LocalContext.current
    val prefs=c.getSharedPreferences("rules",0)
    val apps by produceState(initialValue=emptyList<AppRow>()) { value=c.visibleApps() }
    var profile by remember { mutableStateOf("Always") }
    val profiles=listOf("Always","Wi-Fi","Mobile")
    var selected by remember(profile) { mutableStateOf(prefs.getStringSet(profile,emptySet()).orEmpty().toSet()) }
    var query by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val service=Intent(c,Firewall::class.java).setAction("start")
    val request=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if(it.resultCode==Activity.RESULT_OK) c.startForegroundService(service)
        else Firewall.status="VPN access denied"
    }
    Panel("LOCAL FIREWALL  /  "+Firewall.status) {
        Text("Drops selected apps’ IPv4 and IPv6 traffic, including local access. Shared Android user IDs may affect multiple apps. No packets are read or stored.")
        Text("Uses Android’s VPN slot. Rules follow the default transport and may briefly lag when switching networks. Stopping the service restores access.")
        if(Firewall.running) Button(onClick={c.stopService(service)}) { Text("Stop firewall") }
        else Button(onClick={confirm=true},enabled=selected.isNotEmpty() || profiles.any { prefs.getStringSet(it,emptySet()).orEmpty().isNotEmpty() }) { Text("Start firewall") }
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Use the VPN slot?")},text={Text("This can disconnect another VPN and remove its protection. Continue only if you don’t need it.")},confirmButton={
            TextButton(onClick={
                confirm=false
                val intent=VpnService.prepare(c)
                if(intent!=null) request.launch(intent) else c.startForegroundService(service)
            }) { Text("Continue") }
        },dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
    }
    if(!Firewall.running) Panel("BLOCK LIST  /  "+profile) {
        profiles.forEach { label ->
            FilterChip(selected=profile==label,onClick={profile=label},label={Text(label+" · "+prefs.getStringSet(label,emptySet()).orEmpty().size)})
        }
        OutlinedTextField(query,{query=it},label={Text("Search launcher apps")})
        Text("Showing up to 20 matches. Selected apps appear first.")
        TextButton(onClick={selected=emptySet();prefs.edit().remove(profile).apply()}) { Text("Clear this list") }
        apps.filter { it.title.contains(query,true)||it.pkg.contains(query,true) }.sortedByDescending { it.pkg in selected }.take(20).forEach { app ->
            Toggle(app.title+"\n"+app.pkg,app.pkg in selected) {
                selected=if(it) selected+app.pkg else selected-app.pkg
                prefs.edit().putStringSet(profile,selected).apply()
            }
        }
    }
}
