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

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import androidx.compose.ui.text.input.PasswordVisualTransformation

internal fun telemetry(p:Pulse,alias:String)=JSONObject()
    .put("device",alias).put("battery",p.battery).put("temperature",p.temp.toDouble())
    .put("thermal",p.thermal).put("availableMiB",p.free/1048576)
    .put("connection",p.transport).put("validated",p.validated).put("powerSaver",p.saver)

@Composable internal fun Lab(m:Monitor,active:Boolean) {
    val p=m.now ?: return
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("oneplus") }
    var result by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    var once by remember { mutableIntStateOf(0) }
    var sent by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val ready=runCatching { val u=URL(url); u.protocol=="https" && u.host.isNotEmpty() && u.userInfo==null }.getOrDefault(false) && name.matches(Regex("[a-zA-Z0-9_-]{1,32}"))
    LaunchedEffect(active,syncing,once) {
        if(!active || !ready || (!syncing && once==sent)) return@LaunchedEffect
        do {
            sent=once
            busy=true
            val body=telemetry(m.now ?: p,name).toString()
            val dest=url
            val secret=token
            try {
                val response=withContext(Dispatchers.IO) {runCatching {
                    val conn=URL(dest).openConnection() as HttpsURLConnection
                    try {
                        conn.instanceFollowRedirects=false
                        conn.requestMethod="POST";conn.doOutput=true
                        conn.connectTimeout=6000;conn.readTimeout=8000
                        conn.setRequestProperty("Content-Type","application/json")
                        if(secret.isNotBlank()) conn.setRequestProperty("Authorization","Bearer $secret")
                        conn.outputStream.bufferedWriter().use{it.write(body)}
                        conn.responseCode
                    } finally {conn.disconnect()}
                }.getOrDefault(-1)}
                result=if(response in 200..299) "Accepted at ${Date()}" else "Delivery failed · "+if(response<0) "check HTTPS" else "HTTP $response"
            } finally {busy=false}
            if(syncing) delay(60000)
        } while(syncing)
    }
    Panel("HOMELAB  /  HTTPS") {
        Text("Use your private collector or Home Assistant webhook. Only the displayed fields leave the phone. Credentials are forgotten when leaving this section.")
        OutlinedTextField(name,{name=it},enabled=!busy&&!syncing,label={Text("Device alias")},singleLine=true)
        OutlinedTextField(url,{url=it.trim()},enabled=!busy&&!syncing,label={Text("HTTPS endpoint")},singleLine=true,visualTransformation=PasswordVisualTransformation())
        OutlinedTextField(token,{token=it},enabled=!busy&&!syncing,label={Text("Optional bearer token")},singleLine=true,visualTransformation=PasswordVisualTransformation())
        Text(telemetry(p,name).toString(2))
        Button(enabled=ready&&!busy&&!syncing,onClick={once++}) {Text("Send once")}
        if(ready) Toggle("Sync every minute while this tab is open",syncing){syncing=it}
        Text(if(busy) "Sending…" else result)
    }
}
