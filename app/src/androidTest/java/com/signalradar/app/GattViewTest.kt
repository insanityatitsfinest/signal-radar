package com.signalradar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.net.Prefs
import com.signalradar.app.scan.*
import com.signalradar.app.ui.AppTheme
import com.signalradar.app.ui.GattReportView
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class GattViewTest {
    @get:Rule val rule = createComposeRule()
    private fun full(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** A made-up device with the published Peak Pro layout, plus one private service. */
    private fun sample() = GattReport.of(listOf(
        full(0x1800) to listOf(0x2A00, 0x2A01, 0x2A04, 0x2AC9).map { full(it) to 0x02 },
        full(0x1801) to listOf(full(0x2A05) to 0x20),
        "420b9b40-457d-4abe-a3bf-71609d79581b" to listOf(
            "c830ee3e-0e32-4780-a51d-b1b0b38089a4" to 0x08, "58b0a7aa-d89f-4bf2-961d-0d892d7439d8" to 0x02,
            "4daad5ae-8a9e-417d-924d-b237ac64ad9c" to 0x02, "a5fa5a5d-f28e-47d9-b95b-f82c06177503" to 0x02),
        "12345678-1234-5678-abcd-0123456789ab" to listOf("12345678-1234-5678-abcd-0123456789ac" to 0x12),
    )).with(0, "Demo Peak".toByteArray(), null).with(1, bytes(0, 0), null)
        .with(2, bytes(12, 0, 24, 0, 0, 0, 0x90, 1), null).with(3, bytes(0), null)
        .with(6, bytes(1, 2), null).with(7, null, GattReport.problem(5)).with(8, "DEMO-0001".toByteArray(), null)
        .with(9, bytes(0x00, 0x80, 0x8F, 0x43), null)

    @Test fun peakProReadsInPlainWords() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { Prefs.prepare(ctx) }
        Vendors.load(ctx)
        rule.setContent { AppTheme { Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) { GattReportView(sample()) } } }
        rule.saveShot("gatt-1")
        for (t in listOf("Basic device info", "Demo Peak", "Private addresses only", "Every 15 to 30 ms, gives up after 4.0 s",
            "Puffco device details", "Firmware version", "Locked. Only its own app can read it", "Decimal · 287"))
            rule.onNodeWithText(t).performScrollTo().assertIsDisplayed()
        // The serial number stays covered until asked for.
        rule.onNodeWithText("DEMO-0001").assertDoesNotExist()
        rule.onNodeWithText("Puffco device details").performScrollTo()
        rule.saveShot("gatt-2")
        rule.onNodeWithText("Show").performScrollTo().performClick()
        rule.onNodeWithText("DEMO-0001").performScrollTo().assertIsDisplayed()
        // Your own name replaces "Private item".
        rule.onNodeWithText("Private item").assertExists()
        rule.onAllNodesWithText("Give this my own name").onLast().performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Room heat")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Room heat").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Private item").assertDoesNotExist()
        rule.saveShot("gatt-3")
    }
}
