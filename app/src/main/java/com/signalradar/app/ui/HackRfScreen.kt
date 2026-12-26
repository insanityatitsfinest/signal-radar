package com.signalradar.app.ui

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.scan.ageText
import com.signalradar.app.sdr.AutoGain
import com.signalradar.app.sdr.Bands
import com.signalradar.app.sdr.Chirp
import com.signalradar.app.sdr.Found
import com.signalradar.app.sdr.HackRfRadio
import com.signalradar.app.sdr.HackRfRadio.Link
import com.signalradar.app.sdr.HomeReading
import com.signalradar.app.sdr.Job
import com.signalradar.app.sdr.Look
import com.signalradar.app.sdr.Meaning
import com.signalradar.app.sdr.Picture
import com.signalradar.app.sdr.Span
import com.signalradar.app.sdr.Wait
import com.signalradar.app.sdr.chirpGuess
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** The way in, at the top of the Radar, Devices and Tools screens. */
@Composable
internal fun HackRfBanner(onClick: () -> Unit) {
    val state by HackRfRadio.state.collectAsState()
    val signals by HackRfRadio.signals.collectAsState()
    val look = signals.count { Meaning.of(it).interest >= 2 }
    Card(
        onClick = onClick, colors = CardDefaults.cardColors(containerColor = Color(0xFF55203F)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("HackRF One", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.text)
                Text(when {
                    state.link == Link.MISSING -> "Plug it in to hear what the phone can't"
                    state.link == Link.RUNNING && look > 0 -> "Listening. ${count(look, "signal")} worth a look"
                    state.link == Link.RUNNING -> "Listening. ${count(signals.size, "signal")} so far"
                    else -> "Plugged in. Tap to start listening"
                }, fontSize = 12.sp, color = Palette.text)
            }
            Text("›", fontSize = 22.sp, color = Palette.text)
        }
    }
}

private fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

/** Everything the HackRF screen shows, so tests can fill it in by hand. */
internal class HackRfShown(
    val state: HackRfRadio.State, val picture: Picture? = null, val signals: List<Found> = emptyList(), val home: HomeReading? = null,
    val chirps: List<Chirp> = emptyList(), val listened: Double = 0.0, val sensitivity: Int = AutoGain.NORMAL, val booster: Boolean = false, val easy: Boolean = false,
)

internal interface HackRfActions {
    fun allow() {}
    fun refresh() {}
    fun start(job: Job) {}
    fun stop() {}
    fun saveSpot() {}
    fun forgetSpot() {}
    fun checkVideo(id: Int) {}
    fun clear() {}
    fun set(sensitivity: Int, booster: Boolean, easy: Boolean) {}
}

private object Live : HackRfActions {
    override fun allow() = HackRfRadio.allow()
    override fun refresh() = HackRfRadio.refresh()
    override fun start(job: Job) = HackRfRadio.start(job)
    override fun stop() = HackRfRadio.stop()
    override fun saveSpot() = HackRfRadio.saveSpot()
    override fun forgetSpot() = HackRfRadio.forgetSpot()
    override fun checkVideo(id: Int) = HackRfRadio.checkVideo(id)
    override fun clear() = HackRfRadio.clear()
    override fun set(sensitivity: Int, booster: Boolean, easy: Boolean) {
        HackRfRadio.sensitivity.value = sensitivity; HackRfRadio.booster.value = booster; HackRfRadio.easy.value = easy
        HackRfRadio.restart()
    }
}

@Composable
internal fun HackRfScreen(signal: Int?, onBack: () -> Unit) {
    val state by HackRfRadio.state.collectAsState()
    val picture by HackRfRadio.picture.collectAsState()
    val signals by HackRfRadio.signals.collectAsState()
    val home by HackRfRadio.home.collectAsState()
    val chirps by HackRfRadio.chirps.collectAsState()
    val listened by HackRfRadio.listened.collectAsState()
    val sensitivity by HackRfRadio.sensitivity.collectAsState()
    val booster by HackRfRadio.booster.collectAsState()
    val easy by HackRfRadio.easy.collectAsState()
    HackRfView(HackRfShown(state, picture, signals, home, chirps, listened, sensitivity, booster, easy), Live, signal, onBack)
}

