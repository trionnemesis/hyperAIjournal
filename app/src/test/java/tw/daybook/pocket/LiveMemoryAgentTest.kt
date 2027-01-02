package tw.daybook.pocket

import java.time.LocalDate
import tw.daybook.memory.*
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
    /** Seed an explicitly chosen earlier result for the domain-level routing tests. */
    private suspend fun LiveMemoryAgent.find(q:String,day:LocalDate,at:Long,last:LiveSuggestion?,
                                             onLookup:()->Unit={}):LiveSuggestion? {
        val window=MemorySession<LiveSuggestion>({at},{day},{SessionScope("test",Mode.LIVE)})
        if(last!=null){
            val prior=window.begin(Utterance(0,"seed"))!!
            window.retrieve(prior){tw.daybook.memory.Proposal(last,last.source().evidence)}
        }
        val ticket=window.begin(Utterance(1,q)) ?: return null
        return dispatch(window,ticket,day,at,onLookup=onLookup).value
    }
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
        assertEquals(LiveUtterance(400,"還有別的嗎",through=720),t.latestUser())
        assertEquals(question+"還有別的嗎？",t.mine())
    }
    private var now=1000L
    private var mode=Mode.LIVE
    private val session=MemorySession<LiveSuggestion>({now},{today},{SessionScope("fixture",mode)})
    private suspend fun open(input:String,at:Long=0L):Pair<LiveSource,Preview> {
        val ticket=session.begin(LiveUtterance(at,input))!!
        val result=agent.dispatch(session,ticket,today,now).value!!
        return result.source() to session.preview(ticket)!!
    }
    @Test fun oneConsentMayBeClaimedOnlyOnceAndDoesNotEraseFollow()=runBlocking {
        val (source,item)=open(question)
        val out=session.authorize(item){source.reread(cards,shelf,today)}!!
        assertEquals("我也喜歡橘色風箏",out.text)
        assertNull(session.authorize(item){error("duplicate")})
        assertTrue(session.receipt(out.id,true))
        val (next,preview)=open("還有嗎",2000)
        assertEquals("我喜歡紫色風箏",preview.text)
        now+=session.limits.ttlMs
        assertNull(session.authorize(preview){next.reread(cards,shelf,today)})
        assertEquals(1,session.stats.received)
    }
    @Test fun sameWordsOnANewVersionCannotConsumeOldApproval()=runBlocking {
        val (source,item)=open(question)
        val row=cards.rows.first { it.body==item.text }
        cards=cards.save(row,row.kind,row.body)
        assertNull(session.authorize(item){source.reread(cards,null,today)})
        val (fresh,newPreview)=open(question,1)
        cards=cards.forget(cards.rows.first())
        assertNull(session.authorize(newPreview){fresh.reread(cards,null,today)})
        assertEquals(0,session.stats.issued)
    }
    @Test fun privateNeedsPausedSelectionAndLocalNeverPasses()=runBlocking {
        val manual=LiveSource.Card(cards.rows.first{it.privacy==Privacy.MANUAL})
        val sensitive=LiveSource.Card(cards.rows.first{it.privacy==Privacy.LOCAL})
        assertNull(session.manual(manual.evidence))
        mode=Mode.PAUSED
        assertNull(session.manual(manual.evidence,selected=false))
        assertNull(session.manual(sensitive.evidence))
        val p=session.manual(manual.evidence,selected=true)!!
        val delivery=session.authorize(p){manual.reread(cards,null,today)}!!
        assertEquals(Mode.PAUSED,delivery.mode)
        assertEquals(manual.evidence.text,delivery.text)
        assertTrue(session.stats.summary().contains("等待"))
        assertFalse(session.stats.summary().contains(delivery.text))
        assertTrue(session.receipt(delivery.id,false))
        assertTrue(session.stats.summary().contains("未確認 1 筆"))
    }
    @Test fun reviewedDiaryMustRemainVisibleUnchangedAndInRange()=runBlocking {
        val (source,item)=open("幫我找上週的跑步日記")
        val guarded=cards.save(null,Kind.FACT,"只有自己能看",source=old.id,privacy=Privacy.LOCAL)
        assertNull(session.authorize(item){source.reread(guarded,shelf,today)})
        val turn=ask("幫我找上週的跑步日記")!!.diary!!
        val hit=turn.answers.single().hit
        val custom=LiveSource.Diary(turn.query,hit,"只分享我校對的這句")
        mode=Mode.PAUSED
        session.clear()
        assertNull(custom.reread(cards,null,today))
        val edited=Entry(old.day.atTime(9,0),Origin.TEXT,"",old.id)
        val changed=MemoryNote.parse(old.file,edited.markdown(Draft("改過",""),true))!!
        val original=session.manual(custom.evidence)!!
        assertNull(session.authorize(original){custom.reread(cards,shelf.copy(notes=listOf(changed)),today)})
        assertNull(custom.reread(cards,shelf,old.day.minusDays(1)))
        assertNull(LiveSource.Diary(turn.query.copy(through=old.day.minusDays(1)),hit,"校對").reread(cards,shelf,today))
        val p=session.manual(custom.evidence)!!
        val out=session.authorize(p){custom.reread(cards,shelf,today)}!!
        assertEquals("只分享我校對的這句",out.text)
        assertTrue(session.receipt(out.id,true))
        assertTrue(session.stats.summary().contains("已確認收到 1 筆"))
        assertFalse(session.stats.summary().contains("校對"))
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
    @Test fun lateVetoPrefixRevokesPreviewWithoutStartingAFollow()=runBlocking {
        val t=Transcript()
        t.add(Fragment("ask",true,100,800,question))
        val one=session.begin(t.latestUser()!!)!!
        agent.dispatch(session,one,today,now)
        val preview=session.preview(one)!!
        t.add(Fragment("prefix",true,0,99,"不要查，"))
        val revised=session.begin(t.latestUser()!!)!!
        assertNull(revised.previous)
        assertNull(session.authorize(preview){error("stale")})
        assertNull(agent.dispatch(session,revised,today,now).value)
        assertEquals(1,reads)
    }
    @Test fun revisedSubtitleAndPausedWindowCannotCommitOldResult()=runBlocking {
        val one=session.begin(LiveUtterance(0,question))!!
        val first=agent.dispatch(session,one,today,now).value!!
        assertNull(session.begin(LiveUtterance(0,question)))
        val follow=session.begin(LiveUtterance(2000,"還有"))!!
        assertEquals(first,follow.previous)
        assertNull(session.preview(one))
        val refined=session.begin(LiveUtterance(2000,"還有嗎"))!!
        assertEquals(first,refined.previous)
        assertNull(session.retrieve(follow){error("old")})
        session.clear()
        assertNull(session.retrieve(refined){error("cleared")})
        assertNull(session.begin(LiveUtterance(6000,"還有嗎"))!!.previous)
    }
}
