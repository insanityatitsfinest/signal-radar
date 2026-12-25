package com.signalradar.pro

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.concurrent.FutureTask
import java.text.DateFormat
import java.util.Date

internal data class ReadingGroup(val title:String,val rows:List<Pair<String,String>>)

internal fun parseRootReport(lines:List<String>):List<ReadingGroup> {
    require(lines.firstOrNull()=="PRO_ROOT_OK" && lines.lastOrNull()=="PRO_END")
    val groups=mutableListOf<ReadingGroup>()
    var rows=mutableListOf<Pair<String,String>>()
    for(line in lines) {
        if(line.startsWith("@")) {
            rows=mutableListOf()
            groups.add(ReadingGroup(line.drop(1),rows))
        } else if('\t' in line) {
            val (key,value)=line.split('\t',limit=2)
            if(value.isNotBlank()) rows.add(key.replace('_',' ') to value)
        }
    }
    return groups.filter { it.rows.isNotEmpty() }
}

// Only a constant packaged resource is passed to su. No device names or user input.
private suspend fun snapshot(context:Context):List<ReadingGroup> = withContext(Dispatchers.IO) {
    val script=context.resources.openRawResource(R.raw.diagnostics).bufferedReader().use { it.readText() }
    val proc=ProcessBuilder("su","-c",script).redirectErrorStream(true).start()
    val reader=FutureTask<List<String>> {
        proc.inputStream.bufferedReader().useLines { it.take(2048).toList() }
    }
    try {
        proc.outputStream.close()
        Thread(reader,"Root report").apply { isDaemon=true }.start()
        withTimeout(30000) {
            while(proc.isAlive || !reader.isDone) delay(100)
        }
        check(proc.exitValue()==0)
        parseRootReport(reader.get())
    } finally {
        if(proc.isAlive) proc.destroyForcibly()
        reader.cancel(true)
        runCatching { proc.inputStream.close() }
    }
}

