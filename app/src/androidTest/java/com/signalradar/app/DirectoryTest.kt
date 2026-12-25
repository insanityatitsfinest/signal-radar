package com.signalradar.app

import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.scan.*
import com.signalradar.app.ui.*
import org.junit.Assert.*
import org.junit.Test

class DirectoryTest {
    @Test fun registryCoverageAndSearch() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val all = Vendors.directory(ctx)
        for ((bt, file) in listOf(true to "companies.txt", false to "oui.txt")) {
            val source = ctx.assets.open(file).bufferedReader().useLines { lines ->
                lines.filter { it.contains('\t') }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
            }
            val actual = all.filter { it.bluetooth == bt }.associate { it.code to it.name }
            assertTrue(source.isNotEmpty())
            assertTrue(actual.entries.containsAll(source.entries))
            println("DIRECTORY $file records=" + actual.size)
        }
        assertTrue(filterDirectory(all, "0x004C", 1).any { it.name.contains("Apple") })
        val wifi = all.first { !it.bluetooth }
        assertTrue(filterDirectory(all, wifi.displayId, 2).contains(wifi))
    }

    @Test fun summaryIsScopedToSelectedDevice() {
        val now = System.currentTimeMillis()
        val d = Device("test", Source.BLE, "00:00:00:00:00:00", "private name", null, "Speaker", -54,
            -54f, -59, now, now, 1, true, listOf("Manufacturer data" to "0x004C secret", "Services" to "0x180F Battery"), emptyList())
        val facts = deviceFacts(d)
        assertTrue(answerFromFacts("manufacturer", facts).contains("Apple"))
        assertTrue(answerFromFacts("what services?", facts).contains("Battery"))
        assertFalse(facts.toString().contains("secret"))
        assertFalse(facts.toString().contains("private name"))
        assertFalse(deviceFacts(d.copy(key = "other", details = emptyList())).toString().contains("Apple"))
    }
}
