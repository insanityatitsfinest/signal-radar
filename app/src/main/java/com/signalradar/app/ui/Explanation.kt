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
    val fallback = localSummary(d)
    fun explain(download: Boolean) {
        task = scope.launch(start = CoroutineStart.LAZY) {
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
                            val answer = withTimeout(25000L) { model.generateContent("Explain this radio observation in two short sentences. " +
                                "Use only the given facts. Explain uncertainty. Do not infer owner, intent, safety, location or identity. " + input) }
                            result = "AI estimate at request time · " + (answer.candidates.firstOrNull()?.text?.takeIf { it.isNotBlank() }?.take(600)
                                ?: "No generated answer. See the local summary.")
                        }
                        FeatureStatus.DOWNLOADABLE -> {
                            install = true
                            result = "Optional model download uses data and storage. Wi-Fi recommended."
                        }
                        FeatureStatus.DOWNLOADING -> result = "Model downloading. Try again later."
                        else -> result = "Gemini Nano unavailable on this Android configuration. Local summary shown above."
                    }
                } finally { model.close() }
            } catch (e: TimeoutCancellationException) {
                result = "Gemini Nano timed out. Retry or use the local summary."
            } catch (e: CancellationException) {
                result = ""
                throw e
            } catch (e: Exception) {
                result = "Gemini Nano failed (${e.javaClass.simpleName}). Check Android System Intelligence and AICore updates."
            } finally { task = null }
        }
        task?.start()
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(facts, color = Palette.text)
        Text("Local summary · $fallback", color = Palette.green, fontSize = 13.sp)
        Text("These clues cannot confirm identity or intent. AI can make mistakes.", fontSize = 12.sp, color = Palette.muted)
        if (result.isNotBlank()) Text(result, fontSize = 13.sp, color = Palette.ble)
        if (task != null) TextButton(onClick = { task?.cancel() }) { Text("Cancel explanation") }
        else OutlinedButton(onClick = { explain(install) }) { Text(if (install) "Download model and explain" else "Explain with Gemini Nano") }
    }
}