@Composable internal fun RootDashboard() {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("Ready for a one-time check") }
    var groups by remember { mutableStateOf(emptyList<ReadingGroup>()) }
    var owners by remember { mutableStateOf(mapOf<String,String>()) }
    var lastCounts by remember { mutableStateOf(mapOf<String,String>()) }
    var opened by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    Panel("ROOT  /  LOCAL DIAGNOSTICS") {
        Text("Read this phone’s hardware and system counters. No settings are changed. Only manually saved capacity, file hash and module baselines persist after leaving this tab.")
        Text(message,color=MaterialTheme.colorScheme.primary)
        if(job==null) {
            Button(onClick={
                message="Waiting for root access and device readings…"
                groups=emptyList()
                job=scope.launch {
                    try {
                        groups=snapshot(context)
                        val counts=groups.find { it.title.startsWith("Established TCP") }?.rows.orEmpty().toMap()
                        owners=context.visibleApps().groupBy { "UID "+it.uid }.mapValues { entry->entry.value.joinToString { it.title } }
                        opened=if(lastCounts.isEmpty()) "" else counts.keys.minus(lastCounts.keys).joinToString { owners[it] ?: it }
                        lastCounts=counts
                        message="Root verified · "+DateFormat.getTimeInstance().format(Date())
                    } catch(e:TimeoutCancellationException) {
                        message="Timed out. Check your root manager and retry."
                    } catch(e:CancellationException) {
                        message="Check cancelled"
                        throw e
                    } catch(e:java.io.IOException) {
                        message="Could not open su. Check your root installation."
                    } catch(e:Exception) {
                        message="Root denied or report incomplete. Check access for SignalRadar Pro in your root manager."
                    } finally { job=null }
                }
            }) { Text(if(groups.isEmpty()) "Run root check" else "Refresh readings") }
        } else OutlinedButton(onClick={job?.cancel()}) { Text("Cancel") }
    }
    if(groups.isNotEmpty()) Text("Tap a section to expand. Missing readings are hidden. Network totals are cumulative. Thermal values use raw units. Bars assume millidegrees and scale to 100 °C.")
    if(opened.isNotBlank()) Text("New active TCP owners since previous snapshot: $opened")
    if(groups.isNotEmpty()) Panel("CAPABILITY CHECK") {
        val readings=groups.flatMap{it.rows}.map{it.first}.toSet()
        val labels=listOf("CPU policies","GPU policies","ZRAM capacity bytes","Charging threshold","OTG switch","GPU utilization")
        Text(labels.joinToString("\n"){it+" · "+if(it in readings) "Readable" else "Not exposed"})
        Text("Read access alone does not verify safe control values. No kernel settings are written.")
        val battery=groups.find{it.title=="Power"}?.rows.orEmpty().toMap()
        val full=battery["Full capacity"]?.substringBefore(' ')?.toDoubleOrNull()
        val design=battery["Design capacity"]?.substringBefore(' ')?.toDoubleOrNull()
        if(full!=null && design!=null && design>0 && full>0) Text("Reported full vs design capacity · ${(full*100/design).toInt()}%")
        if(full!=null && design!=null && design>0 && full>0) {
            val capacity=context.getSharedPreferences("capacity",0)
            var history by remember { mutableStateOf(capacity.getString("daily","").orEmpty()) }
            val rows=history.lines().filter { it.isNotEmpty() }
            val values=rows.mapNotNull{it.substringAfter(",").toFloatOrNull()}
            val day=System.currentTimeMillis()/86400000
            TextButton(onClick={
                history=(rows.filterNot{it.startsWith("$day,")}+"$day,${full*100/design}").takeLast(365).joinToString("\n")
                capacity.edit().putString("daily",history).apply()
            }) {Text("Save daily capacity estimate")}
            if(values.size>1) {
                Trace(values)
                Text("Estimated capacity change · %.1f percentage points over %d days. Firmware estimates vary.".format(values.last()-values.first(),rows.last().substringBefore(',').toLong()-rows.first().substringBefore(',').toLong()))
            }
            if(rows.isNotEmpty()) TextButton(onClick={capacity.edit().clear().apply();history=""}) { Text("Clear capacity history") }
        }
        val modules=groups.find{it.title=="Magisk modules"}?.rows.orEmpty().sortedBy{it.first}.joinToString("\n")
        val pref=context.getSharedPreferences("module_watch",0)
        var saved by remember { mutableStateOf(pref.getString("list",null)) }
        if(saved!=null) Text(if(saved==modules) "Magisk module list unchanged" else "Magisk list changed or unavailable")
        if(modules.isNotEmpty()) TextButton(onClick={pref.edit().putString("list",modules).apply();saved=modules}) {Text("Save module baseline")}
        if(saved!=null) TextButton(onClick={pref.edit().clear().apply();saved=null}) {Text("Forget modules")}
    }
    val baseline=context.getSharedPreferences("integrity",0)
    var trusted by remember { mutableStateOf(baseline.getString("files",null)) }
    groups.forEach { group ->
        Panel(group.title) {
            TextButton(onClick={selected=if(selected==group.title) null else group.title}) {
                Text(if(selected==group.title) "Collapse" else "Show ${group.rows.size} readings")
            }
            if(group.title=="System file fingerprints") {
                val state=group.rows.joinToString("\n") { it.first+" "+it.second }
                Text(when(trusted){null->"No comparison saved";state->"Matches saved hashes";else->"Files changed or unavailable. Check for system updates."})
                if(trusted==null) TextButton(onClick={baseline.edit().putString("files",state).apply();trusted=state}) { Text("Save hash baseline") }
                else TextButton(onClick={baseline.edit().clear().apply();trusted=null}) { Text("Forget hashes") }
            }
            if(selected==group.title) group.rows.forEach { (label,value) ->
                HorizontalDivider()
                if(group.title.startsWith("Processor load")) {
                    value.removeSuffix("%").toFloatOrNull()?.let { usage ->
                        if(value.endsWith("%")) LinearProgressIndicator(progress={ (usage/100f).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                    }
                }
                if(group.title=="Thermal sensors") {
                    val raw=value.substringBefore(" ").toFloatOrNull()
                    if(raw!=null && raw in 10000f..130000f) {
                        LinearProgressIndicator(progress={ (raw/100000f).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth(),color=if(raw>75000) androidx.compose.ui.graphics.Color(0xffffb466) else MaterialTheme.colorScheme.primary)
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text(owners[label]?.let { "$it · $label" } ?: label,Modifier.weight(1f))
                    Text(value,Modifier.weight(1f),color=MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
