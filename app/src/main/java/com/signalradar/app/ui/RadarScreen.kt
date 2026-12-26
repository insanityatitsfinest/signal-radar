package com.signalradar.app.ui

import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.data.liveRadio
import com.signalradar.app.edition.Edition
import com.signalradar.app.scan.CRUISER_CATEGORY
import com.signalradar.app.scan.Confidence
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Heading
import com.signalradar.app.scan.Rssi
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

private val RANGES = listOf(5.0, 10.0, 25.0, 50.0, 100.0, 500.0, 2000.0)

/** Rings at round distances for each range, so labels read 1 m, 2 m, 5 m… instead of 1.3 m, 4.1 m. */
private val RINGS = mapOf(
    5.0 to listOf(1.0, 2.0, 3.0, 5.0),
    10.0 to listOf(1.0, 2.0, 5.0, 10.0),
    25.0 to listOf(2.0, 5.0, 10.0, 25.0),
    50.0 to listOf(5.0, 10.0, 25.0, 50.0),
    100.0 to listOf(10.0, 25.0, 50.0, 100.0),
    500.0 to listOf(25.0, 100.0, 250.0, 500.0),
    2000.0 to listOf(100.0, 500.0, 1000.0, 2000.0),
)

/** Smallest range that fits most nearby radio devices (map cameras only count when nothing else is shown). */
private fun autoRange(list: List<Device>): Double {
    val radio = list.filter { it.geoDistanceM == null }.mapNotNull { it.freshDistanceM }
    val pick = (radio.ifEmpty { list.mapNotNull { it.freshDistanceM } }).sorted()
    if (pick.isEmpty()) return 25.0
    val p80 = pick[((pick.size - 1) * 0.8).toInt()]
    return RANGES.firstOrNull { it >= p80 } ?: RANGES.last()
}

internal data class Blip(val d: Device, val pos: Offset, val beyond: Boolean, val directional: Boolean)

/** Log scale so devices at 1 m and 40 m both stay readable. */
private fun radiusFrac(dist: Double, range: Double) = (ln(1 + dist) / ln(1 + range)).toFloat()

private fun hashAngle(key: String): Float = ((key.hashCode() * -1640531527) ushr 8) * (360f / 16777216f)

private fun layout(list: List<Device>, heading: Float, range: Double, cx: Float, cy: Float, radius: Float): List<Blip> =
    list.mapNotNull { d ->
        val dist = d.freshDistanceM ?: return@mapNotNull null
        val trueBearing = d.geoBearingDeg?.toFloat() ?: d.bearingAtTime(System.currentTimeMillis())
        val angle = if (trueBearing != null) trueBearing - heading else hashAngle(d.key)
        val frac = radiusFrac(dist, range)
        val r = radius * frac.coerceAtMost(1f)
        val rad = Math.toRadians(angle.toDouble())
        Blip(d, Offset(cx + r * sin(rad).toFloat(), cy - r * cos(rad).toFloat()), frac > 1f, trueBearing != null)
    }

/** A frame only changes geometry on a new snapshot, bearing, size, range or age tick. */
internal class RadarLayout {
    private var previous: List<Device>? = null
    private var angle = 0f
    private var scale = 0.0
    private var width = 0f
    private var height = 0f
    private var indoor = false
    private var tick = -1L
    private var result = emptyList<Blip>()

    fun frame(list: List<Device>, heading: Float, range: Double, w: Float, h: Float,
              indoors: Boolean, halfSecond: Long): List<Blip> {
        if (list === previous && angle == heading && scale == range && width == w &&
            height == h && indoor == indoors && tick == halfSecond) return result
        previous = list
        angle = heading
        scale = range
        width = w
        height = h
        indoor = indoors
        tick = halfSecond
        result = layout(list, heading, range, w / 2, h / 2, minOf(w, h) / 2f - 24f)
            .sortedBy { it.d.hasThreat(Confidence.MEDIUM) }
        return result
    }
}

