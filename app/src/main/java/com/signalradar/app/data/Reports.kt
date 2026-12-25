package com.signalradar.app.data

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.text.DateFormat
import java.util.Date

fun stamp(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

internal fun csvCell(value: String): String {
    val clean = value.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
    val safe = if (clean.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$clean" else clean
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

data class Report(val visit: Visit, val baseline: Visit?, val rows: List<Change>) {
    fun csv(out: OutputStream) {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.write("Profile,Scan,Saved,Compared with,Baseline time,Status,Label,Reference,Source,RSSI dBm,Change dB,Assessment,Trusted,Last seen\r\n")
        for ((r, state, delta) in rows) {
            val cols = listOf(visit.profile, visit.title, stamp(visit.saved), baseline?.title.orEmpty(),
                baseline?.let { stamp(it.saved) }.orEmpty(), state, r.label, r.deviceId.take(8), r.source)
            writer.write(cols.joinToString(",") { csvCell(it) } + "," + (r.signal ?: "") + "," + (delta ?: "") +
                "," + csvCell(r.assessment) + "," + r.trusted + "," + csvCell(stamp(r.seen)) + "\r\n")
        }
        writer.flush()
    }

    fun pdf(out: OutputStream) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val doc = PdfDocument()
        try {
            rows.chunked(16).forEachIndexed { index, group ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
                val c = page.canvas
                fun line(s: String, x: Int, y: Int, size: Int, width: Int, bold: Boolean = false) {
                    paint.textSize = size.toFloat()
                    paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    paint.color = if (bold) 0xff124e42.toInt() else 0xff24333e.toInt()
                    val v = s.replace(Regex("[\\r\\n\\t]"), " ")
                    val n = paint.breakText(v, true, width.toFloat() - 12f, null)
                    c.drawText(if (n < v.length) v.take(n) + "…" else v, x.toFloat(), y.toFloat(), paint)
                }
                line("Signal Radar   /   " + visit.profile, 32, 43, 20, 440, true)
                line("Page " + (index + 1), 485, 43, 10, 90)
                line(visit.title + "   ·   " + stamp(visit.saved), 32, 70, 14, 540, true)
                line(baseline?.let { "Compared with " + stamp(it.saved) + "   ·   " + it.title } ?: "Saved observations", 32, 90, 11, 540)
                group.forEachIndexed { i, (r, state, delta) ->
                    val y = 122 + i * 41
                    line(state, 32, y, 11, 78, true)
                    line(r.label, 110, y, 11, 243, true)
                    line(r.source + "   " + (r.signal?.let { "$it dBm" } ?: "—") + (delta?.let { "   Δ $it dB" } ?: ""), 353, y, 10, 215)
                    line(r.deviceId.take(8) + "   ·   " + stamp(r.seen) + "   ·   " + (if (r.trusted) "Trusted   ·   " else "") + r.assessment, 110, y + 15, 9, 460)
                }
                line("Radio IDs can rotate. Missing means unseen. Flags are estimates. Names may identify people.", 32, 803, 10, 545)
                doc.finishPage(page)
            }
            doc.writeTo(out)
        } finally { doc.close() }
    }
}
