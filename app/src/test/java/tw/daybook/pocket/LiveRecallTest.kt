package tw.daybook.pocket

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class LiveRecallTest {
    private val today=LocalDate.of(2027,1,2)
    private fun hit(days:Long):RecallHit {
        val e=Entry(today.minusDays(days).atTime(10,0),Origin.TEXT,"未分享")
        val n=MemoryNote.parse(e.filename,e.markdown(Draft("跑步三公里","明天散步"),false))!!
        return RecallHit(n,n.summary,false,null,true,true,1f)
    }
    private val a=hit(7)
    private val b=hit(1)
    private val shelf=MemoryShelf(listOf(a.note,b.note),emptySet())
    @Test fun dateScopeAndFollow(){
        val q=LiveRecall.plan("上週跑步",today,null,shelf)
        assertEquals(LocalDate.of(2026,12,21),q.from)
        val turn=LiveRecall.turn(q,listOf(a,b))!!
        assertEquals(a,turn.answers.single().hit)
        val next=LiveRecall.plan("那這週呢？",today,turn,shelf)
        assertEquals("跑步",next.topic)
        assertEquals(LocalDate.of(2026,12,28),next.from)
        val second=LiveRecall.turn(next,listOf(a,b))!!
        assertEquals(b,second.answers.single().hit)
        assertEquals(b.note.day.minusDays(1),LiveRecall.plan("更早之前呢",today,second,shelf).through)
        assertEquals(setOf(b.note.file),LiveRecall.plan("下一步呢",today,second,shelf).restrict)
        assertFalse(LiveRecall.plan("昨天看電影",today,second,shelf).follow)
    }
    @Test fun invalidOrStale(){
        val q=LiveRecall.plan("上週跑步",today,null,shelf)
        val t=LiveRecall.turn(q,listOf(a))!!
        assertNotNull(LiveRecall.plan("還有嗎",today,t,MemoryShelf(listOf(b.note),emptySet())).error)
        assertNotNull(LiveRecall.plan("更早之前呢",today,null,shelf).error)
        assertNotNull(LiveRecall.plan("昨天和今天",today,t,shelf).error)
        assertNull(LiveRecall.turn(q,listOf(b)))
        assertTrue(a.note.file in LiveRecall.plan("還有嗎",today,t,shelf).exclude)
    }
}
