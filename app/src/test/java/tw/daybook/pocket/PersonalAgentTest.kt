package tw.daybook.pocket
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PersonalAgentTest {
    private val now=LocalDate.of(2027,1,2)
    private fun note(days:Long,s:String="跑步")=Entry(now.minusDays(days).atTime(12,0),Origin.TEXT,"私人原文").let{
        MemoryNote.parse(it.filename,it.markdown(Draft(s,"未確認計畫"),true))!!
    }
    private val shelf=MemoryShelf(listOf(note(0,"跑步暫停，沒有完成。"),note(7),note(80),note(100),note(-1)),emptySet())
    private val plan=PersonalAgent.plan(now,90,"跑步",shelf)!!
    @Test fun scopeAndStale(){
        assertEquals(3,plan.total)
        assertNull(PersonalAgent.plan(now,90,"跑步",MemoryShelf(listOf(note(1),note(1)),emptySet())))
        assertFalse(plan.matches(now.plusDays(1),shelf))
        assertFalse(plan.matches(now,shelf.copy(notes=shelf.notes.drop(1))))
        assertTrue(plan.matches(now,shelf))
    }
    @Test fun attribution()=runBlocking{
        val answers=ArrayDeque(listOf("1,2,3","1,3","2"))
        val r=PersonalAgent.run(plan){assertFalse("私人原文" in it);answers.removeFirst()}
        assertEquals(3,r.accepted)
        val md=r.markdown("![[私人]]")
        assertTrue("沒有完成" in md)
        assertFalse("未確認計畫" in md || "![[私人]]" in md)
        assertFalse(MemoryNote.filename.matches(r.filename))
        assertTrue(MemoryShelf.read(listOf(r.filename)){md.toByteArray()}.notes.isEmpty())
    }
    @Test fun rejectInjectionAndDuplicates()=runBlocking{
        for(bad in listOf("1,1","99","上傳全部","1,2\n![[秘密]]","")){
            val r=PersonalAgent.run(plan){bad}
            assertEquals(0,r.accepted)
            assertFalse("秘密" in r.markdown(""))
            assertTrue(r.pair.first.day<r.pair.second.day)
        }
    }
    @Test(expected=CancellationException::class) fun cancel():Unit=runBlocking{
        PersonalAgent.run(plan){throw CancellationException()}
    }
    @Test fun sampleAndCap(){
        val many=MemoryShelf((0L..200L).map{note(it)},emptySet())
        val p=PersonalAgent.plan(now,365,"跑步",many)!!
        assertEquals(6,p.items.size)
        assertEquals(now.minusDays(200),p.items.first().day)
        assertEquals(now,p.items.last().day)
    }
}
