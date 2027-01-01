package tw.daybook.pocket

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SpokenRecallTest {
    private val today=LocalDate.of(2027,1,1)
    private fun row(day:Int,summary:String,plan:String="",hour:Int=6):MemoryNote{
        val e=Entry(today.minusDays(day.toLong()).atTime(hour,0),Origin.TEXT,"不要引用原文 散步")
        return requireNotNull(MemoryNote.parse(e.filename,e.markdown(Draft(summary,plan),true)))
    }
    private val early=row(11,"傍晚沿著河堤慢跑四公里，流汗後心情輕鬆多了。","下次搭車")
    private val late=row(6,"我在河堤慢跑三公里，回到家比昨天早。")
    private val stay=row(0,"今天在沙發看書。","明天慢跑")
    private val source=MemoryShelf(listOf(late,stay,early,row(2,"上班前慢跑。"),row(8,"睡到中午。","下週慢跑")),emptySet())
    private fun find(q:String,prior:RecallTurn?=null,shelf:MemoryShelf=source)=SpokenRecall.direct(shelf,q,today,prior)
    @Test fun answersContainBothDatesAndVerbatimFullPassages(){
        for(q in listOf("上個星期，我有去慢跑嗎？","上個星期我有去慢跑了","上禮拜的慢跑","上週慢跑")){
            val turn=requireNotNull(find(q)){q}
            assertEquals(listOf(early,late),turn.answers.map {it.hit.note})
            assertEquals(listOf(early.summary,late.summary),turn.answers.map {it.quote})
            assertTrue(turn.direct && !turn.fromModel && turn.calls==0 && turn.passes==1)
            assertTrue(turn.answers.all {turn.query.permits(it.hit)})
            assertEquals("2026-12-21的日記，傍晚沿著河堤慢跑四公里，流汗後心情輕鬆多了。2026-12-26的日記，我在河堤慢跑三公里，回到家比昨天早。",SpeechText.reply(turn))
        }
    }
    @Test fun clearDateOnlyAndFollowUpAreScoped(){
        val a=requireNotNull(find("今天做了什麼？"))
        assertEquals(stay,a.answers.single().hit.note)
        val plan=requireNotNull(find("下一步呢？",a))
        assertEquals(stay.plan,plan.answers.single().quote)
        assertTrue(plan.answers.single().hit.plan)
        val last=requireNotNull(find("本週慢跑"))
        assertEquals(listOf(early,late),find("更早之前呢？",last)!!.answers.map {it.hit.note})
    }
    @Test fun dateOnlyFollowupsUseNearestRecordedDayAndDoNotInferALostTopic(){
        val a=requireNotNull(find("今天做了什麼？"))
        val b=requireNotNull(find("更早之前呢？",a))
        assertTrue(b.query.follow && b.direct && b.calls==0)
        assertEquals(today.minusDays(2),b.answers.single().hit.note.day)
        val c=requireNotNull(find("更早之前呢？",b))
        assertEquals(late,c.answers.single().hit.note)
        assertEquals(b.answers.single().hit.note,find("後來呢？",c)!!.answers.single().hit.note)
        assertNull(find("隔天呢？",c))
        val old=source.copy(notes=listOf(early,late))
        assertNull(find("更早之前呢？",a,old))
        assertTrue(SpokenRecall.calendarFollow("更早之前呢？",a))
        assertFalse(SpokenRecall.calendarFollow("下一步呢？",a))
        assertFalse(SpokenRecall.calendarFollow("更早之前呢？",find("上週慢跑")))
        assertFalse(SpokenRecall.calendarFollow("之前有沒有看書",a))
    }
    @Test fun neverFastTrackGraphWeakMatchesPlanLeakOrUnrecognizedPeriods(){
        for(q in listOf("河堤跟慢跑的關聯","寵物生病就診","去年慢跑","上星期三的慢跑",
            "今天慢跑","上週散步","明天","去","我今天沒有慢跑嗎","2027-02-29 的慢跑","上週慢跑幾次","更早之前呢？")){
            assertNull(q,find(q))
        }
        assertNull(find("上週慢跑",shelf=MemoryShelf(emptyList(),emptySet())))
    }
    @Test fun duplicatesDoNotSuppressFreshnessChecks(){
        val turn=find("上週慢跑")!!
        assertFalse(turn.matches(source.copy(notes=listOf(late))))
        assertFalse(turn.matches(source.copy(notes=listOf(row(11,"已修改。"),late))))
        val multiple=source.copy(notes=source.notes+row(7,"早晨慢跑。")+row(5,"陪朋友慢跑。"))
        val cut=find("上週慢跑",shelf=multiple)!!
        assertTrue(cut.limited)
        assertEquals(listOf(6L,5L),cut.answers.map{today.toEpochDay()-it.hit.note.day.toEpochDay()})
    }
    @Test fun directMatchesStayLiteralAndNeverDropNegations(){
        val neg=row(5,"原本要慢跑，最後決定改成休息。")
        val data=source.copy(notes=listOf(neg))
        assertEquals(neg.summary,find("上週慢跑",shelf=data)!!.answers.single().quote)
        assertNull(find("上週不想慢跑",shelf=data))
        assertNull(find("上週慢跑",shelf=data.copy(notes=listOf(row(5,"安".repeat(151)+"慢跑。")))))
    }
}
