package com.signalradar.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Saves a picture of the test screen, or of the dialog on top of it, where the emulator workflow collects them. */
fun ComposeTestRule.saveShot(name: String) {
    val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
    File(dir).mkdirs()
    File(dir, "$name.png").outputStream().use { onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}
