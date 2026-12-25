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

import android.appwidget.*
import android.view.WindowManager
import android.widget.RemoteViews
import kotlin.math.*

internal data class Point(val t:Long,val charge:Int,val temp:Float,val ram:Long,val dbm:Int,val bytes:Long)
internal fun points(raw:String)=raw.lineSequence().mapNotNull { line->
    runCatching {
        val a=line.split(',')
        Point(a[0].toLong(),a[1].toInt(),a[2].toFloat(),a[3].toLong(),a[4].toInt(),a[5].toLong())
    }.getOrNull()
}.toList()
internal fun Context.savePoint(p:Pulse,rssi:Int?) {
    val prefs=getSharedPreferences("events",0)
    synchronized(Pulse::class.java) {
        val row=listOf(System.currentTimeMillis(),p.battery,p.temp,p.free/1048576,rssi ?: 0,p.rx+p.tx).joinToString(",")
        prefs.edit().putString("series",(prefs.getString("series","").orEmpty().lines().takeLast(1439)+row).joinToString("\n")).apply()
    }
}
internal fun insight(series:List<Point>):String {
    if(series.size<6) return "Collect at least six readings to compare with your baseline."
    val latest=series.last()
    val past=series.dropLast(1).takeLast(60)
    val start=past.first()
    val hours=(latest.t-start.t)/3600000.0
    val heat=past.map{it.temp.toDouble()}.average()
    val weak=past.map{it.dbm}.filter{it<0}.average()
    val flags=mutableListOf<String>()
    if(latest.temp>heat+5) flags.add("Battery temperature is over 5 °C above the recent mean.")
    if(latest.dbm<0 && latest.dbm<weak-12) flags.add("Wi-Fi is over 12 dB below the recent mean.")
    if(latest.ram<past.map{it.ram}.average()*0.55) flags.add("Available RAM fell below 55% of its recent mean.")
    if(hours>=0.25 && latest.charge<start.charge && (past+latest).zipWithNext().all { it.second.charge<=it.first.charge }) {
        val drain=(start.charge-latest.charge)/hours
        flags.add("Recent drain %.1f percentage points/hour · about %.1f h left at this rate.".format(drain,latest.charge/drain))
    }
    return flags.joinToString("\n").ifEmpty{"No large changes detected in the recorded samples."}
}

@Composable internal fun Trace(values:List<Float>,color:Color=Color(0xff68edc3)) {
    Canvas(Modifier.fillMaxWidth().height(90.dp)) {
        val lo=values.minOrNull() ?: 0f
        val span=((values.maxOrNull() ?: 0f)-lo).coerceAtLeast(1f)
        for(i in 0..3) drawLine(color.copy(alpha=.15f),Offset(0f,size.height*i/3),Offset(size.width,size.height*i/3))
        fun xy(i:Int)=Offset(i*size.width/(values.size-1).coerceAtLeast(1),size.height*(.95f-.9f*(values[i]-lo)/span))
        for(i in 1 until values.size) drawLine(color,xy(i-1),xy(i),4f)
        if(values.isNotEmpty()) drawCircle(color,6f,xy(values.lastIndex))
    }
}