@Composable
fun RadarScreen(devices: List<Device>, onOpen: (String) -> Unit, openHistory: () -> Unit = {}, openGatt: () -> Unit = {}, openExtra: () -> Unit = {}, openHackRf: () -> Unit = {}, openAdapter: () -> Unit = {}) {
    val heading by Heading.deg.collectAsState()
    val status by ScanEngine.status.collectAsState()
    val indoors by ScanEngine.indoors.collectAsState()
    var rangeIdx by rememberSaveable { mutableIntStateOf(-1) } // -1 = Auto
    var showBle by rememberSaveable { mutableStateOf(true) }
    var showBt by rememberSaveable { mutableStateOf(true) }
    var showWifi by rememberSaveable { mutableStateOf(true) }
    var showAlpr by rememberSaveable { mutableStateOf(true) }
    var showPineapple by rememberSaveable { mutableStateOf(true) }
    var showCruisers by rememberSaveable { mutableStateOf(true) }
    var threatsOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val profile by ScanEngine.profile.collectAsState()
    val trust by ScanEngine.trusted.collectAsState()
    var segment by rememberSaveable(profile) { mutableStateOf<String?>(null) }
    var view by rememberSaveable(stateSaver = ViewportSaver) { mutableStateOf(Viewport()) }
    val geometry = remember { RadarLayout() }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(500)
            now = System.currentTimeMillis()
        }
    }

    val active = remember(devices, now) { devices.filter { it.liveRadio() } }
    val groups = remember(active, trust) { active.groupBy {
        when {
            it.key in trust -> "Trusted"
            it.hasThreat(Confidence.MEDIUM) -> "Review"
            else -> "Other"
        }
    } }
    val shown = remember(devices, now, groups, segment, showBle, showBt, showWifi, showAlpr, showPineapple, showCruisers, threatsOnly) {
        (segment?.let { groups[it].orEmpty() } ?: devices).filter { d ->
        val isCruiser = d.category == CRUISER_CATEGORY
        val srcOk = when (d.source) {
            Source.BLE -> showBle
            Source.CLASSIC -> showBt
            Source.WIFI, Source.ADAPTER -> showWifi
            Source.ALPR -> showAlpr
            Source.PINEAPPLE, Source.MONITOR -> showPineapple
            Source.LAN, Source.HACKRF -> false // no distance to put them at
        }
        val fresh = d.source == Source.ALPR || !d.isStale
        val cruiserOk = !isCruiser || showCruisers
        srcOk && fresh && cruiserOk && (!threatsOnly || d.hasThreat(Confidence.MEDIUM) || isCruiser)
    }.sortedByDescending { if (it.category == CRUISER_CATEGORY) 1000f else (it.smoothRssi ?: -50f) }
    }

    // Auto range only grows right away; it shrinks once things are well inside, so the rings don't flicker.
    var autoR by rememberSaveable { mutableStateOf(25.0) }
    val target = remember(shown, indoors, now) { autoRange(shown) }
    LaunchedEffect(target, view.zoom == 1f) {
        if (view.zoom > 1f) return@LaunchedEffect
        if (target > autoR || target * 2.5 < autoR) autoR = target
    }
    val range = if (rangeIdx in RANGES.indices) RANGES[rangeIdx] else autoR

    val sweepT = rememberInfiniteTransition(label = "sweep")
    val sweep by sweepT.animateFloat(0f, 360f, infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "sweepAngle")
    val pulse by sweepT.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")

    var pixels by remember { mutableStateOf(IntSize.Zero) }
    var picker by remember { mutableStateOf<List<Device>?>(null) }
    val density = LocalDensity.current.density
    val middle = Offset(pixels.width / 2f, pixels.height / 2f)
    val frame = remember(shown, heading, range, pixels, indoors, now) {
        if (pixels.width < 50) emptyList() else geometry.frame(shown, heading, range, pixels.width.toFloat(), pixels.height.toFloat(), indoors, now / 500L)
    }
    val countPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 11f * density }
    }

    val labelPaint = remember(density) {
        Paint().apply { isAntiAlias = true; textSize = 10f * density; color = Palette.text.toArgb(); typeface = Typeface.DEFAULT }
    }
    val ringPaint = remember {
        Paint().apply { isAntiAlias = true; textSize = 26f; color = Palette.green.copy(alpha = 0.7f).toArgb() }
    }
    val northPaint = remember {
        Paint().apply { isAntiAlias = true; textSize = 34f; color = Palette.red.toArgb(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    }

    val rings = remember(range) { RINGS[range] ?: listOf(range / 4, range / 2, range * 3 / 4, range) }
    val ringLabels = remember(rings, view, middle, range) {
        val center = middle + view.pan
        val radius = (minOf(middle.x, middle.y) - 24f) * view.zoom
        rings.map { meters ->
            val distance = radius * radiusFrac(meters, range)
            val x = center.x - 0.7071f * distance
            val y = center.y - 0.7071f * distance
            val label = Rssi.formatRound(meters)
            val width = ringPaint.measureText(label)
            label to Rect(x - width / 2f - 4f, y - 17f, x + width / 2f + 4f, y + 17f)
        }
    }
    val points = remember(frame, view, middle, density, selected, ringLabels) {
        markers(frame, view, middle, density * 27f).also {
            placeLabels(it, labelPaint, middle, density * 13f, selected, ringLabels.map { label -> label.second })
        }
    }
    val openDevice = rememberUpdatedState(onOpen)
    val pointState = rememberUpdatedState(points)
    picker?.let { DevicePicker(it, { picker = null }, onOpen) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Signal Radar", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.green)
                Text(
                    "${frame.size} on radar · ${devices.size} seen · heading ${heading.toInt()}°",
                    fontSize = 12.sp, color = Palette.muted,
                )
                Text("Version ${appVersion()}", fontSize = 12.sp, color = Palette.muted)
            }
            Text(
                listOfNotNull(
                    if (status.bleActive) "BLE" else null,
                    if (status.classicActive) "BT" else null,
                    if (status.wifiActive) "Wi-Fi" else null,
                ).joinToString(" · ").ifEmpty { "paused" },
                fontSize = 12.sp, color = Palette.green,
            )
        }

        GattBanner(openGatt)
        HackRfBanner(openHackRf)
        WifiAdapterBanner(false, openAdapter)
        Edition.Banner(openExtra)
        SummaryBar(groups, segment, openHistory) { group ->
            selected = null
            segment = if (segment == group) null else group
            if (segment != null) {
                threatsOnly = false
                showBle = true
                showBt = true
                showWifi = true
                showCruisers = true
            }
        }
        Canvas(
            Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp).clipToBounds().testTag("radar")
                .onSizeChanged {
                    // The first size after coming back isn't a resize, so the saved zoom stays.
                    if (pixels != IntSize.Zero && pixels != it) view = Viewport()
                    pixels = it
                }
                .pointerInput(Unit) { navigateRadar({ view }, { view = it }) }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            val choices = hits(pointState.value, tap, 22.dp.toPx())
                            if (choices.size == 1) openDevice.value(choices.single().key)
                            else if (choices.isNotEmpty()) picker = choices
                            else {
                            val mid = Offset(size.width / 2f, size.height / 2f)
                            view = if (view.zoom >= 8f) Viewport() else view.move(tap, Offset.Zero, 2f, mid)
                            }
                        },
                        onTap = { tap ->
                            val choices = hits(pointState.value, tap, 22.dp.toPx())
                            val key = choices.singleOrNull()?.key
                            if (key != null && key == selected) openDevice.value(key)
                            selected = key
                            if (choices.size > 1) picker = choices
                        }
                    )
                }
        ) {
            val cx = size.width / 2 + view.pan.x
            val cy = size.height / 2 + view.pan.y
            val radius = (minOf(size.width, size.height) / 2f - 24f) * view.zoom
            val center = Offset(cx, cy)

            drawCircle(
                Brush.radialGradient(listOf(Color(0xFF0E2A1B), Color(0xFF06120C)), center, radius),
                radius, center,
            )
            // rings + labels
            for (ringM in rings) {
                val f = radiusFrac(ringM, range)
                drawCircle(Palette.green.copy(alpha = 0.25f), radius * f, center, style = Stroke(1.5f))
            }
            for ((label, box) in ringLabels) {
                if (points.any { box.inflate(13.dp.toPx()).contains(it.anchor.pos) }) continue
                drawRect(Palette.bg.copy(alpha = 0.85f), topLeft = box.topLeft, size = box.size)
                drawContext.canvas.nativeCanvas.drawText(label, box.left + 4f, box.bottom - 8f, ringPaint)
            }
            drawLine(Palette.green.copy(alpha = 0.15f), Offset(cx - radius, cy), Offset(cx + radius, cy), 1f)
            drawLine(Palette.green.copy(alpha = 0.15f), Offset(cx, cy - radius), Offset(cx, cy + radius), 1f)

            // sweep: a fading wedge trailing the sweep line
            rotate(sweep - 90f, center) {
                drawCircle(
                    Brush.sweepGradient(
                        0f to Color.Transparent, 0.82f to Color.Transparent, 1f to Palette.green.copy(alpha = 0.38f),
                        center = center,
                    ),
                    radius, center,
                )
            }
            val sweepRad = Math.toRadians((sweep - 90).toDouble())
            drawLine(
                Palette.green.copy(alpha = 0.8f), center,
                Offset(cx + radius * cos(sweepRad).toFloat(), cy + radius * sin(sweepRad).toFloat()), 3f,
            )

            // north marker (red N)
            val nRad = Math.toRadians((-heading).toDouble())
            drawContext.canvas.nativeCanvas.drawText(
                "N", cx + (radius + 2f) * sin(nRad).toFloat(), cy - (radius + 2f) * cos(nRad).toFloat() + 12f, northPaint
            )

            drawCircle(Palette.green, 7f, center)
            drawCircle(Palette.green.copy(alpha = 0.4f), 14f, center, style = Stroke(2f))
            for (point in points) {
                val b = point.anchor
                val d = b.d
                val isCruiser = d.category == CRUISER_CATEGORY
                val threat = d.topFlag?.takeIf { it.confidence != Confidence.LOW }
                val base = when {
                    isCruiser -> Color(0xFFFF3333) // High-visibility red for cruisers
                    threat != null -> confColor(threat.confidence)
                    else -> sourceColor(d.source)
                }
                val bAngle = Math.toDegrees(kotlin.math.atan2((b.pos.x - cx).toDouble(), (cy - b.pos.y).toDouble())).toFloat()
                val lag = Heading.norm(sweep - Heading.norm(bAngle))
                val glow = if (lag < 60f) 1f - lag / 60f else 0f
                val age = (now - d.lastSeen) / 1000f
                val alpha = if (d.source == Source.ALPR) 1f else (1f - age / 150f).coerceIn(0.25f, 1f)
                val r = 7f + 9f * (d.smoothRssi?.let { Rssi.strength(it) } ?: 0.5f)
                if (point.members.size > 1) {
                    val label = point.members.size.toString()
                    val radiusPx = 12.dp.toPx()
                    drawCircle(Palette.surface2, radiusPx, b.pos)
                    drawCircle(base, radiusPx, b.pos, style = Stroke(1.5.dp.toPx()))
                    countPaint.color = Palette.text.toArgb()
                    countPaint.textSize = (if (label.length > 3) 7f else if (label.length > 2) 9f else 11f) * density
                    drawContext.canvas.nativeCanvas.drawText(label, b.pos.x, b.pos.y - (countPaint.ascent() + countPaint.descent()) / 2f, countPaint)
                } else {
                    drawBlip(b, base, r, alpha, glow, threat != null || isCruiser, pulse, selected == d.key)
                    point.label?.let { label ->
                        labelPaint.color = base.copy(alpha = alpha).toArgb()
                        drawContext.canvas.nativeCanvas.drawText(label, point.baseline.x, point.baseline.y, labelPaint)
                    }
                }
            }

        }

        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { view = view.move(middle, Offset.Zero, 0.5f, middle) }, enabled = view.zoom > 1f) { Text("−", fontSize = 22.sp) }
            Text("%.1f×".format(java.util.Locale.US, view.zoom), color = Palette.green, modifier = Modifier.testTag("zoom"))
            TextButton(onClick = { view = view.move(middle, Offset.Zero, 2f, middle) }, enabled = view.zoom < 8f) { Text("+", fontSize = 22.sp) }
            TextButton(onClick = { view = Viewport() }) { Text("Reset") }
            TextButton(onClick = { picker = active }, enabled = active.isNotEmpty()) { Text("All radios (${active.size})") }
        }
        Text(if (view.zoom > 1f) "Drag to pan · Tap a number to see every device there"
             else "Tap a dot twice for details · Pinch or double-tap empty space to zoom",
            fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp))
        Text("Hollow dots show range only. Their direction is unknown.",
            fontSize = 12.sp, color = Palette.amber, modifier = Modifier.padding(horizontal = 16.dp))

        // selected device card
        val sel = shown.firstOrNull { it.key == selected }
        if (sel != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Palette.surface2),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(sel.displayName, fontWeight = FontWeight.Bold)
                        Text(sel.summary, fontSize = 12.sp, color = Palette.muted)
                        Text(
                            listOfNotNull(
                                when {
                                    sel.geoBearingDeg != null -> "Mapped"
                                    sel.bearingAtTime(now) != null -> "Estimated direction"
                                    else -> "Direction unknown"
                                },
                                sel.rssi?.let { "$it dBm" },
                                if (sel.isStale) "not heard lately" else Rssi.formatRange(sel.freshDistanceM, sel.distanceIsMeasured),
                            ).joinToString(" · "),
                            fontSize = 13.sp, color = sourceColor(sel.source),
                        )
                        sel.topFlag?.let { Text(it.kind.label + " — " + it.confidence.label, color = confColor(it.confidence), fontSize = 12.sp) }
                    }
                    Button(onClick = { onOpen(sel.key) }) { Text("Find") }
                }
            }
        }

        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Range", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterVertically))
            FilterChip(
                selected = rangeIdx !in RANGES.indices, onClick = { rangeIdx = -1; view = Viewport() },
                label = { Text("Auto" + if (rangeIdx !in RANGES.indices) " (${Rssi.formatRound(autoR)})" else "") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.greenDim),
            )
            RANGES.forEachIndexed { i, r ->
                FilterChip(
                    selected = rangeIdx == i, onClick = { rangeIdx = i; view = Viewport() },
                    label = { Text(Rssi.formatRound(r)) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.greenDim),
                )
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Where", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterVertically))
            FilterChip(
                selected = indoors, onClick = { ScanEngine.setIndoors(true) }, label = { Text("Indoors") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.greenDim),
            )
            FilterChip(
                selected = !indoors, onClick = { ScanEngine.setIndoors(false) }, label = { Text("Outdoors") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.greenDim),
            )
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LegendChip("BLE", Palette.ble, showBle) { showBle = !showBle }
            LegendChip("Bluetooth", Palette.classic, showBt) { showBt = !showBt }
            LegendChip("Wi-Fi", Palette.wifi, showWifi) { showWifi = !showWifi }
            LegendChip("ALPR map", Palette.alpr, showAlpr) { showAlpr = !showAlpr }
            LegendChip(Edition.passiveLabel, Palette.pineapple, showPineapple) { showPineapple = !showPineapple }
            LegendChip("Cruisers", Color(0xFFFF3333), showCruisers) { showCruisers = !showCruisers }
            LegendChip("Threats only", Palette.red, threatsOnly) { threatsOnly = !threatsOnly }
        }
        Text(
            "Distance comes from signal strength, so it's shown as a range: walls and bodies change it a lot. " +
                "Pick Indoors or Outdoors to match where you are, and use \"I'm 1 m away\" on a device's page to " +
                "calibrate it. Hollow dots show range only. Their angle is arbitrary. " +
                "White rings mark map bearings and yellow rings mark temporary sweep estimates.",
            fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(16.dp),
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = { ScanEngine.clear(); selected = null }) { Text("Clear list") }
            Spacer(Modifier.width(4.dp))
        }
        Spacer(Modifier.padding(bottom = 16.dp))
    }
}

private fun DrawScope.drawBlip(b: Blip, color: Color, r: Float, alpha: Float, glow: Float, threat: Boolean, pulse: Float, selected: Boolean) {
    val a = (alpha * (0.55f + 0.45f * glow)).coerceIn(0f, 1f)
    if (threat) drawCircle(color.copy(alpha = 0.35f * pulse), r * 2.4f, b.pos)
    if (b.directional) {
        drawCircle(color.copy(alpha = a), r, b.pos)
        drawCircle((if (b.d.geoBearingDeg != null) Color.White else Palette.amber).copy(alpha = a * 0.8f), r + 4f, b.pos, style = Stroke(2f))
    } else {
        drawCircle(color.copy(alpha = a * 0.85f), r, b.pos, style = Stroke(3f))
    }
    if (b.beyond) drawCircle(color.copy(alpha = a), r + 8f, b.pos, style = Stroke(2f))
    if (selected) drawCircle(Color.White, r + 10f, b.pos, style = Stroke(3f))
}

@Composable
private fun LegendChip(label: String, color: Color, on: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = on, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = color.copy(alpha = 0.25f), selectedLabelColor = color,
        ),
    )
}
