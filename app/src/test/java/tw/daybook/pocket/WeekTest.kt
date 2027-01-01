package tw.daybook.pocket

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WeekTest {
    private val now=LocalDate.of(2027,1,1)
    private val week=BookWeek.of(now)
    private val last=week.previous()
    private fun note(day:LocalDate,s:String="河邊散步",hour:Int=9):MemoryNote {
        val n=Entry(day.atTime(hour,0),Origin.DICTATION,"不納入的逐字稿")
        return MemoryNote.parse(n.filename,n.markdown(Draft(s,"待辦原句"),true))!!
    }
    private val a=note(last.start,"我繞河堤慢跑三公里。")
    private val b=note(last.end,"傍晚慢跑四公里，很舒服。")
    private val c=note(now,"先前想晨跑，最後決定改成游泳。")
    private fun shelf(vararg items:MemoryNote)=MemoryShelf(items.toList(),emptySet())
    @Test fun weekIdentifierUsesMondayEvenAtNewYearOrLeapDay(){
        assertEquals(LocalDate.of(2026,12,28),week.start)
        assertEquals(LocalDate.of(2027,1,3),week.end)
        assertEquals("2026-12-28-拾日週反思.md",week.filename)
        assertEquals(week,BookWeek.of(week.end))
        assertEquals(LocalDate.of(2028,2,28),BookWeek.of(LocalDate.of(2028,2,29)).start)
        assertThrows(IllegalArgumentException::class.java){BookWeek(now)}
    }
    @Test fun completedWeekIsBoundedAndOneLatestPerDay(){
        val later=note(last.start,"咖啡時間。",18)
        val source=shelf(a,b,c,later,note(last.start.minusDays(1)),note(now.plusDays(1)))
        val plan=WeekAgent.plan(now,last,source)!!
        assertEquals(listOf(later,b),plan.items)
        assertEquals(3,plan.total)
        assertTrue(plan.complete)
        val preview=WeekAgent.plan(now,week,source)!!
        assertFalse(preview.complete)
        assertEquals(listOf(c),preview.items)
        assertNull(WeekAgent.plan(now,last,shelf(c)))
    }
    @Test fun neverIndexesWeeklyReflectionsOrOverwritesAnExistingOne(){
        val plan=WeekAgent.plan(now,last,shelf(a,b))!!
        val md=plan.markdown("想想今天？","回覆 ![[連結]]","<script>文字</script>")
        assertTrue(md.contains("source: weekly-reflection"))
        assertFalse("![[連結]]" in md || "<script>" in md || "不納入的逐字稿" in md || "待辦原句" in md)
        assertTrue("[["+a.file.removeSuffix(".md")+"]]" in md)
        val stored=MemoryShelf.read(listOf(last.filename)) {error("do not read generated content")}
        assertTrue(stored.notes.isEmpty() && stored.reflected.isEmpty() && last.start in stored.weeks)
        assertNull(WeekAgent.plan(now,last,shelf(a,b).copy(weeks=stored.weeks)))
        assertThrows(IllegalArgumentException::class.java){plan.markdown(" ","","")}
        assertThrows(IllegalArgumentException::class.java){plan.markdown("問題","字".repeat(2001),"")}
    }
    @Test fun staleDateOrDifferentSourcesCannotBeSaved(){
        val plan=WeekAgent.plan(now,last,shelf(a,b))!!
        assertTrue(plan.matches(now,shelf(b,a,c)))
        assertFalse(plan.matches(now.plusDays(3),shelf(b,a,c)))
        assertFalse(plan.matches(now,shelf(b)))
        assertFalse(plan.matches(now,shelf(a,b,note(last.start,"不同版本",15))))
        assertFalse(plan.matches(now,shelf(a,b).copy(weeks=setOf(last.start))))
    }
    @Test fun atMostSevenDaysOneCallAndOnlyApprovedExcerpts()=runBlocking {
        val entries=(0L..6L).map {note(last.start.plusDays(it),"在河堤散步，拍了一張照片。")}
        val plan=WeekAgent.plan(now,last,shelf(*entries.toTypedArray()))!!
        var calls=0
        val pair=WeekAgent.related(plan){SentenceEncoder{floatArrayOf(1f,0f)}}
        val result=WeekAgent.reflect(plan,pair){p->
            calls++
            assertFalse("待辦原句" in p || "不納入的逐字稿" in p || ".md" in p)
            "1|河堤散步"
        }
        assertEquals(1,calls)
        assertTrue(result.modelUsed && "河堤散步" in result.question)
        assertNotNull(pair)
        assertEquals(7,plan.items.size)
    }
    @Test fun weeklyFailuresStayLocalAndPriorDecisionCannotReturn()=runBlocking {
        val plan=WeekAgent.plan(now,week,shelf(c))!!
        assertNull(WeekAgent.related(plan){error("do not open model")})
        for (out in listOf("0","2|游泳","1|晨跑","1|前往外太空","1|![[游泳]]","1|游泳\n1|游泳")) {
            assertFalse(WeekAgent.reflect(plan,null){out}.modelUsed)
        }
        assertTrue(WeekAgent.reflect(plan,null){"1|游泳"}.modelUsed)
        assertFalse(WeekAgent.reflect(plan,null){throw IllegalStateException()}.modelUsed)
    }
    @Test fun weeklyOptInTakesPriorityOnlyOnceAndBothOffByDefault(){
        val first=last.end.plusDays(1).atTime(20,0)
        assertNull(ReflectionGate.due(first,null,null,null,null))
        assertNull(ReflectionGate.due(first.minusMinutes(1),null,null,20,null))
        assertEquals(ScheduledReview.WEEK,ReflectionGate.due(first,20,null,20,null))
        assertEquals(ScheduledReview.DAY,ReflectionGate.due(first,20,null,20,last.start))
        assertNull(ReflectionGate.due(first,20,first.toLocalDate(),20,last.start))
        assertEquals(ScheduledReview.WEEK,ReflectionGate.due(LocalDateTime.of(now,first.toLocalTime()),null,null,20,last.previous().start))
        assertNull(ReflectionGate.due(first,null,null,20,week.start))
    }
}