@Composable
internal fun HackRfView(s: HackRfShown, act: HackRfActions, signal: Int? = null, onBack: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(signal) }
    var short by rememberSaveable { mutableStateOf(false) }
    var look by rememberSaveable { mutableStateOf(Look.EVERYTHING) }
    var from by rememberSaveable { mutableStateOf("400") }
    var to by rememberSaveable { mutableStateOf("460") }
    var place by rememberSaveable { mutableStateOf(Wait.M315) }
    val own = from.toIntOrNull()?.let { a -> to.toIntOrNull()?.takeIf { it > a && a < 6000 }?.let { Span.around(a, it) } }
    val spans = if (look == Look.CUSTOM) listOfNotNull(own) else look.spans
    val running = s.state.link == Link.RUNNING
    // The HackRF rests when the screen goes off, so keep it on while this screen is listening.
    val window = LocalView.current
    DisposableEffect(running) { window.keepScreenOn = running; onDispose { window.keepScreenOn = false } }
    val lookJob = Job.Look(spans.ifEmpty { Look.EVERYTHING.spans })

    // Remembered, so the page stays when the signal goes quiet and drops off the list.
    var chosen by remember { mutableStateOf<Found?>(null) }
    s.signals.firstOrNull { it.id == open }?.let { chosen = it }
    val f = chosen?.takeIf { it.id == open }
    val leave = {
        if (s.state.job is Job.Home) act.start(lookJob)
        if (signal != null && open == signal) onBack() else open = null
    }
    BackHandler { if (open != null) leave() else onBack() }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow { if (open != null) leave() else onBack() }
            Column {
                Text(if (f != null) f.place else "HackRF One", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.hackrf)
                Text(when (s.state.link) {
                    Link.MISSING -> "Not plugged in"
                    Link.NEEDS_YES -> "Plugged in, waiting for your OK"
                    Link.READY -> "Plugged in"
                    Link.RUNNING -> "Listening. It never transmits"
                }, fontSize = 13.sp, color = Palette.muted)
            }
        }
        s.state.note?.let { InfoCard("Heads up", it, Palette.amber) }
        if (open != null) {
            if (f == null) InfoCard("Gone quiet", "This signal hasn't been heard for a while.") else SignalPage(f, s, act)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().testTag("hackrf"), contentPadding = PaddingValues(bottom = 24.dp)) {
            when (s.state.link) {
                Link.MISSING -> { item { PlugIn(act) } }
                Link.NEEDS_YES -> item {
                    Panel {
                        Text("Android asks before an app may use a USB device.", fontSize = 13.sp)
                        Button(onClick = act::allow) { Text("Allow") }
                    }
                }
                else -> {
                    item {
                        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = !short, onClick = { if (short) { short = false; if (running) act.start(lookJob) } }, label = { Text("Look around") })
                            FilterChip(selected = short, onClick = { if (!short) { short = true; if (running) act.start(Job.Listen(place)) } }, label = { Text("Wait for short signals") })
                        }
                    }
                    if (short) chirpItems(s, act, place) { place = it; if (running) act.start(Job.Listen(it)) }
                    else {
                        item {
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Look.entries.forEach { l -> FilterChip(selected = look == l, onClick = {
                                    look = l
                                    if (running && l != Look.CUSTOM) act.start(Job.Look(l.spans))
                                }, label = { Text(l.label) }) }
                            }
                            Text(look.about, fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp))
                            if (look == Look.CUSTOM) Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val digits = KeyboardOptions(keyboardType = KeyboardType.Number)
                                OutlinedTextField(from, { from = it.filter(Char::isDigit).take(4) }, label = { Text("From MHz") }, singleLine = true, keyboardOptions = digits, modifier = Modifier.weight(1f))
                                OutlinedTextField(to, { to = it.filter(Char::isDigit).take(4) }, label = { Text("To MHz") }, singleLine = true, keyboardOptions = digits, modifier = Modifier.weight(1f))
                            }
                            StartStop(running, look != Look.CUSTOM || own != null, { act.start(lookJob) }, act::stop, changed = running && (s.state.job as? Job.Look)?.spans != lookJob.spans)
                        }
                        lookItems(s, act) { chosen = it; open = it.id }
                    }
                    item { Options(s, act) }
                }
            }
            item { Limits() }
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
private fun PlugIn(act: HackRfActions) = Panel {
    Text("Plug in your HackRF One", fontWeight = FontWeight.Bold)
    Text("1. Screw an antenna onto the ANTENNA socket.", fontSize = 13.sp)
    Text("2. Connect it to the phone with a USB-C data cable or adapter.", fontSize = 13.sp)
    Text("3. When Android asks, let Signal Radar use it.", fontSize = 13.sp)
    Text("Nothing happens on a OnePlus? Search the phone's Settings for OTG and turn it on. It turns itself off again after about 10 minutes without a device.", fontSize = 13.sp, color = Palette.amber)
    Text("The HackRF runs on the phone's battery and both get warm. It doesn't need root.", fontSize = 12.sp, color = Palette.muted)
    OutlinedButton(onClick = act::refresh) { Text("Check again") }
}

