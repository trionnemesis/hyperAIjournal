package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HybridTest {
    private val today=LocalDate.of(2027,1,1)
    private fun note(days:Long,summary:String,plan:String=""):MemoryNote{
        val e=Entry(today.minusDays(days).atTime(18,0),Origin.TEXT,"不加入的原文")
        return MemoryNote.parse(e.filename,e.markdown(Draft(summary,plan),true))!!
    }
    private val a=note(0,"深夜翻來覆去，快天亮才睡著。","晚餐後整理相簿")
    private val b=note(3,"在球場慢跑。")
    private val noise=note(1,"看電影。")
    private val rows=listOf(a,b,noise)
    private fun fake(value:String)=when {
        "睡" in value || "失眠" in value -> floatArrayOf(1f,0f,0f,0f)
        "球場" in value || "運動" in value -> floatArrayOf(0f,1f,0f,0f)
        "相簿" in value || "照片" in value -> floatArrayOf(0f,0f,1f,0f)
        else -> floatArrayOf(0f,0f,0f,if("電影" in value)1f else -1f)
    }
    private fun index(notes:List<MemoryNote> =rows, cache:VectorMemo=VectorMemo())=
        HybridIndex(notes,cache){SentenceEncoder(::fake)}

    @Test fun vectorsFindParaphrasesWithNoLexicalMatchesAndKeepPlansSeparate()=runBlocking {
        index().use { engine ->
            assertTrue(engine.search("失眠",null,today,false).hits.isEmpty())
            assertEquals(a,engine.search("失眠",null,today).hits.single().note)
            val task=engine.search("照片",null,today).hits.single()
            assertTrue(task.plan)
            assertEquals(a.plan,task.passage)
            assertTrue(engine.search("照片",null,today,scope=PassageScope.SUMMARY).hits.isEmpty())
            assertTrue(engine.search("失眠",null,today,scope=PassageScope.PLAN).hits.isEmpty())
            assertEquals(task,engine.search("照片",null,today,scope=PassageScope.PLAN).hits.single())
            assertTrue(engine.search("原文",null,today).hits.isEmpty())
            assertTrue(engine.search("運動",today.minusDays(2),today).hits.isEmpty())
            assertEquals(b,engine.search("2026-12-29 運動",null,today).hits.single().note)
            assertTrue(engine.search("2027-02-30",null,today).hits.isEmpty())
        }
    }
    @Test fun changedOrDeletedTextNeverComesBackFromMemo()=runBlocking {
        val memo=VectorMemo()
        val first=index(rows,memo).use{it.search("失眠",null,today)}
        assertTrue(first.computed>0)
        val again=index(rows,memo).use{it.search("失眠",null,today)}
        assertEquals(0,again.computed)
        val replacement=MemoryNote.parse(a.file,Entry(today.atTime(18,0),Origin.TEXT,"",a.id).markdown(Draft("看電影。",""),false))!!
        val changed=index(listOf(replacement,b),memo).use {it.search("失眠",null,today)}
        assertTrue(changed.hits.isEmpty())
        assertTrue(changed.computed>0)
        val removed=index(emptyList(),memo).use{it.search("運動",null,today)}
        assertTrue(removed.hits.isEmpty())
        assertEquals(0,memo.size)
    }
    @Test fun datesAndLiteralSearchDoNotInitializeEncoder()=runBlocking {
        var opens=0
        HybridIndex(rows,VectorMemo()){ opens++;error("offline") }.use { engine ->
            assertEquals(a,engine.search("2027-01-01",null,today).hits.single().note)
            assertEquals(a,engine.search("",null,today).hits.first().note)
            assertEquals(b,engine.search("球場",null,today,false).hits.single().note)
            assertEquals(0,opens)
            val result=engine.search("球場",null,today)
            assertEquals(IndexMode.UNAVAILABLE,result.mode)
            assertEquals(b,result.hits.single().note)
            assertEquals(1,opens)
        }
    }
    @Test fun cancelledEncoderDoesNotFallThroughToKeywordSuccess(){
        assertThrows(CancellationException::class.java) {
            runBlocking {HybridIndex(rows,VectorMemo()){throw CancellationException()}.use {it.search("球場",null,today)}}
        }
    }
    @Test fun longTextKeepsExactTailAndForecastDoesNotPolluteDates()=runBlocking {
        val tail=note(2,"樹".repeat(5700)+"字尾辨識碼。")
        index(listOf(tail,note(-1,"字尾辨識碼。"))).use{ engine ->
            val result=engine.search("字尾辨識碼",null,today)
            assertEquals(tail,result.hits.single().note)
            assertTrue(result.hits.single().passage.contains("字尾辨識碼"))
        }
    }
}
