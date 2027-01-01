package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class GraphTest {
    private val day=LocalDate.of(2027,1,1)
    private fun note(ago:Int,body:String,task:String="",hour:Int=10):MemoryNote {
        val n=Entry(day.minusDays(ago.toLong()).atTime(hour,0),Origin.TEXT,"私密原文 #密碼")
        return MemoryNote.parse(n.filename,n.markdown(Draft(body,task),true))!!
    }
    private val a=note(20,"海港攝影的作品交給了 #青鳥工作室。")
    private val b=note(2,"小路書店展出了 #青鳥工作室 的海報。")
    private val c=note(1,"下午帶小狗散步。","下週拜訪 #青鳥工作室")
    private val q="海港攝影和小路書店有什麼關聯？"
    private val rows=listOf(a,b,c)
    private fun shelf(notes:List<MemoryNote>)=MemoryShelf(notes,emptySet())
    private val none:suspend(SeedRequest)->Retrieval={Retrieval(emptyList(),IndexMode.HYBRID)}
    private suspend fun ask(question:String=q,notes:List<MemoryNote> = rows,model:String="1|青鳥工作室")=
        GraphAgent.ask(shelf(notes),question,day,null,none){model}

    @Test fun twoSourcesNeedNotContainBothTargets()=runBlocking{
        assertFalse(NoteSearch(rows).find("海港攝影").contains(b))
        var calls=0
        val turn=GraphAgent.ask(shelf(rows),q,day,null,{error("No vector needed")}){p->
            calls++
            assertFalse("私密原文" in p || "下週" in p || a.file in p)
            assertTrue("海港攝影" in p && "小路書店" in p)
            "1|青鳥工作室"
        }
        assertTrue(turn.fromModel)
        assertEquals(1,calls)
        assertEquals("青鳥工作室",turn.trail!!.via)
        assertEquals(listOf(a,b),turn.answers.map {it.hit.note})
        assertTrue(turn.answers.all {it.quote in it.hit.note.summary && "青鳥工作室" in it.quote})
        assertFalse(turn.matches(shelf(listOf(b,c))))
    }
    @Test fun connectorInAnActualTopicDoesNotSplitTheName()=runBlocking {
        for(place in listOf("中和圖書館","和平公園","永和")){
            val notes=listOf(note(2,"上午前往 #$place。"),note(7,"經過 #$place 拍照。"))
            val t=ask(place,notes,"1|$place")
            assertTrue(place,t.fromModel && t.trail?.via==place)
        }
        val notes=listOf(note(2,"中和圖書館收到 #新作集。"),note(7,"青年書店展出 #新作集。"))
        assertEquals("新作集",ask("中和圖書館和青年書店有什麼關聯？",notes,"1|新作集").trail?.via)
    }
    @Test fun scopeIsAppliedBeforeLinksAndDifferentDaysAreRequired()=runBlocking {
        assertTrue(ask("本週海港攝影與小路書店有什麼關聯").answers.isEmpty())
        assertTrue(ask(notes=listOf(a,c)).answers.isEmpty())
        assertTrue(ask(notes=listOf(a,note(20,b.summary,hour=12))).answers.isEmpty())
        assertTrue(ask(notes=listOf(a,note(-2,b.summary))).answers.isEmpty())
        assertTrue(ask("海港攝影和狗散步的關係").answers.isEmpty())
        assertTrue(ask("海港攝影與小路書店的下一步").answers.isEmpty())
    }
    @Test fun modelCannotInventAPathOrChooseAnInvalidIndex()=runBlocking {
        for(out in listOf("0","1|出國","9|青鳥工作室","1|青鳥工作室\n1|青鳥工作室","1|![[危險]]")){
            val t=ask(model=out)
            assertFalse(t.fromModel)
            assertTrue(t.answers.all {it.quote in it.hit.note.summary})
            assertFalse("出國" in t.message || "危險" in t.message)
        }
        assertTrue(ask(model="0").answers.isEmpty())
    }
    @Test fun markedAndUnmarkedConnectionsRespectExactEvidence()=runBlocking {
        val d=note(8,"攝影課結束後去了河堤，天色很亮。")
        val e=note(3,"夜間沿著河堤騎自行車。")
        val natural=ask("攝影課和自行車的關聯",listOf(d,e),"1|河堤")
        assertEquals("河堤",natural.trail?.via)
        val left=note(30,"沙灘的照片已存至 [[BlueAlbum]]。")
        val right=note(4,"學校借了 [[BlueAlbum]] 辦展覽。")
        assertEquals("BlueAlbum",ask("沙灘和學校的關聯",listOf(left,right),"1|BlueAlbum").trail?.via)
        assertTrue(ask("沙灘與學校的關聯",listOf(note(3,"沙灘，今天很開心"),note(1,"學校，今天很累"))).answers.isEmpty())
    }
    @Test fun semanticSeedStillNeedsARealSharedTerm()=runBlocking{
        val hit=RecallHit(a,a.summary,false,.78f,false,false,.78f)
        val turn=GraphAgent.ask(shelf(rows),"拍風景",day,null,{Retrieval(listOf(hit),IndexMode.HYBRID)}){"1|青鳥工作室"}
        assertTrue(turn.trail?.semantic==true && turn.fromModel)
        assertTrue(turn.message.contains("語意"))
        val wrong=GraphAgent.ask(shelf(rows),"本週拍風景",day,null,{Retrieval(listOf(hit),IndexMode.HYBRID)}){error("outside range")}
        assertTrue(wrong.answers.isEmpty())
    }
    @Test fun historicalRangeBeyondFourHundredAndNoRawOrPlanGraphTerms() {
        val entries=(0..432).associate {age->
            val e=Entry(day.minusDays(age.toLong()).atTime(11,30),Origin.TEXT,"#私密原文")
            e.filename to e.markdown(Draft("編號 $age 的紀錄。","待辦 #不應顯示"),true).toByteArray()
        }
        val short=MemoryShelf.read(entries.keys) {entries[it]}
        val archive=MemoryShelf.read(entries.keys,history=true) {entries[it]}
        assertEquals(400,short.notes.size)
        assertEquals(433,archive.notes.size)
        assertTrue(short.limited && !archive.limited)
        assertFalse(MemoryGraph(archive.notes).topics().any {it.word in listOf("不應顯示","私密原文")})
    }
    @Test fun cancellationStopsGraphGeneration() {
        assertThrows(CancellationException::class.java){runBlocking {
            GraphAgent.ask(shelf(rows),q,day,null,none){throw CancellationException()}
        }}
    }
}
