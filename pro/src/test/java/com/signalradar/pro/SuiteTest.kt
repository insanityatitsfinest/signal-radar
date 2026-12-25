package com.signalradar.pro
import org.junit.Test
import org.junit.Assert.*
class SuiteTest {
    @Test fun rates() {
        assertEquals(500L,rate(100,1100,2000))
        assertEquals(0L,rate(200,100,2000))
        assertEquals(0L,rate(-1,100,2000))
        assertEquals(0L,rate(1,100,0))
    }
    @Test fun flags() {
        val p=Pulse("Offline",70,31f,4,0,0,0,"",false,true,0,"")
        assertTrue(advice(p).contains("thermal"))
        assertTrue(advice(p).contains("No default"))
    }
}