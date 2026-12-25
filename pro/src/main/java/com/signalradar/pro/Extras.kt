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

internal fun routePhrase(raw:String):Int? {
    val text=raw.lowercase()
    return listOf(
        7 to listOf("firewall","block an app","block traffic"),
        14 to listOf("satellite","gps","gnss","nfc","cellular"),
        16 to listOf("homelab","send to my server","desktop"),
        15 to listOf("permissions","backup","restore","privacy"),
        9 to listOf("cve","security","advisory","patch"),
        13 to listOf("history","station","timeline","drain","compare"),
        3 to listOf("root","magisk","governor","kernel","wake lock"),
        8 to listOf("hardware","refresh rate","cpu","gpu","battery"),
        6 to listOf("bandwidth","traffic","data usage","vpn","dns"),
        10 to listOf("automation","automate","reminder","alert"),
        12 to listOf("report","export"),
        0 to listOf("wifi","wi-fi","channel"),
        1 to listOf("bluetooth","paired","gatt"),
        2 to listOf("usb","adapter","otg")
    ).firstOrNull{(_,phrases)->phrases.any{text.contains(it)}}?.first
}

@Composable internal fun Navigator(open:(Int)->Unit) {
    var input by remember { mutableStateOf("") }
    Panel("LOCAL SHORTCUTS") {
        Text("Describe what you need. Matching opens a section and never runs a command.")
        OutlinedTextField(input,{input=it.take(200)},singleLine=true,label={Text("Try “compare battery drain”")})
        val index=routePhrase(input)
        if(index!=null) Button(onClick={open(index)}){Text("Open matching section")}
        else if(input.isNotBlank()) Text("Try battery, permissions, Wi-Fi, GPS or reports.")
    }
}

@Composable internal fun AdvisoryShelf(search:String) {
    val c=LocalContext.current
    val prefs=c.getSharedPreferences("advisory_shelf",0)
    var saved by remember { mutableStateOf(prefs.all.mapValues { it.value.toString() }) }
    val scope=rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    val select=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null) scope.launch {
            status="Reading file…"
            val found=withContext(Dispatchers.IO) {runCatching {
                val raw=requireNotNull(c.contentResolver.openInputStream(uri)).bufferedReader().use { reader ->
                    val chars=CharArray(2_000_000)
                    var count=0
                    while(count<chars.size) {
                        val n=reader.read(chars,count,chars.size-count)
                        if(n<0) break
                        count+=n
                    }
                    require(count<chars.size)
                    String(chars,0,count)
                }
                val source=JSONObject(raw).getJSONArray("cves")
                require(source.length() in 1..2000)
                val records=mutableMapOf<String,String>()
                for(i in 0 until source.length()) {
                    val row=source.optJSONObject(i) ?: continue
                    val id=row.optString("id").uppercase()
                    if(id.matches(Regex("CVE-[0-9]{4}-[0-9]{4,12}"))) {
                        records[id]=listOf(row.optString("alias").take(100),row.optString("severity").take(20),row.optString("remediation").take(300)).filter{it.isNotBlank()}.joinToString(" · ")
                    }
                }
                require(records.isNotEmpty())
                records
            }.getOrNull()}
            if(found==null) status="No valid entries. Choose a cves JSON file under 2 million characters and 2,000 records."
            else {
                val edit=prefs.edit()
                found.forEach { (id,note)->edit.putString(id,note) }
                edit.apply();saved=saved+found
                status="Added or updated ${found.size} records"
            }
        }
    }
    Text("Offline advisory list · ${saved.size} entries. Import trusted JSON with a cves array. Only IDs, aliases, severity and remediation notes are kept.")
    OutlinedButton(onClick={select.launch(arrayOf("*/*"))}){Text("Import advisory notes")}
    if(status.isNotEmpty()) Text(status)
    saved.entries.filter { it.key.contains(search,true) || it.value.contains(search,true) }.take(8).forEach {
        Text(it.key+"  "+it.value)
    }
    if(saved.isNotEmpty()) TextButton(onClick={prefs.edit().clear().apply();saved=emptyMap();status=""}) {Text("Clear offline list")}
}
