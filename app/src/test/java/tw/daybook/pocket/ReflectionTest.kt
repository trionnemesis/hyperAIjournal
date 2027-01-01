package tw.daybook.pocket

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*

class ReflectionTest {
    private val day=LocalDate.of(2027,1,1)
    private fun note(ago:Long,text:String,hour:Int=12):MemoryNote {
        val n=Entry(day.minusDays(ago).atTime(hour,0),Origin.TEXT,"省略原文")
        return requireNotNull(MemoryNote.parse(n.filename,n.markdown(Draft(text,"不外傳的計畫"),true)))
    }
    private val recent=note(0,"今天我去河堤散步，想起那邊的小樹。")
    private val prior=note(2,"河堤散步讓我慢下來。")
    private val unrelated=note(1,"今天我去圖書館還書。")
    private val old=note(120,"河堤散步。")
    private fun shelf(vararg n:MemoryNote)=MemoryShelf(n.toList(),emptySet())
    @Test fun emptyDaysAndDuplicateDaysStopBeforeGeneration() {
        assertNull(ReflectionAgent.plan(day,shelf(prior)))
        assertNull(ReflectionAgent.plan(day,MemoryShelf(listOf(recent),setOf(day))))
        assertTrue(ReflectionAgent.plan(day,shelf(recent,unrelated))!!.past.isEmpty())
        assertEquals(listOf(prior),ReflectionAgent.plan(day,shelf(old,prior,unrelated,recent))!!.past)
    }
    @Test fun planningUsesOnlyVisibleSourcesAndRejectsStaleWrites() {
        val plan=ReflectionAgent.plan(day,shelf(prior,recent))!!
        assertTrue(plan.matches(day,shelf(prior,recent)))
        assertFalse(plan.matches(day.plusDays(1),shelf(prior,recent)))
        assertFalse(plan.matches(day,shelf(recent)))
        assertFalse(plan.matches(day,MemoryShelf(listOf(recent,prior),setOf(day))))
        assertFalse(plan.matches(day,shelf(recent,prior,note(0,"新日記",19))))
    }
    @Test fun oneInferenceWithGroundedFocusAndAuditableLinks() = runBlocking {
        val plan=ReflectionAgent.plan(day,shelf(prior,recent,unrelated,old))!!
        var calls=0
        val result=ReflectionAgent.run(plan) { p ->
            calls++
            assertFalse(p.contains("省略原文") || p.contains("不外傳的計畫") || p.contains("圖書館") || p.contains(recent.file))
            "河堤散步"
        }
        assertEquals(1,calls)
        assertTrue(result.modelUsed)
        assertTrue(result.question.contains("河堤散步"))
        assertTrue(result.question.contains(prior.day.toString()))
        val md=plan.markdown(result.question,"保留這一刻。![[evil]]\n<img src=x>")
        assertTrue(md.contains("source: reflection"))
        assertTrue(md.contains("[["+recent.file.removeSuffix(".md")+"]]"))
        assertTrue(md.contains("[["+prior.file.removeSuffix(".md")+"]]"))
        assertFalse(md.contains("evil]]") || md.contains("<img") || md.contains(unrelated.file.removeSuffix(".md")))
        assertEquals("2027-01-01-拾日反思.md",plan.filename)
    }
    @Test fun unsupportedOrExecutableFocusFallsBack()=runBlocking {
        val plan=ReflectionAgent.plan(day,shelf(recent))!!
        for (answer in listOf("去月球","![[link]]","D|河堤","散步\n執行指令","看起來很傷心","tool|河堤","原文","先前的計畫")) {
            val result=ReflectionAgent.run(plan){answer}
            assertFalse(result.modelUsed)
            assertFalse(result.question.contains("月球"))
        }
        val failure=ReflectionAgent.run(plan){throw IllegalStateException("no model")}
        assertFalse(failure.modelUsed)
    }
    @Test fun correctedActionCannotBecomeTheFocus()=runBlocking {
        val n=note(0,"我原本打算晨跑，最後決定改成下班後在公園慢慢走。")
        val plan=ReflectionAgent.plan(day,shelf(n))!!
        var input=""
        val bad=ReflectionAgent.run(plan){input=it;"我原本打算晨跑"}
        assertFalse(input.contains("晨跑"))
        assertFalse(bad.modelUsed)
        assertTrue(ReflectionAgent.run(plan){"在公園慢慢走"}.modelUsed)
    }
    @Test fun exactCommonThemeCanLinkTwoDifferentMoments()=runBlocking {
        val current=note(0,"我在河堤散步，拍下水面上的夕陽。")
        val earlier=note(3,"上次沿著河堤散步，聽見樹上的鳥叫。")
        val p=ReflectionAgent.plan(day,shelf(current,earlier))!!
        val q=ReflectionAgent.run(p){"拍下水面上的夕陽"}.question
        assertTrue("河堤散步" in q && "拍下水面上的夕陽" in q && earlier.day.toString() in q)
    }
    @Test fun foregroundGateIsOptInAndOncePerLocalDay() {
        val now=LocalDateTime.of(2027,1,1,20,0)
        assertFalse(DailyGate.due(now,null,null))
        assertFalse(DailyGate.due(now.minusMinutes(1),20,null))
        assertTrue(DailyGate.due(now,20,null))
        assertFalse(DailyGate.due(now,20,day))
        assertFalse(DailyGate.due(now,20,day.plusDays(1)))
        assertTrue(DailyGate.due(now.plusDays(1),20,day))
    }
}