@Composable internal fun Station(m:Monitor) {
    val p=m.now ?: return
    val a=LocalContext.current as Activity
    val prefs=m.prefs
    var awake by remember { mutableStateOf(false) }
    var shift by remember { mutableIntStateOf(0) }
    var tilt by remember { mutableFloatStateOf(.4f) }
    var compact by remember { mutableStateOf(prefs.getBoolean("compact",false)) }
    DisposableEffect(awake) {
        val flag=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if(awake) a.window.addFlags(flag)
        onDispose { if(awake) a.window.clearFlags(flag) }
    }
    LaunchedEffect(Unit) { while(true){delay(30000);shift=(shift+1)%6} }
    Panel("STATION  /  "+p.transport) {
        Toggle("Keep screen awake on this tab",awake){ awake=it }
        Toggle("Compact view",compact) { compact=it;prefs.edit().putBoolean("compact",it).apply() }
        Text("Rotate for landscape. Readings shift every 30 seconds to reduce static pixels.")
        Row(Modifier.fillMaxWidth().offset(shift.dp,(5-shift).dp)) {
            listOf("${p.battery}%\nCharge","${p.temp}°\nBattery","${p.free/1048576}\nMiB free").forEach {
                Text(it,modifier=Modifier.weight(1f),fontSize=19.sp,color=Color(0xff68edc3))
            }
        }
        if(!compact) {
            val bars=listOf(p.battery/100f,p.temp/60f,p.thermal/6f)
            Canvas(Modifier.fillMaxWidth().height(125.dp)) {
                val w=size.width/4.5f
                val d=Offset(w*.32f*tilt,-16f)
                fun face(c:Color,p1:Offset,p2:Offset,p3:Offset,p4:Offset) {
                    val path=androidx.compose.ui.graphics.Path()
                    listOf(p1,p2,p3,p4).forEachIndexed { i,v->if(i==0) path.moveTo(v.x,v.y) else path.lineTo(v.x,v.y) }
                    path.close();drawPath(path,c)
                }
                bars.forEachIndexed { i,v->
                    val left=Offset(w*(.25f+i*1.5f),size.height)
                    val right=left+Offset(w*.75f,0f)
                    val h=Offset(0f,-(size.height-24f)*v.coerceIn(.01f,1f))
                    val c=listOf(Color(0xff68edc3),Color(0xffffb569),Color(0xff86aeff))[i]
                    face(c,left,right,right+h,left+h)
                    face(c.copy(alpha=.55f),right,right+d,right+d+h,right+h)
                    face(c.copy(alpha=.8f),left+h,right+h,right+d+h,left+d+h)
                }
            }
            Text("Charge / 100%     Temp / 60 °C     Thermal / 6")
            Slider(tilt,{tilt=it})
            Text("Download · last 60 readings")
            Trace(m.history.map{it.first.toFloat()})
        }
    }
    Timeline(m)
}

@Composable internal fun Timeline(m:Monitor) {
    val raw=m.prefs.getString("series","").orEmpty()
    val data=remember(raw){points(raw)}
    var metric by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(-1) }
    var play by remember { mutableStateOf(false) }
    LaunchedEffect(play,data.size) {
        while(play && data.isNotEmpty()) {
            delay(800)
            if(index>=data.lastIndex) play=false else index++
        }
    }
    Panel("TIMELINE  /  ${data.size} READINGS") {
        Text("Save snapshots on Home or enable minute logging in Automation. The newest 1,440 samples stay on this device.")
        if(data.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("Charge","Heat","RAM","Wi-Fi").forEachIndexed { i,s->TextButton(onClick={metric=i}){Text(if(i==metric) "✓ $s" else s)} }
            }
            val shown=if(index in data.indices) index else data.lastIndex
            val v=data[shown]
            Trace(data.take(shown+1).takeLast(120).map { when(metric){0->it.charge.toFloat();1->it.temp;2->it.ram.toFloat();else->it.dbm.toFloat()} }.filter{metric!=3 || it<0})
            Text(Date(v.t).toString()+"\n${v.charge}% · ${v.temp} °C · ${v.ram} MiB · "+if(v.dbm<0) "${v.dbm} dBm" else "No RSSI")
            if(data.size>1) {
                Slider(shown.toFloat(),{play=false;index=it.toInt()},valueRange=0f..data.lastIndex.toFloat())
                TextButton(onClick={if(shown==data.lastIndex) index=0;play=!play}) { Text(if(play) "Pause" else "Play timeline") }
                val first=data.first()
                Text("Since first reading · ${v.charge-first.charge} charge points · ${v.ram-first.ram} MiB free RAM change")
            }
            Text(insight(data))
        }
    }
}

class HealthWidget:AppWidgetProvider() {
    override fun onUpdate(c:Context,m:AppWidgetManager,ids:IntArray) {
        val p=c.pulse()
        val views=RemoteViews(c.packageName,R.layout.health_widget)
        views.setTextViewText(R.id.reading,"SignalRadar Pro\n${p.battery}%  ·  ${p.temp} °C\n${p.transport}  ·  "+android.text.format.DateFormat.getTimeFormat(c).format(Date()))
        views.setOnClickPendingIntent(R.id.reading,PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE))
        m.updateAppWidget(ids,views)
    }
}
