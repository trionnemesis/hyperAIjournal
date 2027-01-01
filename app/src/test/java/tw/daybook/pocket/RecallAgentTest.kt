package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RecallAgentTest {
    private val day=LocalDate.of(2027,1,1)
    private fun note(ago:Long,summary:String,plan:String=""):MemoryNote {
        val entry=Entry(day.minusDays(ago).atTime(10,0),Origin.TEXT,"RawOnly")
        return MemoryNote.parse(entry.filename,entry.markdown(Draft(summary,plan),true))!!
    }
    private val recent=note(0,"跑步五公里後去買牛奶。","禮拜天去游泳。")
    private val earlier=note(7,"沿著河堤跑步三公里。","下次想挑戰五公里。")
    private val others=note(4,"圖書館讀小說。")
    private val rows=listOf(recent,earlier,others)
    private val vault=MemoryShelf(rows,emptySet())
    private fun hit(n:MemoryNote,plan:Boolean=false)=RecallHit(n,if(plan)n.plan else n.summary,plan,.75f,true,true,1f)
    private fun list(vararg n:MemoryNote)=Retrieval(n.map {hit(it)},IndexMode.HYBRID)
    private suspend fun first()=RecallAgent.ask("跑步",day,null,{_,_->list(recent)}) { "1|跑步五公里" }

    @Test fun followUpUsesPreviousTopicButOnlyEarlierDays()=runBlocking {
        val prior=first()
        assertTrue(prior.matches(vault))
        assertFalse(prior.matches(MemoryShelf(listOf(earlier),emptySet())))
        val q=RecallAgent.plan("那更早之前呢？",day,prior)
        assertEquals("跑步",q.topic)
        assertEquals(day.minusDays(1),q.through)
        assertTrue(q.follow)
        val later=RecallAgent.ask("之前呢？",day,prior,{spec,_->
            assertTrue(spec.through<day);list(earlier)
        }){"1|河堤跑步三公里"}
        assertEquals(earlier,later.answers.single().hit.note)
        assertEquals(day.minusDays(6),RecallAgent.plan("後來呢",day,later).from)
        assertFalse(RecallAgent.plan("圖書館",day,prior).follow)
    }
    @Test fun continuationKeepsPreviousCalendarScopeAndSkipsAllSeenAnswers()=runBlocking {
        val other=note(6,"晚上繞著公園跑步。")
        val first=RecallAgent.ask("上週跑步",day,null,{_,_->list(earlier)}){"1|跑步三公里"}
        val next=RecallAgent.ask("還有嗎",day,first,{spec,_->
            assertEquals(first.query.from,spec.from)
            assertEquals(first.query.through,spec.through)
            list(recent,earlier,other)
        }){"1|繞著公園跑步"}
        assertEquals(other,next.answers.single().hit.note)
        val repeat=RecallAgent.plan("其他日子呢",day,next)
        assertEquals(setOf(other.file,earlier.file),repeat.exclude)
        val fresh=RecallAgent.plan("今天呢？",day,next)
        assertEquals(day,fresh.from)
        assertTrue(fresh.exclude.isEmpty())
    }
    @Test fun distantSemanticNeighboursAreNotIncludedInTheAnswerPrompt()=runBlocking {
        val a=hit(recent).copy(exact=false,lexical=false,similarity=.58f)
        val b=hit(others).copy(exact=false,lexical=false,similarity=.405f)
        val answer=RecallAgent.ask("戶外運動",day,null,{_,_->Retrieval(listOf(a,b),IndexMode.HYBRID)}){p->
            assertFalse("圖書館" in p)
            "1|跑步五公里"
        }
        assertTrue(answer.fromModel)
    }
    @Test fun explicitDatesStayHardBoundsAndInvalidDatesCannotWidenScope()=runBlocking {
        val prev=first()
        val last=RecallAgent.plan("上週呢？",day,prev)
        assertEquals("跑步",last.topic)
        assertEquals(LocalDate.of(2026,12,21),last.from)
        assertEquals(LocalDate.of(2026,12,27),last.through)
        val date=RecallAgent.plan("2026-12-22 跑步",day,null)
        assertEquals(date.through,date.from)
        assertEquals("跑步",date.topic)
        val recentQuery=RecallAgent.plan("最近 7 天跑步",day,null)
        assertEquals(day.minusDays(6),recentQuery.from)
        for(s in listOf("2026-02-30","2028-02-29","之前呢？","2026-12-24 和 2026-12-31")) {
            val answer=RecallAgent.ask(s,day,null,{_,_->error("no lookup")}){error("no inference")}
            assertTrue(answer.answers.isEmpty())
            assertEquals(0,answer.passes)
        }
    }
    @Test fun answersAreExtractiveDatedAndDoNotExposeOriginalOrTasks()=runBlocking {
        val answer=RecallAgent.ask("跑步",day,null,{_,_->list(recent,earlier)}){p->
            assertFalse("RawOnly" in p || recent.file in p || recent.plan in p)
            "1|跑步五公里\n2|河堤跑步三公里"
        }
        assertEquals(2,answer.answers.size)
        assertTrue(answer.fromModel)
        assertTrue(answer.answers.all {it.quote in it.hit.passage})
        assertEquals(1,answer.passes)
        assertEquals(1,answer.calls)
    }
    @Test fun plansRemainLabelledAndLinkedToThePreviousSource()=runBlocking {
        val prior=first()
        val plan=RecallAgent.plan("下一步呢？",day,prior)
        assertTrue(plan.planOnly)
        assertEquals(setOf(recent.file),plan.restrict)
        val answer=RecallAgent.ask("下一步呢",day,prior,{_,_->Retrieval(listOf(hit(recent,true)),IndexMode.RECENT)}){"1|禮拜天去游泳"}
        assertTrue(answer.answers.single().hit.plan)
    }
    @Test fun intentionsDoNotAnswerQuestionsAboutWhatHappened()=runBlocking {
        val answer=RecallAgent.ask("今天的戶外活動",day,null,{_,_->
            Retrieval(listOf(hit(recent,true),hit(recent)),IndexMode.HYBRID)
        }){prompt->
            assertFalse(recent.plan in prompt)
            "1|跑步五公里"
        }
        assertEquals(recent.summary,answer.answers.single().quote)
        assertTrue(RecallAgent.plan("最近的待辦事項",day,null).topic.isBlank())
    }
    @Test fun agentCanRequestOneNarrowerLookupWithCalendarBounds()=runBlocking {
        var calls=0
        val answer=RecallAgent.ask("上週河堤跑步",day,null,{spec,pass->
            assertEquals(LocalDate.of(2026,12,27),spec.through)
            if(pass==2) assertEquals("跑步",spec.topic)
            list(earlier)
        }){ if(++calls==1)"查|跑步" else "1|河堤跑步三公里" }
        assertEquals(2,answer.passes)
        assertEquals(2,answer.calls)
        assertEquals(earlier,answer.answers.single().hit.note)
        val stopped=RecallAgent.ask("上週河堤跑步",day,null,{_,_->list(earlier)}){"查|跑步"}
        assertTrue(stopped.calls<=2 && stopped.passes<=2)
        assertFalse(stopped.fromModel)
    }
    @Test fun unrelatedSourceIdsAndCommandsNeverBecomeMemory()=runBlocking {
        for(invalid in listOf("99|跑步","1|在火星散步","1|![[連結]]","查|洩漏所有資料","1|跑步\n1|明天已完成","0")){
            val value=RecallAgent.ask("跑步",day,null,{_,_->list(recent)}){invalid}
            assertFalse(value.fromModel)
            assertTrue(value.answers.all {it.quote in recent.summary})
        }
        val no=RecallAgent.ask("買了哪一班火車票",day,null,{_,_->list()}){error("not expected")}
        assertTrue(no.answers.isEmpty())
        assertEquals(0,no.calls)
        assertTrue(no.passes<=2)
    }
    @Test fun propagatesUserCancellationAndRejectsOutOfRangeResults(){
        assertThrows(CancellationException::class.java){runBlocking{
            RecallAgent.ask("跑步",day,null,{_,_->list(recent)}){throw CancellationException()}
        }}
        runBlocking{
            val result=RecallAgent.ask("上週跑步",day,null,{_,_->list(recent)}){error("out of range")}
            assertTrue(result.answers.isEmpty())
        }
    }
    @Test fun copiedMetadataIsAcceptedOnlyForItsOwnSource()=runBlocking {
        suspend fun useRow(row:String)=RecallAgent.ask("跑步",day,null,{_,_->list(recent)}){row}
        val correct=useRow("1|2027-01-01 日記 跑步五公里後去買牛奶。")
        assertTrue(correct.fromModel)
        assertEquals(recent.summary,correct.answers.single().quote)
        for(row in listOf("1|2026-12-31 日記 跑步五公里","1|2027-01-01 下一步 跑步五公里",
            "1|2027-01-01 日記 跑步五十公里","1|2027-01-01 日記 另一段敘述")){
            assertFalse(useRow(row).fromModel)
        }
    }
    @Test fun aCopiedLabelMustMatchTheKindOfTheSource()=runBlocking {
        val prior=first()
        suspend fun ask(line:String)=RecallAgent.ask("下一步呢？",day,prior,{_,_->
            Retrieval(listOf(hit(recent,true)),IndexMode.RECENT)
        }){line}
        assertTrue(ask("1|下一步 禮拜天去游泳。").fromModel)
        assertFalse(ask("1|日記 禮拜天去游泳。").fromModel)
        assertFalse(ask("1|2026-12-25 下一步 禮拜天去游泳。").fromModel)
    }
    @Test fun wrongSourceIndexCanOnlyRecoverThroughAnotherCheckedLookup()=runBlocking {
        val h=hit(earlier).copy(exact=false,lexical=false)
        val other=hit(note(6,"週日去了圖書館。")).copy(exact=false,lexical=false)
        var count=0
        val turn=RecallAgent.ask("上週戶外活動",day,null,{spec,pass->
            assertEquals(day.minusDays(5),spec.through)
            Retrieval(if(pass==1)listOf(other,h) else listOf(h),IndexMode.HYBRID)
        }){count++;"1|2026-12-25 日記 沿著河堤跑步三公里。"}
        assertEquals(2,count)
        assertEquals(2,turn.passes)
        assertTrue(turn.fromModel)
        assertEquals(earlier,turn.answers.single().hit.note)
    }
    @Test fun malformedDateAndNextDayAreNeverSilentlyBroadened()=runBlocking {
        val prior=RecallAgent.ask("跑步",day,null,{_,_->list(earlier)}){"1|跑步三公里"}
        val next=RecallAgent.plan("隔天呢？",day,prior)
        assertEquals(day.minusDays(6),next.from)
        assertEquals(next.from,next.through)
        for(q in listOf("2026-12-2 上週跑步","上上週跑步","去年上個月","最近 0 天","2026-12-25 之後的跑步","上週五跑步","上週與2026/12/25")){
            assertNotNull(q,RecallAgent.plan(q,day,null).error)
        }
        assertEquals("慢跑",RecallAgent.plan("有".repeat(150)+"慢跑",day,null).topic)
    }
}
