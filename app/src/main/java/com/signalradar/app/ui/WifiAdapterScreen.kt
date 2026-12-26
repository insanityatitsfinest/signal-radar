package com.signalradar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.wifi.AirMap
import com.signalradar.app.wifi.WifiAdapters
import com.signalradar.app.wifi.WifiRadio
import com.signalradar.app.wifi.WifiRadio.Band
import com.signalradar.app.wifi.WifiRadio.Link

/** The way in. Always on the Tools screen; on the others only once an adapter is plugged in. */
@Composable
internal fun WifiAdapterBanner(always: Boolean, onClick: () -> Unit) {
    val state by WifiRadio.state.collectAsState()
    val tick by WifiRadio.tick.collectAsState()
    if (!always && state.link == Link.MISSING) return
    val count = remember(tick) { WifiRadio.air.read { nets.size to users.size } }
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = Color(0xFF123F5C)), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("USB Wi-Fi adapter", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.text)
                Text(when (state.link) {
                    Link.MISSING -> "Plug one in to hear Wi-Fi gadgets the phone can't show"
                    Link.CANT -> "Plugged in, but the app can't use this one"
                    Link.RUNNING -> "Listening. ${count.first} access points and ${count.second} gadgets so far"
                    else -> "Plugged in. Tap to start listening"
                }, fontSize = 12.sp, color = Palette.text)
            }
            Text("›", fontSize = 22.sp, color = Palette.text)
        }
    }
}

internal interface WifiAdapterActions {
    fun allow() {}
    fun refresh() {}
    fun start() {}
    fun stop() {}
    fun clear() {}
    fun band(b: Band) {}
}

private object LiveAdapter : WifiAdapterActions {
    override fun allow() = WifiRadio.allow()
    override fun refresh() = WifiRadio.refresh()
    override fun start() = WifiRadio.start()
    override fun stop() = WifiRadio.stop()
    override fun clear() = WifiRadio.clear()
    override fun band(b: Band) { WifiRadio.band.value = b }
}

@Composable
internal fun WifiAdapterScreen(open: (String) -> Unit, onBack: () -> Unit) {
    val state by WifiRadio.state.collectAsState()
    val tick by WifiRadio.tick.collectAsState()
    val band by WifiRadio.band.collectAsState()
    WifiAdapterView(state, WifiRadio.air, tick, band, LiveAdapter, open, onBack)
}

/** [open] gets the address of what was tapped. */
@Composable
internal fun WifiAdapterView(s: WifiRadio.State, air: AirMap, tick: Long, band: Band, act: WifiAdapterActions, open: (String) -> Unit, onBack: () -> Unit) {
    var terms by rememberSaveable { mutableStateOf(false) }
    val running = s.link == Link.RUNNING
    // It rests when the screen goes off, so keep the screen on while it's listening.
    val window = LocalView.current
    DisposableEffect(running) { window.keepScreenOn = running; onDispose { window.keepScreenOn = false } }
    BackHandler { if (terms) terms = false else onBack() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow { if (terms) terms = false else onBack() }
            Column {
                Text(if (terms) "Licences" else "USB Wi-Fi adapter", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.wifi)
                if (!terms) Text(when (s.link) {
                    Link.MISSING -> "Not plugged in"
                    Link.CANT -> "Plugged in, but the app can't use it"
                    Link.NEEDS_YES -> "Plugged in, waiting for your OK"
                    Link.READY -> "Plugged in"
                    Link.RUNNING -> "Only listening. It never sends"
                }, fontSize = 13.sp, color = Palette.muted)
            }
        }
        if (terms) { Terms(); return@Column }
        LazyColumn(Modifier.fillMaxSize().testTag("adapter"), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (s.link != Link.MISSING) item {
                Panel {
                    Text(s.name, fontWeight = FontWeight.Bold)
                    s.chip?.let { Text("Chip: $it", fontSize = 13.sp, color = Palette.muted) }
                    if (s.link == Link.CANT) Text(s.note ?: "The app can't use it.", fontSize = 13.sp, color = Palette.amber)
                }
            }
            if (s.link != Link.CANT) s.note?.let { item { InfoCard("Heads up", it, Palette.amber) } }
            when (s.link) {
                Link.MISSING, Link.CANT -> item { PlugIn(act) }
                Link.NEEDS_YES -> item {
                    Panel {
                        Text("Android asks before an app may use a USB device.", fontSize = 13.sp)
                        Button(onClick = act::allow) { Text("Allow") }
                    }
                }
                else -> item {
                    if (s.hasHigh) Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Band.entries.forEach { b -> FilterChip(selected = band == b, onClick = { act.band(b) }, label = { Text(b.label) }) }
                    }
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        if (!running) Button(onClick = act::start, modifier = Modifier.fillMaxWidth()) { Text("Start listening") }
                        else Button(onClick = act::stop, colors = ButtonDefaults.buttonColors(containerColor = Palette.surface2, contentColor = Palette.text)) { Text("Stop") }
                    }
                }
            }
            if (running || air.heard > 0) item {
                AirLists(air, tick, open) {
                    Panel {
                        Row { Text("Frames heard", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(1f)); Text("%,d".format(java.util.Locale.US, air.heard), fontSize = 13.sp) }
                        if (running) Row { Text("Channel now", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(1f)); Text(if (s.starting) "Starting the adapter…" else s.channel?.toString() ?: "…", fontSize = 13.sp) }
                        Text("They're on the radar and in Devices too, marked USB Wi-Fi.", fontSize = 12.sp, color = Palette.muted)
                        if (!running) TextButton(onClick = act::clear) { Text("Clear") }
                    }
                }
            }
            item { Limits { terms = true } }
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

