package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LeadClipTest {
    private val day=LocalDate.of(2027,1,1)
    private val query=RecallQuery("散步",null,day)
    private val clause="吃過晚餐去河邊散步，"
    private val line=clause+"發現樹上有很多白鷺鷥。"
    private fun hit(text:String=line,whenDay:LocalDate=day):RecallHit{
        val e=Entry(whenDay.atTime(9,0),Origin.TEXT,"不應讀取的原文")
        val n=MemoryNote.parse(e.filename,e.markdown(Draft(text,""),true))!!
        return RecallHit(n,text,false,.73f,false,false,.73f)
    }
    private val first=hit()
    private val one=RecallTurn("散步",query,listOf(Citation(first,line)),true,1,1,"")

    @Test fun naturalBoundaryMayPrepareButOnlyAValidatedRowMayPublish()=runBlocking {
        var early=0
        var announced=0
        val rows=StreamRows(query,listOf(first),{candidate->
            assertEquals(one.answers.first(),candidate)
            early++
        }){announced++}
        rows.accept("1|"+clause.dropLast(1))
        assertEquals(0,early)
        rows.accept("，")
        assertEquals(1,early)
        assertEquals(0,announced)
        rows.accept(line.removePrefix(clause))
        assertEquals(1,early)
        assertEquals(0,announced)
        assertEquals(one.answers,rows.finish("1|"+line))
        assertEquals(1,announced)
    }

    @Test fun malformedEndNeverBecomesAnAnswerOrAnAuthorizedClip()=runBlocking<Unit> {
        val clip=LeadClip()
        val bytes=ShortArray(300){612}
        val ready=CompletableDeferred<Unit>()
        val rows=StreamRows(query,listOf(first),{
            clip.start(this,one){ready.complete(Unit);bytes}
        }){error("invalid line")}
        rows.accept("1|"+clause)
        withTimeout(3000){ready.await()}
        assertNull(clip.take(clause))
        rows.accept("這是杜撰")
        assertTrue(rows.finish("1|"+clause+"這是杜撰").isEmpty())
        clip.close()
        assertTrue(bytes.all{it.toInt()==0})
    }

    @Test fun neverPrepareAnAmbiguousPrefixAPlanCorrectionOrOutsideTheWindow()=runBlocking {
        val n=hit(clause+"後來改成去打球，沒有散步。")
        for(choices in listOf(listOf(first,hit()),listOf(n),listOf(first.copy(plan=true)),
            listOf(hit(whenDay=day.plusDays(1))),listOf(hit("出門散步。")))){
            val rows=StreamRows(query,choices,{error("not safe to start")}){}
            rows.accept("1|"+clause)
        }
    }

    @Test fun verifiedClipTransfersOnceAndCannotBeReusedForAnotherSource()=runBlocking {
        val clip=LeadClip()
        val a=ShortArray(300){621}
        clip.start(this,one){assertEquals(clause,it);a}
        clip.approve(one)
        assertNull(clip.take("其他"))
        assertSame(a,clip.take(clause))
        assertNull(clip.take(clause))
        clip.close()
        assertEquals(621,a.first().toInt())
        a.fill(0)
        val other=LeadClip()
        other.start(this,one){ShortArray(4){234}}
        val different=hit(whenDay=day.minusDays(1))
        other.approve(one.copy(answers=listOf(Citation(different,line))))
        assertNull(other.take(clause))
        other.close()
    }
}
