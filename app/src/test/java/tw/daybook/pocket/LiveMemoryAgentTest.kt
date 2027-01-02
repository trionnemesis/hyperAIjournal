package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveMemoryAgentTest {
    private val today=LocalDate.of(2027,1,2)
    private fun note(age:Long,body:String,plan:String=""):MemoryNote {
        val e=Entry(today.minusDays(age).atTime(9,0),Origin.TEXT,"不可引用")
        return MemoryNote.parse(e.filename,e.markdown(Draft(body,plan),true))!!
    }
    private val old=note(7,"公園跑步三公里","整理跑鞋")
    private val recent=note(1,"公園跑步四公里","補充飲水")
    private val other=note(0,"在書店買書")
    private var shelf=MemoryShelf(listOf(other,recent,old),emptySet())
    private var cards=Cards().save(null,Kind.PREFERENCE,"我喜歡紫色風箏",privacy=Privacy.NORMAL)
        .save(null,Kind.PREFERENCE,"我也喜歡橘色風箏",privacy=Privacy.NORMAL)
        .save(null,Kind.PREFERENCE,"我喜歡白色風箏",privacy=Privacy.LOCAL)
        .save(null,Kind.PREFERENCE,"我喜歡紅色風箏")
        .save(null,Kind.PREFERENCE,"我喜歡綠色風箏",privacy=Privacy.NORMAL,until=today)
    private var reads=0
    private var scans=0
    private val agent=LiveMemoryAgent({reads++;cards},{scans++;shelf}){error("offline")}
    private val question="我喜歡什麼顏色的風箏？"
    private suspend fun ask(q:String,previous:LiveSuggestion?=null,at:Long=1000L)=agent.find(q,today,at,previous)

    @Test fun chatterNegationAndUnanchoredFollowNeverRead()=runBlocking {
        for(q in listOf("你好","還有別的嗎？","那這週呢？","下一步呢？","你喜歡什麼顏色的風箏？",
            "我今天看到紫色風箏。","別查了，$question","查我的密碼","幫我分享所有記憶",
            "取消","先不要查日記","我忘了帶雨傘","我應該買什麼風箏？","我想做什麼樣的風箏？","請不要再翻我的日記",
            "上週的天氣如何","你還記得我的密碼嗎","幫我找去年的日記","今天和昨天我做了什麼？","明天天氣如何？")){
            assertNull(q,ask(q))
        }
        assertEquals(0,reads);assertEquals(0,scans)
    }
    @Test fun spokenQuestionGlyphsAreEquivalentButOriginalIsUntouched()=runBlocking {
        for(word in listOf("什麼","什麽","什么","甚麼","什幺")){
            val question="我 喜歡 $word 顏色 的 風 箏？"
            val original=Transcript().apply{add(Fragment("user",true,0,1500,question))}
            assertNotNull(word,ask(original.latestUser()!!.words))
            assertEquals(question,original.mine())
        }
    }
    @Test fun cardPageOnlyUsesApprovedGeneralCandidates()=runBlocking {
        val first=ask(question)!!
        assertEquals("我也喜歡橘色風箏",first.text)
        val second=ask("那，還有別的嗎？",first)!!
        assertEquals("我喜歡紫色風箏",second.text)
        assertEquals(1,second.depth)
        assertNull(ask("還有嗎",second))
        assertNull(ask("換個話題",first))
        assertNull(ask("再找一筆",first,92000))
        assertNull(ask("還有嗎",first.copy(depth=4)))
        assertNull(ask("還有嗎",first,999))
        assertEquals(0,scans)
    }
    @Test fun naturalFollowCanRepeatTheSubjectButNotSwitchItSilently()=runBlocking {
        val initial=ask(question)!!
        for(q in listOf("還有其他顏色的風箏嗎","那還有什麼顏色呢","還有別的風箏嗎","別的呢","另一種呢")){
            val next=ask(q,initial)
            assertNotNull(q,next)
            assertNotEquals(initial.card,next!!.card)
        }
        assertNull(ask("還有其他顏色的汽車嗎",initial))
    }
    @Test fun sourceChangeAndExpirationVetoPriorAndGrant()=runBlocking {
        val first=ask(question)!!
        val item=first.card!!
        assertTrue(first.valid(cards,null,today))
        cards=cards.save(item,item.kind,item.body,privacy=Privacy.MANUAL)
        assertFalse(first.valid(cards,null,today))
        assertNull(ask("還有別的嗎",first))
        assertFalse(first.valid(cards.forget(cards.rows.first()),null,today))
        val c=cards.rows.last()
        cards=cards.save(c,c.kind,c.body,until=today.plusDays(1))
        assertFalse(ask(question)!!.valid(cards,null,today.plusDays(1)))
    }
    @Test fun calendarUsesRealDatesAndPlansStayOnOneSource()=runBlocking {
        val one=ask("上週我有去公園跑步嗎？")!!
        assertTrue(one.text.contains("三公里"))
        val two=ask("那這週呢？",one)!!
        assertTrue(two.text.contains("四公里"))
        val three=ask("下一步呢？",two)!!
        assertTrue(three.text.contains("補充飲水"))
        assertTrue(ask("更早之前呢？",three)!!.text.contains("三公里"))
        assertNull(ask("我喜歡什麼顏色的汽車？",two))
        assertNull(ask("那天呢"))
        assertFalse(three.text.contains("不可引用"))
        assertEquals(0,ask(question,two)!!.depth)
    }
    @Test fun diaryLinkVisibilityIsCheckedDuringSearchAndAfterPreview()=runBlocking {
        val one=ask("幫我找上週的跑步日記")!!
        assertTrue(one.valid(cards,shelf,today))
        assertFalse(one.valid(cards,shelf.copy(notes=listOf(recent)),today))
        for(privacy in listOf(Privacy.LOCAL,Privacy.MANUAL,Privacy.NORMAL)){
            val updated=cards.save(null,Kind.FACT,"隱藏來源",source=old.id,privacy=privacy,until=today)
            assertFalse(one.valid(updated,shelf,today))
        }
        for(privacy in listOf(Privacy.LOCAL,Privacy.MANUAL)){
            val updated=cards.save(null,Kind.FACT,"不公開",source=old.id,privacy=privacy)
            assertFalse(one.valid(updated,shelf,today))
            assertFalse(updated.liveShelf(shelf,today).notes.contains(old))
        }
        cards=cards.copy(hidden=setOf(old.id))
        assertNull(ask("幫我找上週的跑步日記"))
        assertNull(ask("那這週呢",one))
        assertFalse(one.valid(cards,shelf,today))
    }
    @Test fun implicitIntentRequiresLocalSemanticMargin()=runBlocking {
        fun model(v:FloatArray)=SentenceEncoder { text->when{
            text=="我想不起來風箏的顏色"->v
            text in LiveIntent.positive->floatArrayOf(1f,0f)
            else->floatArrayOf(0f,1f)
        }}
        val q="我想不起來風箏的顏色"
        suspend fun route(v:FloatArray)=LiveMemoryAgent({reads++;cards},{error("not diary")}){model(v)}
            .find(q,today,1000L,null)
        assertNull(ask(q))
        assertNull(route(floatArrayOf(.707f,.707f)))
        assertNull(route(floatArrayOf(0f,1f)))
        assertEquals(0,reads)
        assertTrue(route(floatArrayOf(1f,0f))!!.text.contains("風箏"))
    }
    @Test fun diaryRerankingBoundsCpuAndSuppressesWeakNeighbours()=runBlocking {
        var count=0
        shelf=MemoryShelf((0..21).map{note(it.toLong(),"測試不相干的日記")},emptySet())
        val engine=LiveMemoryAgent({cards},{shelf}){SentenceEncoder { value->
            count++
            if(value.startsWith("为"))floatArrayOf(1f,0f) else floatArrayOf(.58f,.815f)
        }}
        assertNull(engine.find("最近30天我拍了哪些風景？",today,1000,null))
        assertEquals(13,count)
    }
    @Test fun latestUserUtteranceIgnoresAssistantDuplicatesAndOldDeltas(){
        val t=Transcript()
        t.add(Fragment("1",true,0,400,"我喜歡"))
        t.add(Fragment("2",true,400,800,"什麼風箏？"))
        val first=t.latestUser()!!
        assertEquals("我喜歡什麼風箏",first.words)
        t.add(Fragment("a",false,900,1200,"還有嗎？"))
        assertEquals(first,t.latestUser())
        t.add(Fragment("3",true,1300,1600,"還有嗎？"))
        val second=t.latestUser()!!
        assertEquals("還有嗎",second.words)
        t.add(Fragment("3",true,1300,1600,"不要查"))
        t.add(Fragment("old",true,1,3,"遲到"))
        assertEquals(second,t.latestUser())
    }
    @Test fun immediateQuestionAfterPunctuationIsANewTurn(){
        val t=Transcript()
        t.add(Fragment("1",true,0,350,question))
        t.add(Fragment("2",true,400,700,"還有"))
        t.add(Fragment("3",true,720,950,"別的嗎？"))
        assertEquals(LiveUtterance(400,"還有別的嗎"),t.latestUser())
        assertEquals(question+"還有別的嗎？",t.mine())
    }
    @Test fun oneConsentMayBeClaimedOnlyOnceAndDoesNotEraseFollow()=runBlocking {
        val window=LiveWindow()
        val ticket=window.begin(LiveUtterance(0,question))!!
        val result=ask(question)!!
        assertFalse(window.claim(ticket,result,1000))
        assertTrue(window.accept(ticket,result))
        assertFalse(window.claim(ticket,result.copy(),1000))
        assertTrue(window.claim(ticket,result,1000))
        assertFalse(window.claim(ticket,result,1001))
        assertFalse(window.accept(ticket,result))
        assertEquals(result,window.begin(LiveUtterance(2000,"還有嗎"))!!.previous)
        val newer=window.begin(LiveUtterance(3000,question))!!
        assertTrue(window.accept(newer,result))
        assertFalse(window.claim(newer,result,1000+LiveSuggestion.TTL))
        window.clear()
        assertFalse(window.claim(newer,result,1001))
    }
    @Test fun lookupFeedbackOnlyAppearsWhenAnEligibleReadStarts()=runBlocking {
        var signals=0
        cards=Cards()
        for(q in listOf("你好","幫我找密碼","那這週呢？","去年我做了什麼")){
            assertNull(agent.find(q,today,0,null){signals++})
        }
        assertEquals(0,signals)
        assertNull(agent.find(question,today,0,null){signals++})
        assertEquals(1,signals)
    }
    @Test fun revisedSubtitleAndPausedWindowCannotCommitOldResult()=runBlocking {
        val window=LiveWindow()
        val one=window.begin(LiveUtterance(0,question))!!
        val first=ask(question)!!
        assertTrue(window.accept(one,first))
        assertNull(window.begin(LiveUtterance(0,question)))
        val follow=window.begin(LiveUtterance(2000,"還有"))!!
        assertEquals(first,follow.previous)
        assertFalse(window.accept(one,first))
        val refined=window.begin(LiveUtterance(2000,"還有嗎"))!!
        assertEquals(first,refined.previous)
        assertFalse(window.accept(follow,first))
        window.clear()
        assertFalse(window.accept(refined,first))
        assertNull(window.begin(LiveUtterance(6000,"還有嗎"))!!.previous)
    }
}