@Composable
private fun StartStop(running: Boolean, able: Boolean, start: () -> Unit, stop: () -> Unit, changed: Boolean = false) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!running) Button(enabled = able, onClick = start, modifier = Modifier.fillMaxWidth()) { Text("Start listening") }
        else {
            if (changed) Button(enabled = able, onClick = start) { Text("Look here") }
            Button(onClick = stop, colors = ButtonDefaults.buttonColors(containerColor = Palette.surface2, contentColor = Palette.text)) { Text("Stop") }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.lookItems(s: HackRfShown, act: HackRfActions, open: (Found) -> Unit) {
    val running = s.state.link == Link.RUNNING
    val meant = s.signals.map { it to Meaning.of(it) }.sortedWith(compareByDescending<Pair<Found, Meaning>> { it.second.interest }.thenByDescending { it.first.than ?: 0f }.thenByDescending { it.first.over })
    val (look, rest) = meant.partition { it.second.interest >= 1 }
    s.picture?.let { p -> item(key = "plot") { SpectrumPlot(p, s.signals, open) } }
    if (running && s.picture == null) item { Text("Warming up…", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.padding(16.dp)) }
    if (running || s.state.spotAt != null) item(key = "spot") {
        Panel {
            Text("Compare two places", fontWeight = FontWeight.SemiBold)
            val at = s.state.spotAt
            Text(if (at == null) "Save what's on the air outside or in another room, then walk into the room you want to check. Whatever is much stronger here stands out."
                else "Compared with the place you saved ${ageText(System.currentTimeMillis() - at)}. Use the same range and antenna.", fontSize = 13.sp, color = Palette.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) OutlinedButton(onClick = act::saveSpot) { Text(if (at == null) "Save this place" else "Save again") }
                if (at != null) TextButton(onClick = act::forgetSpot) { Text("Forget it") }
            }
        }
    }
    if (look.isNotEmpty()) {
        item { SectionTitle("Worth a look (${look.size})") }
        items(look, key = { "l${it.first.id}" }) { (f, m) -> SignalRow(f, m) { open(f) } }
    }
    if (rest.isNotEmpty()) {
        item { SectionTitle("Everything else (${rest.size})") }
        items(rest.take(150), key = { "r${it.first.id}" }) { (f, m) -> SignalRow(f, m) { open(f) } }
        item { TextButton(onClick = act::clear, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clear the list") } }
    }
    if (running && s.picture != null && meant.isEmpty()) item { Text("Nothing stands out yet. Is the antenna on?", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.padding(16.dp)) }
}

@Composable
private fun SignalRow(f: Found, m: Meaning, onClick: () -> Unit) {
    val color = when { m.interest >= 3 -> Palette.red; m.interest == 2 -> Palette.amber; else -> Palette.hackrf }
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = Palette.surface), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.place, fontWeight = FontWeight.Bold, color = color)
                Text(m.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text((if (f.steady) "On all the time" else "Comes and goes") + ", ${Bands.width(f.widthHz)} wide" + quiet(f), fontSize = 12.sp, color = Palette.muted)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${f.over.toInt()} dB", fontWeight = FontWeight.Bold, color = color)
                f.than?.let { if (it >= 6) Text("+${it.toInt()} here", fontSize = 12.sp, color = Palette.amber) }
            }
        }
    }
}

private fun quiet(f: Found): String { val s = System.currentTimeMillis() - f.lastSeen; return if (s > 5_000) ", last heard ${ageText(s)}" else "" }

