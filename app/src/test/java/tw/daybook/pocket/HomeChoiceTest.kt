package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test

class HomeChoiceTest {
    @Test fun defaultsAreStaticAndNeverLearnFromCallsOrDrafts() {
        val original=HomeChoice.restore(null)
        assertEquals(LocalShortcut.SEARCH,original.shown)
        assertFalse(original.learning)
        assertSame(original,original.open(LocalShortcut.GRAPH))
        assertNull(original.encode())
        assertEquals(6,LocalShortcut.entries.size)
        assertTrue(LocalShortcut.entries.none{it.title.contains("Live") || it.title.contains("分享")})
    }
    @Test fun selectionIsStableAcrossRestartAndResetIsComplete() {
        val learning=HomeChoice.learn().open(LocalShortcut.GRAPH)
        assertEquals(LocalShortcut.SEARCH,HomeChoice.restore(learning.encode()).shown)
        val trained=HomeChoice.restore(learning.encode()).open(LocalShortcut.GRAPH)
        assertEquals(LocalShortcut.GRAPH,HomeChoice.restore(trained.encode()).shown)
        assertTrue(trained.learning)
        assertTrue(trained.encode()!!.length<=40)
        val fixed=HomeChoice.pin(LocalShortcut.WEEK)
        assertFalse(fixed.learning)
        assertEquals("fixed.WEEK",fixed.encode())
        assertEquals(LocalShortcut.WEEK,HomeChoice.restore(fixed.encode()).open(LocalShortcut.GRAPH).shown)
        assertNull(HomeChoice.pin(LocalShortcut.SEARCH).encode())
        assertEquals(HomeChoice.learn().encode(),HomeChoice.restore(HomeChoice.learn().encode()).encode())
    }
    @Test fun corruptOrUnknownStateNeverTriggersPaidOrAutomaticActions() {
        for(value in listOf("fixed.LIVE","fixed.DAY.extra","auto.1.2","auto.0.0.0.0.0.0.-1",
            "auto.8.0.1.2.1.1.1","auto.1.0.0.0.0.1.12","auto.0.-2.0.0.0.0.1","a".repeat(500))){
            val read=HomeChoice.restore(value)
            assertFalse(read.learning)
            assertEquals(LocalShortcut.SEARCH,read.shown)
        }
    }
}
