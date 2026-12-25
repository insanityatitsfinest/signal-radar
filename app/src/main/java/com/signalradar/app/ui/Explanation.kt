package com.signalradar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.signalradar.app.scan.Device
import kotlinx.coroutines.*

// No broadcast strings, aliases, coordinates, raw advertisements or identifiers enter prompts.
internal fun evidence(d: Device): String {
    val flag = d.topFlag
    val signal = when {
        d.isStale -> "last signal is stale"
        d.rssi == null -> "no radio strength"
        d.rssi >= -60 -> "strong received signal"
        d.rssi >= -80 -> "moderate received signal"
        else -> "weak received signal"
    }
    return d.source.label + " · " + signal + ". " +
        (flag?.let { "Rule match: " + it.kind.label + " (" + it.confidence.label + ")." } ?: "No detection rule matched.") +
        (if (d.randomizedAddress) " This identifier may change." else "")
}

@Composable
fun Explanation(d: Device) {
    val facts = evidence(d)
    var result by remember(d.key) { mutableStateOf("") }
    var install by remember(d.key) { mutableStateOf(false) }
    var task by remember(d.key) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun explain(download: Boolean) {
        task = scope.launch {
            val input = facts
            install = false
            result = if (download) "Downloading the on-device model…" else "Checking Gemini Nano…"
            try {
                val model = Generation.getClient()
                try {
                    if (download && model.checkStatus() == FeatureStatus.DOWNLOADABLE) model.download().collect { }
                    when (model.checkStatus()) {
                        FeatureStatus.AVAILABLE -> {
                            result = "Explaining locally…"
                            val answer = model.generateContent("Explain this radio observation in two short sentences. " +
                                "Use only the given facts. Explain uncertainty. Do not infer owner, intent, safety, location or identity. " + input)
                            result = "AI estimate at request time · " + (answer.candidates.firstOrNull()?.text?.take(600)
                                ?: "No explanation was returned.")
                        }
                        FeatureStatus.DOWNLOADABLE -> {
                            install = true
                            result = "Optional model download uses data and storage. Wi-Fi recommended."
                        }
                        FeatureStatus.DOWNLOADING -> result = "Model downloading. Try again later."
                        else -> result = "Local AI unavailable on this device. The evidence above still works offline."
                    }
                } finally { model.close() }
            } catch (e: CancellationException) {
                result = ""
                throw e
            } catch (e: Exception) {
                result = "Local AI unavailable. Check model availability and try again."
            } finally { task = null }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(facts, color = Palette.text)
        Text("These clues cannot confirm identity or intent. AI can make mistakes.", fontSize = 12.sp, color = Palette.muted)
        if (result.isNotBlank()) Text(result, fontSize = 13.sp, color = Palette.ble)
        if (task != null) TextButton(onClick = { task?.cancel() }) { Text("Cancel explanation") }
        else OutlinedButton(onClick = { explain(install) }) { Text(if (install) "Download model and explain" else "Explain on device") }
    }
}
