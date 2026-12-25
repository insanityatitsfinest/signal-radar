package com.signalradar.pro
import org.junit.Test
import org.junit.Assert.*
class StationTest {
    @Test fun navigation() {
        assertEquals(13,routePhrase("Compare battery drain"))
        assertEquals(14,routePhrase("Show GPS sky"))
        assertNull(routePhrase("execute command"))
    }
    @Test fun parseAndCompare(){
        assertEquals(1,points("junk\n1,62,30.0,600,-60,30").size)
        val values=(0..6).map{ Point(it*600000L,90-it,if(it==6) 39f else 31f,500,-55,300) }
        assertTrue(insight(values).contains("temperature"))
        assertTrue(insight(values).contains("6.0") || insight(values).contains("6,0"))
        assertEquals(3,changes(mapOf("old" to "1","app" to "2"),mapOf("app" to "3","new" to "1")).size)
    }
    @Test fun settingsRoundTrip(){
        val pw="sample-long-password".toCharArray()
        val original="test data".toByteArray()
        val bytes=protect(original,pw,true)
        assertArrayEquals(original,protect(bytes,pw,false))
        assertTrue(runCatching{protect(bytes,"wrong".toCharArray(),false)}.isFailure)
    }
}