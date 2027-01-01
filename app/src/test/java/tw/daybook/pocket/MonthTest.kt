package tw.daybook.pocket

import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MonthTest {
    private val today=LocalDate.of(2027,1,1)
    private val dec=YearMonth.of(2026,12)
    private fun note(date:LocalDate,text:String,hour:Int=8):MemoryNote{
        val entry=Entry(date.atTime(hour,15),Origin.DICTATION,"不外送的原文")
        return MemoryNote.parse(entry.filename,entry.markdown(Draft(text,"計畫飛行"),true))!!
    }
    private fun shelf(vararg items:MemoryNote)=MemoryShelf(items.toList(),emptySet())
    private val a=note(dec.atDay(1),"我在 #嘉義公園 慢跑。")
    private val b=note(dec.atDay(31),"陪家人去 #嘉義公園 散步。")
    private val c=note(today,"今年想多看書。")
    @Test fun calendarRolloversAndEmptyMonths() {
        assertEquals(dec,YearMonth.from(today).minusMonths(1))
        assertNull(MonthAgent.plan(today,dec,shelf(c)))
        assertNull(MonthAgent.plan(today,dec.plusMonths(2),shelf(c)))
        val leap=YearMonth.of(2028,2)
        val plan=MonthAgent.plan(LocalDate.of(2028,3,1),leap,shelf(note(leap.atDay(29),"閏日散步。")))!!
        assertEquals(leap.atDay(29),plan.until)
        assertTrue(plan.complete)
        val recent=MonthAgent.plan(today,dec.plusMonths(1),shelf(a,b,c))!!
        assertFalse(recent.complete)
        assertEquals(listOf(c),recent.items)
        assertEquals(today,recent.until)
    }
    @Test fun distributedSamplingAndGroundedTheme()=runBlocking {
        val many=(1..31).map {note(dec.atDay(it),"寫下第 $it 天的圖文。",9)}+listOf(a,b,c)
        val p=MonthAgent.plan(today,dec,shelf(*many.toTypedArray()))!!
        assertEquals(33,p.total)
        assertEquals(31,p.days)
        assertTrue(p.items.size in 5..7)
        assertTrue(a in p.items && b in p.items && c !in p.items)
        assertEquals("嘉義公園",p.topic)
        assertEquals(5,p.items.map {(it.day.dayOfMonth-1)/7}.distinct().size)
        val answer=MonthAgent.reflect(p){prompt->
            assertFalse("原文" in prompt && "不外送" in prompt || "計畫飛行" in prompt || "今年想多看書" in prompt)
            "1|嘉義公園"
        }
        assertTrue(answer.modelUsed && "嘉義公園" in answer.question)
    }
    @Test fun noRewriteOrStaleCommitEvenWhenAnUnselectedSourceChanges(){
        val extra=(1..7).map{note(dec.atDay(6),"行程 $it",it+8)}
        val all=(listOf(a,b)+extra)
        val original=shelf(*all.toTypedArray())
        val p=MonthAgent.plan(today,dec,original)!!
        assertTrue(p.matches(today,original))
        assertFalse(p.matches(today.plusDays(1),original))
        val hidden=extra.first{it !in p.items}
        assertFalse(p.matches(today,original.copy(notes=all.map {if(it==hidden) note(it.day,"內容已更改") else it})))
        val stored=MemoryShelf.read(listOf(p.filename)){error("do not load a reflection")}
        assertEquals("2026-12-拾日月反思.md",p.filename)
        assertTrue(dec in stored.months)
        assertNull(MonthAgent.plan(today,dec,original.copy(months=stored.months)))
        val md=p.markdown("想保留什麼？","![[外部]]","<img src=x>")
        assertFalse("![[外部]]" in md || "<img" in md || "計畫飛行" in md || "不外送" in md)
        assertTrue("source: monthly-reflection" in md && a.file.removeSuffix(".md") in md)
        assertThrows(IllegalArgumentException::class.java){p.markdown(" ","","")}
    }
    @Test fun unverifiedTextCannotEnterTheQuestion()=runBlocking {
        val p=MonthAgent.plan(today,dec,shelf(a,b,c))!!
        for(raw in listOf("1|出國旅行","2|慢跑","2|散步\n1|慢跑","0","1|[[危險]]")){
            assertFalse(MonthAgent.reflect(p){raw}.modelUsed)
        }
        assertFalse(MonthAgent.reflect(p){error("inference failure")}.modelUsed)
    }
    @Test fun longerVerbatimAnswerMustMatchTheSameSourceBeforeSelectingTheCommonWord()=runBlocking{
        val left=note(dec.atDay(3),"海港攝影的作品交給了 #青鳥工作室。")
        val right=note(dec.atDay(29),"小路書店展出了 #青鳥工作室 的海報。")
        val plan=MonthAgent.plan(today,dec,shelf(left,right))!!
        val selected=MonthAgent.reflect(plan){"1|海港攝影的作品交給了 #青鳥工作室"}
        assertTrue(selected.modelUsed && "「青鳥工作室」" in selected.question)
        assertFalse("海港攝影" in selected.question)
        for(s in listOf("2|海港攝影的作品交給了 #青鳥工作室","1|虛構活動 #青鳥工作室",
            "1|海港攝影的作品交給了 #青鳥工作室\n2|青鳥工作室","9|青鳥工作室")){
            assertFalse(MonthAgent.reflect(plan){s}.modelUsed)
        }
    }
    @Test fun dueAtFirstOfMonthAndOnlyOnceAheadOfWeekAndDay(){
        val now=today.atTime(20,0)
        assertNull(ReflectionGate.due(now,null,null,null,null))
        assertNull(ReflectionGate.due(now.minusMinutes(1),null,null,null,null,20,null))
        assertEquals(ScheduledReview.MONTH,ReflectionGate.due(now,20,null,20,null,20,null))
        assertEquals(ScheduledReview.WEEK,ReflectionGate.due(now,20,null,20,null,20,dec))
        assertEquals(ScheduledReview.DAY,ReflectionGate.due(now,20,null,null,null,20,dec))
        assertNull(ReflectionGate.due(now,20,today,null,null,20,dec))
        assertEquals(ScheduledReview.MONTH,ReflectionGate.due(now.plusDays(6),null,null,null,null,20,dec.minusMonths(1)))
    }
}
