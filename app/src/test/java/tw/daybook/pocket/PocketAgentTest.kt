package tw.daybook.pocket

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PocketAgentTest {
    private val now=LocalDate.of(2027,1,2)
    private fun note(age:Long,topic:String)=Entry(now.minusDays(age).atTime(11,0),Origin.TEXT,"不應顯示原文").let{
        MemoryNote.parse(it.filename,it.markdown(Draft(topic,""),true))!!
    }
    private fun select(vararg rows:MemoryNote)=PocketAgent.review(now,MemoryShelf(rows.toList(),emptySet()))
    @Test fun rangeByEvidence(){
        val a=note(0,"公園散步")
        val b=note(89,"公園散步")
        val c=note(364,"公園散步")
        assertEquals(90,select(a,b,c).plan?.days)
        assertEquals(365,select(a,c).plan?.days)
        val fallback=select(a,note(365,"公園散步"),note(-1,"公園散步"))
        assertNull(fallback.plan)
        assertEquals(listOf(a),fallback.recent)
        assertTrue(select().recent.isEmpty())
    }
    @Test fun excludesForgottenAndCannotInventCrossDay(){
        val a=note(0,"散步")
        val b=note(1,"散步")
        val shelf=Cards(hidden=setOf(b.id)).filter(MemoryShelf(listOf(a,b),emptySet()))
        assertNull(PocketAgent.review(now,shelf).plan)
        assertEquals(listOf(a),PocketAgent.review(now,shelf).recent)
        assertNull(select(a,note(0,"散步")).plan)
        assertEquals(3,select(*Array(6){note(it.toLong(),"日".repeat(112))}).recent.size)
    }
    @Test fun capturePolicy(){
        assertEquals(3,Space.entries.size)
        assertEquals(listOf("記下來","聊一聊","回顧一下"),Space.entries.map{it.title})
        assertFalse(PocketAgent.canRecord(Space.CHAT))
        assertFalse(PocketAgent.canRecord(Space.REVIEW))
        assertTrue(PocketAgent.canRecord(Space.WRITE))
    }
}
