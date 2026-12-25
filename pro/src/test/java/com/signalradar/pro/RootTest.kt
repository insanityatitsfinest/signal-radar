package com.signalradar.pro
import org.junit.Test
import org.junit.Assert.*

class RootTest {
    @Test fun skipsMissingHardware() {
        val report=parseRootReport(listOf("PRO_ROOT_OK","@Power","@Network · wlan0","rx_errors\t0","driver\t","PRO_END"))
        assertEquals("Network · wlan0",report.single().title)
        assertEquals("rx errors" to "0",report.single().rows.single())
    }
    @Test(expected=IllegalArgumentException::class)
    fun rejectDenied() { parseRootReport(listOf("permission denied")) }
    @Test(expected=IllegalArgumentException::class)
    fun rejectIncomplete() { parseRootReport(listOf("PRO_ROOT_OK","@Power")) }
}
