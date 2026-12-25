package com.signalradar.pro
import org.junit.Test
import org.junit.Assert.*
class ChannelTest {
    @Test fun bands() {
        for ((mhz,ch) in mapOf(2412 to 1,2484 to 14,5180 to 36,5935 to 2,5955 to 1,7115 to 233))
            assertEquals(ch,channel(mhz))
        assertNull(channel(-1))
    }
}