package com.signalradar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.signalradar.app.scan.*
import com.signalradar.app.ui.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContrastTest {
    @get:Rule val rule = createComposeRule()

    private fun checkInk(node: SemanticsNodeInteraction) {
        val pixels = node.performScrollTo().captureToImage().toPixelMap()
        var light = 0
        var dark = 0
        val bg = Palette.bg.luminance()
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val l = pixels[x,y].luminance()
            if ((l + 0.05f) / (bg + 0.05f) >= 4.5f) light++
            if (l < 0.05f) dark++
        }
        assertTrue("Expected visible ink on dark background, got $light light and $dark dark pixels", light > 20 && dark > 20)
    }

    @Test fun darkDetailTextAndBackIconAreReadable() {
        val device = Device("sample", Source.BLE, "", "Demo accessory", "Test", "BLE device", -60, -60f,
            -59, 0L, 0L, 1, false, listOf("Services" to "0x0001\n0x0072\n0x0052\n0x0093", "Connectable" to "yes"), emptyList())
        rule.setContent {
            AppTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DeviceHeader(device) {}
                    DeviceReview(device, false)
                    GattResult("No matching paired device.")
                }
            }
        }
        checkInk(rule.onNodeWithContentDescription("Back", useUnmergedTree = true))
        listOf("Demo accessory", "Visible without", "0x0072", "Connectable ·", "Paired accessories only", "No matching paired").forEach {
            checkInk(rule.onNodeWithText(it, substring = true, useUnmergedTree = true))
        }
    }
}
