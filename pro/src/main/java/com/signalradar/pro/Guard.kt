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

import android.content.pm.PackageManager
import android.content.pm.PackageInfo
import android.content.pm.PermissionInfo
import java.security.SecureRandom
import javax.crypto.*
import javax.crypto.spec.*

internal fun changes(before:Map<String,String>,after:Map<String,String>) =
    (before.keys+after.keys).sorted().mapNotNull { key ->
        when {
            key !in before -> "Added · $key"
            key !in after -> "No longer visible · $key"
            before[key]!=after[key] -> "Changed · $key\n${before[key]} → ${after[key]}"
            else -> null
        }
    }

internal suspend fun Context.grants()=withContext(Dispatchers.IO) {
    val pm=packageManager
    visibleApps().associate { app->
        val info=runCatching{pm.getPackageInfo(app.pkg,PackageManager.GET_PERMISSIONS)}.getOrNull()
        val allowed=info?.requestedPermissions.orEmpty().filterIndexed { i,name ->
            ((info?.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED)!=0 &&
                runCatching { pm.getPermissionInfo(name,0).protection==PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)
        }
        app.pkg to ("v"+info?.versionName+" · "+allowed.map{it.substringAfterLast('.')}.sorted().joinToString().ifEmpty{"No sensitive grants"})
    }
}
@Composable internal fun Guard(m:Monitor) {
    val c=LocalContext.current
    val baseline=c.getSharedPreferences("permissions",0)
    var rows by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
    var delta by remember { mutableStateOf(emptyList<String>()) }
    var evaluated by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(baseline.all.isNotEmpty()) }
    val scope=rememberCoroutineScope()
    Panel("PRIVACY WATCH") {
        Text("Compare visible launcher apps and sensitive grants with your saved list. Updates and visibility changes can also trigger differences.")
        Button(enabled=!busy,onClick={
            busy=true
            scope.launch {
                rows=c.grants()
                delta=if(saved) changes(baseline.all.mapValues{it.value.toString()},rows) else emptyList()
                evaluated=true
                busy=false
                if(delta.isNotEmpty()) m.record("Permission or version changes · ${delta.size}")
            }
        }) { Text(if(busy) "Checking…" else "Check apps") }
        if(evaluated) {
            Text("${rows.size} apps · "+if(saved) "${delta.size} differences" else "No saved baseline")
            if(rows.isNotEmpty()) OutlinedButton(onClick={
                val edit=baseline.edit().clear()
                rows.forEach { (name,value)->edit.putString(name,value) }
                edit.apply();delta=emptyList();saved=true
            }) { Text(if(saved) "Replace baseline" else "Save baseline") }
            delta.take(40).forEach { Text(it) }
        }
        if(saved) TextButton(onClick={baseline.edit().clear().apply();delta=emptyList();saved=false}) {Text("Forget comparison list")}
        if(saved) {
            var auto by remember {mutableStateOf(m.prefs.getBoolean("autoAudit",false))}
            Toggle("Compare during scheduled reports",auto){auto=it;m.prefs.edit().putBoolean("autoAudit",it).apply()}
            Text("Enable hourly reports in Automation. Reports record only the number of differences.")
        }
        Shortcut("Camera and microphone history",Settings.ACTION_PRIVACY_SETTINGS)
        Shortcut("Find my device settings",Settings.ACTION_SECURITY_SETTINGS)
        Shortcut("App battery usage","android.intent.action.POWER_USAGE_SUMMARY")
        Shortcut("Private DNS and filtering","android.settings.PRIVATE_DNS_SETTINGS")
        Text("Use Android’s privacy dashboard for access history. Pro does not collect clipboard contents.")
    }
    Panel("RECENT INSTALLATIONS") {
        val recent by produceState(initialValue="Loading…") {
            value=withContext(Dispatchers.IO) {
                c.visibleApps().mapNotNull { app->
                    runCatching{ c.packageManager.getPackageInfo(app.pkg,0).firstInstallTime to app.title }.getOrNull()
                }.sortedByDescending{it.first}.take(12).joinToString("\n"){it.second+" · "+java.text.DateFormat.getDateInstance().format(Date(it.first))}
            }
        }
        Text(recent)
    }
    Backup(m)
}

internal fun protect(data:ByteArray,password:CharArray,seal:Boolean):ByteArray {
    val rng=SecureRandom()
    val salt=if(seal) ByteArray(16).also(rng::nextBytes) else data.copyOfRange(0,16)
    val iv=if(seal) ByteArray(12).also(rng::nextBytes) else data.copyOfRange(16,28)
    val spec=PBEKeySpec(password,salt,600000,256)
    val key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    spec.clearPassword()
    val cipher=Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(if(seal) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv))
    return if(seal) salt+iv+cipher.doFinal(data) else cipher.doFinal(data.copyOfRange(28,data.size))
}
@Composable private fun Backup(m:Monitor) {
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    val options=listOf("history","eco","heat","usb","network","os","compact","vpn","charge")
    var password by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var staged by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun transfer(uri:android.net.Uri?,seal:Boolean) {
        if(uri==null) return
        val pass=password.toCharArray()
        password=""
        busy=true
        scope.launch {
            try {
                val obj=withContext(Dispatchers.IO) {
                    if(seal) {
                        val cfg=JSONObject().put("format",1).put("limit",m.prefs.getInt("limit",42))
                        options.forEach{ cfg.put(it,m.prefs.getBoolean(it,false)) }
                        val bytes=protect(cfg.toString().toByteArray(),pass,true)
                        requireNotNull(c.contentResolver.openOutputStream(uri,"wt")).use{it.write(bytes)}
                        null
                    } else {
                        val bytes=requireNotNull(c.contentResolver.openInputStream(uri)).use {
                            val buffer=ByteArray(8192)
                            var n=0
                            while(n<buffer.size){
                                val k=it.read(buffer,n,buffer.size-n)
                                if(k<0) break
                                n+=k
                            }
                            require(n in 44 until buffer.size)
                            buffer.copyOf(n)
                        }
                        JSONObject(String(protect(bytes,pass,false))).also{require(it.optInt("format")==1)}
                    }
                }
                staged=obj
                msg=if(seal) "Encrypted backup saved" else "Ready to replace local preferences"
            } catch(e:Exception) { msg="Check the password and selected file." }
            finally {pass.fill(' ');busy=false}
        }
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){transfer(it,true)}
    val read=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){transfer(it,false)}
    Panel("ENCRYPTED SETTINGS") {
        Text("Back up station layout and foreground alert preferences only. No credentials, reports, firewall rules or background jobs.")
        OutlinedTextField(password,{password=it},singleLine=true,label={Text("Password · 12+ characters")},visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
        Button(enabled=!busy && password.length>=12,onClick={save.launch("SignalRadar.srp")}){Text("Save encrypted copy")}
        TextButton(enabled=!busy && password.length>=12,onClick={read.launch(arrayOf("*/*"))}){Text("Load copy")}
        Text(if(busy) "Processing…" else msg)
        staged?.let { cfg ->
            Button(onClick={
                val edit=m.prefs.edit()
                options.forEach{edit.putBoolean(it,cfg.optBoolean(it,false))}
                edit.putInt("limit",cfg.optInt("limit",42).coerceIn(30,50)).apply()
                staged=null;msg="Settings restored"
            }) { Text("Replace settings") }
            TextButton(onClick={staged=null;msg=""}) {Text("Cancel")}
        }
    }
}
