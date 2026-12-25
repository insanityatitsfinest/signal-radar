package com.signalradar.app.edition

import androidx.compose.runtime.Composable
import com.signalradar.app.scan.Device

/** What the rooted edition adds to the shared screens. In the standard app that's nothing. */
object Edition {
    const val passiveLabel = "Pineapple"
    fun scansInBackground() = false
    @Composable fun Banner(@Suppress("UNUSED_PARAMETER") open: () -> Unit) {}
    @Composable fun Screen(@Suppress("UNUSED_PARAMETER") devices: List<Device>, onBack: () -> Unit, @Suppress("UNUSED_PARAMETER") open: (String) -> Unit) = onBack()
}