@Composable
private fun SignalPage(f: Found, s: HackRfShown, act: HackRfActions) {
    val m = Meaning.of(f)
    val walking = s.state.job is Job.Home
    var beep by remember { mutableStateOf(false) }
    val level = rememberUpdatedState(if (walking) s.home?.now else null)
    val tone = remember { try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (_: Exception) { null } }
    DisposableEffect(Unit) { onDispose { tone?.release() } }
    val foreground = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    LaunchedEffect(beep, foreground) {
        while (beep && foreground && isActive) {
            val v = level.value
            if (v == null || v < 3) { delay(300); continue }
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
            delay((1300 - 1220 * (v / 70f).coerceIn(0f, 1f)).toLong())
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Panel {
                Text(m.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (m.interest >= 3) Palette.red else Palette.text)
                Text((if (m.certain || m.interest == 0) "" else "A guess: ") + m.text, fontSize = 13.sp)
                if (m.interest in 1..2) Text(f.band.about, fontSize = 12.sp, color = Palette.muted)
            }
        }
        item {
            Panel {
                Text("Walk towards it", fontWeight = FontWeight.SemiBold)
                val h = s.home?.takeIf { walking }
                if (!walking) {
                    Text("Shows how strong this one signal is, live. It gets stronger as you get closer.", fontSize = 13.sp, color = Palette.muted)
                    Button(enabled = s.state.link == Link.RUNNING || s.state.link == Link.READY, onClick = { act.start(Job.Home(f.hz, f.widthHz)) }) { Text("Start") }
                } else {
                    val v = h?.now
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(if (v == null) "…" else "${v.toInt()}", fontSize = 52.sp, fontWeight = FontWeight.Bold, color = Palette.hackrf)
                        Text(" dB over the background", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.padding(bottom = 10.dp))
                    }
                    LinearProgressIndicator(progress = { ((v ?: 0f) / 80f).coerceIn(0f, 1f) }, color = Palette.hackrf, trackColor = Palette.hackrf.copy(alpha = 0.15f), modifier = Modifier.fillMaxWidth().height(10.dp))
                    val l = h?.history.orEmpty()
                    val change = if (l.size < 40) 0f else (l.takeLast(15).average() - l.dropLast(15).takeLast(25).average()).toFloat()
                    Text(when { change > 2 -> "▲ Getting warmer"; change < -2 -> "▼ Getting colder"; else -> "● Holding steady" },
                        color = when { change > 2 -> Palette.green; change < -2 -> Palette.red; else -> Palette.muted }, fontWeight = FontWeight.SemiBold)
                    Canvas(Modifier.fillMaxWidth().height(60.dp)) {
                        if (l.size < 2) return@Canvas
                        val p = Path()
                        l.forEachIndexed { i, y -> val x = size.width * i / (l.size - 1); val yy = size.height * (1 - (y / 80f).coerceIn(0f, 1f)); if (i == 0) p.moveTo(x, yy) else p.lineTo(x, yy) }
                        drawPath(p, Palette.hackrf, style = Stroke(3f))
                    }
                    Text("Strongest so far: ${h?.best?.toInt() ?: 0} dB", fontSize = 12.sp, color = Palette.muted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Beep faster as it gets stronger", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(checked = beep, onCheckedChange = { beep = it })
                    }
                    Text("For a direction, hold the HackRF against your chest and turn around slowly. It's weakest when your body is in the way.", fontSize = 12.sp, color = Palette.muted)
                    if (h?.turnedDown == true) Text("Very strong, so the sensitivity was turned down. The numbers still compare.", fontSize = 12.sp, color = Palette.amber)
                }
            }
        }
        item {
            Panel {
                Text("What the HackRF hears", fontWeight = FontWeight.SemiBold)
                Fact("Frequency", f.place); Fact("Width", Bands.width(f.widthHz))
                Fact("Strength", String.format(Locale.US, "%.0f dB over the background", f.over))
                Fact("How often", if (f.steady) "All the time" else "About ${(f.presence * 100).toInt().coerceAtLeast(1)}% of the time")
                f.than?.let { Fact("Than your saved place", String.format(Locale.US, if (it >= 0) "%.0f dB stronger" else "%.0f dB weaker", kotlin.math.abs(it))) }
                Fact("First heard", ageText(System.currentTimeMillis() - f.firstSeen)); Fact("Last heard", ageText(System.currentTimeMillis() - f.lastSeen))
                Fact("Analog video", f.video?.label ?: "Not checked")
                if (s.state.job is Job.Look) OutlinedButton(onClick = { act.checkVideo(f.id) }) { Text(if (f.video == null) "Check for analog video" else "Check again") }
            }
        }
        item {
            Panel {
                Text("Is it real?", fontWeight = FontWeight.SemiBold)
                Text("Unscrew the antenna for a moment. A real signal drops a lot. If this one stays just as strong, it's noise from the HackRF or the phone itself.", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Fact(name: String, value: String) = Row { Text(name, fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(1f)); Text(value, fontSize = 13.sp) }

/** Strength over frequency on top, the last minute or so below it. Tap a peak to open it. */
@Composable
private fun SpectrumPlot(p: Picture, signals: List<Found>, open: (Found) -> Unit) {
    val n = p.hz.size
    val rows = 60
    val past = remember(n, p.hz.first(), p.hz.last()) { IntArray(n * rows) }
    val bitmap = remember(n, p.hz.first(), p.hz.last()) { android.graphics.Bitmap.createBitmap(n, rows, android.graphics.Bitmap.Config.ARGB_8888) }
    val image = remember(p) {
        System.arraycopy(past, 0, past, n, n * (rows - 1))
        for (i in 0 until n) {
            val v = ((p.now[i] - p.floor[i] - 3f) / 35f).coerceIn(0f, 1f)
            past[i] = android.graphics.Color.rgb((20 + 235 * v).toInt(), (12 + 180 * v * v).toInt(), (30 + 150 * v).toInt())
        }
        bitmap.setPixels(past, 0, n, 0, 0, n, rows)
        bitmap.asImageBitmap()
    }
    val shown = rememberUpdatedState(p); val list = rememberUpdatedState(signals); val go = rememberUpdatedState(open)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(210.dp).testTag("spectrum").pointerInput(Unit) {
            detectTapGestures { tap ->
                val q = shown.value; val c = (tap.x / size.width * q.hz.size).toInt().coerceIn(0, q.hz.size - 1)
                val a = q.hz[(c - 12).coerceAtLeast(0)]; val b = q.hz[(c + 12).coerceAtMost(q.hz.size - 1)]
                list.value.filter { it.hz in minOf(a, b)..maxOf(a, b) }.maxByOrNull { it.over }?.let { go.value(it) }
            }
        }) {
            val top = size.height * 0.68f
            drawRect(Color(0xFF06120C), size = size)
            val low = p.floor.filter { it > -190 }.minOrNull() ?: -110f
            val high = maxOf(low + 45f, (p.most.maxOrNull() ?: low) + 4f)
            fun y(v: Float) = top * (1 - ((v - low + 4f) / (high - low + 4f)).coerceIn(0f, 1f))
            fun x(i: Int) = size.width * (i + 0.5f) / n
            val most = Path().apply { moveTo(0f, top); for (i in 0 until n) lineTo(x(i), y(p.most[i])); lineTo(size.width, top); close() }
            drawPath(most, Palette.hackrf.copy(alpha = 0.22f))
            val now = Path().apply { for (i in 0 until n) if (i == 0) moveTo(x(i), y(p.now[i])) else lineTo(x(i), y(p.now[i])) }
            drawPath(now, Palette.hackrf, style = Stroke(2f))
            for (f in signals) if (Meaning.of(f).interest >= 2) {
                val i = p.hz.indices.minByOrNull { kotlin.math.abs(p.hz[it] - f.hz) } ?: continue
                if (kotlin.math.abs(p.hz[i] - f.hz) < 20_000_000) drawCircle(if (f.isVideo) Palette.red else Palette.amber, 7f, Offset(x(i), (y(p.most[i]) - 12f).coerceAtLeast(8f)))
            }
            drawImage(image, dstOffset = IntOffset(0, top.toInt() + 2), dstSize = IntSize(size.width.toInt(), (size.height - top).toInt() - 2))
            for (c in p.cuts) drawLine(Palette.text.copy(alpha = 0.5f), Offset(size.width * c / n, 0f), Offset(size.width * c / n, size.height), 2f)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val marks = if (p.cuts.isEmpty()) listOf(0, n / 2, n - 1) else (listOf(0) + p.cuts)
            marks.forEach { Text(axis(p.hz[it]), fontSize = 10.sp, color = Palette.muted) }
        }
        Text("Bright line: now. Shaded: strongest lately. Below: the last moments, newest on top. Tap a peak to open it.", fontSize = 11.sp, color = Palette.muted)
    }
}

private fun axis(hz: Long) = if (hz >= 1_000_000_000) String.format(Locale.US, "%.2f GHz", hz / 1e9) else "${Math.round(hz / 1e6)} MHz"

private fun androidx.compose.foundation.lazy.LazyListScope.chirpItems(s: HackRfShown, act: HackRfActions, place: Wait, pick: (Wait) -> Unit) {
    val running = s.state.link == Link.RUNNING
    item {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Wait.entries.forEach { w -> FilterChip(selected = place == w, onClick = { pick(w) }, label = { Text(w.label) }) }
        }
        Text(place.about, fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp))
        StartStop(running, true, { act.start(Job.Listen(place)) }, act::stop)
        if (running) Text("Listened for ${s.listened.toInt()} s. ${count(s.chirps.size, "short signal")}.", fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        Text("Notes when, where, how long and how strong. What was sent isn't read or kept, so it can't copy a key.", fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    items(s.chirps, key = { "c${it.at}-${it.hz}" }) { c ->
        Panel {
            Row {
                Column(Modifier.weight(1f)) {
                    Text(Bands.frequency(c.hz), fontWeight = FontWeight.Bold, color = Palette.hackrf)
                    Text(chirpGuess(c), fontSize = 13.sp)
                    Text(String.format(Locale.US, "%s long%s, %s wide", length(c.lasted), if (c.times > 1) ", ${c.times} times in ${length(c.until - c.at)}" else "", Bands.width(c.widthHz)), fontSize = 12.sp, color = Palette.muted)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${c.over.toInt()} dB", fontWeight = FontWeight.Bold, color = Palette.hackrf)
                    Text(ageText(((s.listened - c.until) * 1000).toLong().coerceAtLeast(0)), fontSize = 12.sp, color = Palette.muted)
                }
            }
        }
    }
}

private fun length(s: Double) = if (s < 1) String.format(Locale.US, if (s < 0.01) "%.1f ms" else "%.0f ms", s * 1000) else String.format(Locale.US, "%.1f s", s)

@Composable
private fun Options(s: HackRfShown, act: HackRfActions) = Panel {
    Text("Sensitivity", fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Low" to AutoGain.LOW, "Normal" to AutoGain.NORMAL, "High" to AutoGain.HIGH).forEach { (label, v) ->
            FilterChip(selected = s.sensitivity == v, onClick = { act.set(v, s.booster, s.easy) }, label = { Text(label) })
        }
    }
    Text("Too high next to a strong transmitter makes up signals that aren't there. The app turns it down when that happens.", fontSize = 12.sp, color = Palette.muted)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Extra booster", fontWeight = FontWeight.SemiBold)
            Text("For faint signals. Leave it off near strong transmitters, since they can damage it.", fontSize = 12.sp, color = Palette.muted)
        }
        Switch(checked = s.booster, onCheckedChange = { act.set(s.sensitivity, it, s.easy) }, modifier = Modifier.testTag("booster"))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Easy on the battery", fontWeight = FontWeight.SemiBold)
            Text("Looks around for 3 seconds, then rests for 5.", fontSize = 12.sp, color = Palette.muted)
        }
        Switch(checked = s.easy, onCheckedChange = { act.set(s.sensitivity, s.booster, it) }, modifier = Modifier.testTag("easy"))
    }
}

@Composable
private fun Limits() {
    Column {
        SectionTitle("What it can find")
        Panel {
            Text("• Analog wireless cameras and video senders, recognised by their line rhythm.", fontSize = 13.sp)
            Text("• Anything transmitting from 1 MHz to 6 GHz: where it is on the dial, how strong, and what usually lives there.", fontSize = 13.sp)
            Text("• What's much stronger here than in another place.", fontSize = 13.sp)
            Text("• Short chirps from remotes, tire sensors, alarm sensors and weather stations.", fontSize = 13.sp)
        }
        SectionTitle("What it can't")
        Panel {
            Text("• Cameras that don't transmit, like ones with a memory card. Use the lens finder.", fontSize = 13.sp)
            Text("• Tell one Wi-Fi or Bluetooth gadget from another. The phone's own scan does that better.", fontSize = 13.sp)
            Text("• Say how far away something is. Stronger usually means closer, but walls change it a lot.", fontSize = 13.sp)
            Text("• Play sound, show pictures or read messages. It only measures, and it never transmits.", fontSize = 13.sp)
        }
        Text("Bands are for the United States. What a signal is, apart from analog video, is a guess from its place and shape.", fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
    }
}
