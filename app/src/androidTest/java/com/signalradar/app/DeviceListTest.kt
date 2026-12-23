package com.signalradar.app

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.signalradar.app.scan.Classifier
import com.signalradar.app.scan.Device
import com.signalradar.app.scan.Rssi
import com.signalradar.app.scan.Source
import com.signalradar.app.ui.AppTheme
import com.signalradar.app.ui.DevicesScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Renders the device list with known devices and checks what the user would see. */
@RunWith(AndroidJUnit4::class)
class DeviceListTest {
    @get:Rule val rule = createComposeRule()

    private fun device(key: String, name: String, vendor: String, rssi: Float, lastSeenAgoMs: Long = 0) = Device(
        key = key, source = Source.BLE, address = key.removePrefix("B:"), name = name, vendor = vendor,
        category = "BLE device", rssi = rssi.toInt(), smoothRssi = rssi, measuredPower = -59,
        firstSeen = System.currentTimeMillis() - 60_000, lastSeen = System.currentTimeMillis() - lastSeenAgoMs,
        seenCount = 5, randomizedAddress = false, details = emptyList(), flags = Classifier.vendorFlags(vendor),
    )

    @Test
    fun samsungIsNotACameraButHikvisionIs() {
        Rssi.indoors = true
        val list = listOf(
            device("B:AA:00:00:00:00:01", "Galaxy Buds", "Samsung Electronics Co. Ltd.", -70f),
            device("B:AA:00:00:00:00:02", "Galaxy Watch", "Samsung Electronics Co.,Ltd", -75f),
            device("B:AA:00:00:00:00:03", "Doorbell", "Hangzhou Hikvision Digital Technology Co.,Ltd.", -80f),
        )
        rule.setContent { AppTheme { DevicesScreen(list, onOpen = {}) } }
        // Only the Hikvision row carries the "Camera" tag.
        rule.onAllNodesWithText("Camera").assertCountEquals(1)
    }

    @Test
    fun distanceShowsAsRangeAndStaleSaysSo() {
        Rssi.indoors = true
        val list = listOf(
            device("B:AA:00:00:00:00:04", "Near thing", "Example Co", -70f), // about 2.3 m indoors
            device("B:AA:00:00:00:00:05", "Old thing", "Example Co", -60f, lastSeenAgoMs = 5 * 60_000L),
        )
        rule.setContent { AppTheme { DevicesScreen(list, onOpen = {}) } }
        rule.onNodeWithText("1–5 m").assertExists()
        rule.onNodeWithText("not heard lately").assertExists()
    }
}
