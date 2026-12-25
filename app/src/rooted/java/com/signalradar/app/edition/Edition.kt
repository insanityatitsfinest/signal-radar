package com.signalradar.app.edition

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.signalradar.app.root.KeepRunning
import com.signalradar.app.root.RootScreen
import com.signalradar.app.root.RootTools
import com.signalradar.app.root.Undo
import com.signalradar.app.scan.Device
import com.signalradar.app.ui.Palette

/** What the rooted edition adds to the shared screens. */
object Edition {
    const val passiveLabel = "Pineapple / listening"
    fun scansInBackground() = KeepRunning.background.value

    @Composable fun Banner(open: () -> Unit) {
        val states by RootTools.states.collectAsState()
        val on = states.filterValues { it.running }.keys
        val left by Undo.left.collectAsState()
        val ctx = LocalContext.current
        LaunchedEffect(Unit) { Undo.load(ctx) }
        Card(
            onClick = open, colors = CardDefaults.cardColors(containerColor = Color(0xFF5A3A12)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Root tools", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.text)
                    Text(when {
                        on.isNotEmpty() -> "Running: " + on.joinToString { it.title }
                        left.isNotEmpty() -> "Something wasn't put back last time. Tap to fix it."
                        else -> "See what normal apps can't"
                    }, fontSize = 12.sp, color = Palette.text)
                }
                Text("›", fontSize = 22.sp, color = Palette.text)
            }
        }
    }

    @Composable fun Screen(devices: List<Device>, onBack: () -> Unit, open: (String) -> Unit) = RootScreen(devices, onBack, open)
}