@Composable
private fun PlugIn(act: WifiAdapterActions) = Panel {
    Text("Plug in an adapter", fontWeight = FontWeight.Bold)
    Text("1. Connect it to the phone with a USB-C adapter or cable that carries data.", fontSize = 13.sp)
    Text("2. When Android asks, let Signal Radar use it.", fontSize = 13.sp)
    Text("Works with these chips: ${WifiAdapters.WORKS_WITH}. The chip is often in the shop's description. Others are recognised, but can't be used.", fontSize = 13.sp)
    Text("Nothing happens on a OnePlus? Search the phone's Settings for OTG and turn it on. It turns itself off again after about 10 minutes without a device.", fontSize = 13.sp, color = Palette.amber)
    Text("It runs on the phone's battery. If it keeps dropping out, use a USB hub with its own power.", fontSize = 12.sp, color = Palette.muted)
    OutlinedButton(onClick = act::refresh) { Text("Check again") }
}

@Composable
private fun Limits(terms: () -> Unit) {
    Column {
        SectionTitle("What it can find")
        Panel {
            Text("• Access points, hidden ones too, on every 2.4 and 5 GHz channel the adapter knows.", fontSize = 13.sp)
            Text("• Gadgets using them, like a camera that's busy on somebody's Wi-Fi. A normal scan never shows those.", fontSize = 13.sp)
            Text("• The network names that gadgets call out for.", fontSize = 13.sp)
            Text("• Somebody forcing gadgets off Wi-Fi.", fontSize = 13.sp)
        }
        SectionTitle("What it can't")
        Panel {
            Text("• Hear everything at once. It goes from channel to channel, so a round takes about 10 seconds.", fontSize = 13.sp)
            Text("• Notice a gadget that stays silent, or a camera that only saves to a memory card. Use the lens finder.", fontSize = 13.sp)
            Text("• Read what anyone sends. It only looks at who is talking and how strong, and keeps none of the rest.", fontSize = 13.sp)
        }
        TextButton(onClick = terms, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Licences") }
    }
}

@Composable
private fun Terms() {
    val text = remember { WifiAdapters::class.java.getResourceAsStream("/wifi/LICENSE.txt")?.use { it.readBytes().decodeToString() }.orEmpty().split("\n\n") }
    LazyColumn(Modifier.fillMaxSize().testTag("terms"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(text.size) { Text(text[it], fontSize = 11.sp, color = Palette.muted) }
    }
}
