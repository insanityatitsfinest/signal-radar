package com.signalradar.app.ui

import android.graphics.Paint
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Rssi
import com.signalradar.app.scan.shortVendor

internal data class Viewport(val zoom: Float = 1f, val pan: Offset = Offset.Zero) {
    fun move(focus: Offset, delta: Offset, factor: Float, middle: Offset): Viewport {
        if (!factor.isFinite() || factor <= 0f) return this
        val z = (zoom * factor).coerceIn(1f, 8f)
        val shift = focus - middle
        val p = shift + (pan - shift) * (z / zoom) + delta
        val x = middle.x * (z - 1f)
        val y = middle.y * (z - 1f)
        if (z == 1f) return Viewport()
        return Viewport(z, Offset(p.x.coerceIn(-x, x), p.y.coerceIn(-y, y)))
    }

    fun project(point: Offset, middle: Offset) = middle + pan + (point - middle) * zoom
}

internal val ViewportSaver = androidx.compose.runtime.saveable.listSaver<Viewport, Float>(
    save = { listOf(it.zoom, it.pan.x, it.pan.y) },
    restore = { Viewport(it[0], Offset(it[1], it[2])) },
)

// Leave ordinary one-finger page scrolling alone until the user zooms in.
internal suspend fun PointerInputScope.navigateRadar(current: () -> Viewport, update: (Viewport) -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var moved = Offset.Zero
        var dragging = false
        do {
            val event = awaitPointerEvent()
            val fingers = event.changes.count { it.pressed }
            if (fingers == 0) break
            if (event.changes.any { it.isConsumed } && !dragging) break
            val delta = event.calculatePan()
            moved += delta
            if (fingers >= 2 || (current().zoom > 1f && moved.getDistance() > viewConfiguration.touchSlop)) dragging = true
            if (dragging) {
                val focus = event.calculateCentroid(useCurrent = false)
                if (focus.x.isFinite() && focus.y.isFinite()) {
                    update(current().move(focus, delta, event.calculateZoom(), Offset(size.width / 2f, size.height / 2f)))
                }
                event.changes.forEach { it.consume() }
            }
        } while (true)
    }
}

internal class Marker(val anchor: Blip) {
    val members = arrayListOf(anchor.d)
    var label: String? = null
    var baseline = Offset.Zero
}

// Screen-space bins keep markers at finger size while zoom separates their underlying positions.
internal fun markers(blips: List<Blip>, view: Viewport, middle: Offset, gap: Float): List<Marker> {
    val cells = HashMap<Long, MutableList<Marker>>()
    val output = ArrayList<Marker>()
    fun index(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)
    for (b in blips.asReversed()) {
        val p = view.project(b.pos, middle)
        if (p.x !in 0f..(middle.x * 2) || p.y !in 0f..(middle.y * 2)) continue
        val x = (p.x / gap).toInt()
        val y = (p.y / gap).toInt()
        var best: Marker? = null
        var limit = gap * gap
        for (i in x-1..x+1) for (j in y-1..y+1) {
            val bucket = cells[index(i,j)] ?: continue
            for (m in bucket) {
                val dist = (m.anchor.pos - p).getDistanceSquared()
                if (dist < limit) { limit = dist; best = m }
            }
        }
        if (best != null) best.members.add(b.d)
        else {
            val marker = Marker(b.copy(pos = p))
            cells.getOrPut(index(x,y)) { ArrayList() }.add(marker)
            output.add(marker)
        }
    }
    return output
}

internal fun hits(markers: List<Marker>, tap: Offset, radius: Float): List<Device> =
    markers.filter { (it.anchor.pos - tap).getDistance() <= radius }
        .sortedBy { (it.anchor.pos - tap).getDistance() }.flatMap { it.members }

internal fun placeLabels(points: List<Marker>, paint: Paint, middle: Offset, pad: Float, selected: String?, reserved: List<Rect>) {
    val occupied = points.map { Rect(it.anchor.pos, pad) }.toMutableList()
    occupied.addAll(reserved)
    var count = 0
    val order = points.filter { it.members.size == 1 }
        .sortedByDescending { if (it.anchor.d.key == selected) 1f else it.anchor.d.smoothRssi ?: -150f }
    for (m in order) {
        if (count >= 14) break
        val d = m.anchor.d
        val label = (d.name ?: d.vendor?.let { shortVendor(it) } ?: continue).take(18)
        val width = paint.measureText(label)
        val height = paint.textSize * 1.3f
        val p = m.anchor.pos
        for (x in listOf(p.x + pad + 2, p.x - pad - width - 2)) {
            val box = Rect(x, p.y - height/2, x + width, p.y + height/2)
            if (box.left < 0 || box.top < 0 || box.right > middle.x * 2 || box.bottom > middle.y * 2 ||
                occupied.any { it.overlaps(box) }) continue
            m.label = label
            m.baseline = Offset(x, p.y + paint.textSize * 0.35f)
            occupied.add(box)
            count++
            break
        }
    }
}

@Composable
internal fun DevicePicker(devices: List<Device>, dismiss: () -> Unit, open: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val list = remember(query, devices) { devices.filter {
        it.displayName.contains(query, true) || it.address.contains(query, true) || it.source.label.contains(query, true)
    } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Devices (${devices.size})") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Name, address or radio") })
                if (list.isEmpty()) Text("No matches")
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list, key = { it.key }) { d ->
                        Column(Modifier.fillMaxWidth().clickable { dismiss(); open(d.key) }.padding(vertical = 10.dp)) {
                            Text(d.displayName, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(d.source.label + " · " + d.address, color = sourceColor(d.source), fontSize = 12.sp)
                            Text((d.rssi?.let { "$it dBm" } ?: "No signal reading") + " · " +
                                (d.freshDistanceM?.let { Rssi.formatRange(it, d.distanceIsMeasured) } ?: "Range unknown"),
                                fontSize = 12.sp)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text("Close") } })
}
