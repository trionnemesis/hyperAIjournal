package tw.daybook.pocket

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

class MemoryIntelligenceTest {
    private val day=IntelligenceCases.date

    @Test fun theSubjectOutranksSharedPreferenceWordsAndNewness(){
        val rows=Cards().save(null,Kind.PREFERENCE,"羽球拍我選輕量型",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我慣用的網球鞋是白色",privacy=Privacy.NORMAL)
        assertEquals("羽球拍我選輕量型",Adaptive.recommend(rows.rows,"我想不起來我慣用的羽球拍",day).firstOrNull()?.body)
        assertTrue(Adaptive.recommend(rows.rows,"我想不起來我慣用的電鋼琴",day).isEmpty())
    }

    @Test fun synonymyAndPolarityCannotOverrideVisibility(){
        val cards=Cards().save(null,Kind.PREFERENCE,"我的自行車是深綠色",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我不喜歡紅色腳踏車",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我的腳踏車是紫色",privacy=Privacy.MANUAL)
            .save(null,Kind.PREFERENCE,"我的腳踏車是白色",privacy=Privacy.LOCAL)
            .save(null,Kind.PREFERENCE,"我的腳踏車是橘色",privacy=Privacy.NORMAL,until=day)
        assertEquals(listOf("我的自行車是深綠色"),
            Adaptive.recommend(cards.rows,"我喜歡什麼顏色的腳踏車",day).map{it.body})
    }

    @Test fun personalOralCueUsesOneQueryAndNeverAuthorizesDelivery()=runBlocking {
        val book=Cards().save(null,Kind.HABIT,"我平常用的是格紋筆記本",privacy=Privacy.NORMAL)
        val flow=WorkflowEngine<LiveSuggestion>({0L},{day},{SessionScope("synthetic",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        var reads=0
        var loads=0
        val agent=LiveMemoryAgent({reads++;book},{error("no diary")}) {
            loads++
            SentenceEncoder { s->when (s) {
                in LiveIntent.positive -> floatArrayOf(.61f,.7924f)
                in LiveIntent.negative -> floatArrayOf(.60f,.80f)
                else ->floatArrayOf(1f,0f)
            } }
        }
        val q="我一時記不起來自己慣用的筆記本"
        val turn=flow.begin(Utterance(1L,q))!!
        val result=agent.dispatch(flow,turn,day,0L)
        assertEquals(book.rows.first(),result.value?.card)
        assertEquals(q,turn.input.words)
        assertEquals(1,reads)
        assertEquals(1,loads)
        assertEquals(0,flow.stats.issued)
    }

    @Test fun separatePhysicalObjectsFromRecordsAndDeclineUnsafeInputs(){
        assertFalse(SpokenIntent.inspect("我用的筆記本是哪一種",null).input.request!!.journal)
        assertTrue(SpokenIntent.inspect("昨天日記裡記了什麼筆記本",null).input.request!!.journal)
        for(q in listOf("我忘記媽媽喜歡什麼","幫我推薦一下我常吃的早餐","不要查我最愛的電影",
            "我一時忘了要拿雨傘","我想知道他們慣用的滑鼠","我有點記不清自己的驗證碼",
            "我想不起來我慣用的\u200b密碼","我想起了別的事","欸，先聽我說")){
            val f=SpokenIntent.inspect(q,null)
            assertNull(f.topic)
            assertNull(SpokenIntent.localOption(q))
            assertNull(f.input.request)
        }
    }

    @Test fun optInDoesNotTurnOrdinaryStatementsIntoQueries()=runBlocking {
        val data=Cards().save(null,Kind.HABIT,"露營會帶野餐墊",privacy=Privacy.NORMAL)
            .save(null,Kind.HABIT,"露營時帶現金",privacy=Privacy.MANUAL)
            .save(null,Kind.HABIT,"露營住址在北方",privacy=Privacy.NORMAL)
            .save(null,Kind.HABIT,"林場過夜",privacy=Privacy.LOCAL)
        var now=0L
        var id=0L
        var reads=0
        var liveTicket:Turn<LiveSuggestion>?=null
        val flow=WorkflowEngine<LiveSuggestion>({now},{day},{SessionScope("lab",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        val window=ReminderWindow { now }
        val agent=LiveMemoryAgent({reads++;data},{error("no diary")}){error("no inference")}
        suspend fun run(q:String,selected:Set<LiveSkill> = LiveSkill.defaults,power:Boolean=true):SkillResult<LiveSuggestion>{
            val ticket=flow.begin(Utterance(++id,q))!!
            liveTicket=ticket
            return agent.dispatch(flow,ticket,day,now,selected,RoutingContext(semantic=power),reminders=window)
        }
        val first="我最近又想去露營了"
        assertNull(run(first).value)
        window.enable(true)
        assertNull(run(first,setOf(LiveSkill.PLAN)).value)
        assertNull(run(first,power=false).value)
        assertEquals(0,reads)
        val suggestion=run(first).value!!
        assertTrue(suggestion.proactive)
        assertNull(flow.preview(liveTicket!!,inline=true))
        assertEquals(suggestion.text,flow.preview(liveTicket)!!.text)
        assertEquals("露營會帶野餐墊",suggestion.text)
        assertNull(run("還有別的嗎").value)
        assertNull(run("我打算再去騎腳踏車").value)
        assertEquals(1,reads)
        window.enable(false)
        window.enable(true)
        now+=30_000
        assertNull(run(first).value)
        assertEquals(1,reads)
        assertNull(run("我有點想再去釣魚").value)
        now+=30_000
        assertNull(run("我又想去海邊拍照了").value)
        assertEquals(2,reads)
        assertEquals(2,window.attempts)
        assertEquals(0,flow.stats.issued)
        flow.close()
        window.close()
    }

    @Test fun reminderExamplesAndSilentControls(){
        for(q in IntelligenceCases.prompts)assertNotNull(q,SpokenIntent.inspect(q,null).topic)
        for(q in IntelligenceCases.quiet){
            val frame=SpokenIntent.inspect(q,null)
            assertNull(q,frame.topic)
            assertNull(q,frame.input.request)
        }
        assertFalse(SpokenIntent.maySuggestPaused("我最近又想去露營了"))
        assertFalse(SpokenIntent.maySuggestPaused("不要查我的露營"))
        assertTrue(SpokenIntent.maySuggestPaused("我喜歡什麼顏色的風箏？"))
        assertEquals("單車",SpokenIntent.inspect("我打算再去騎腳踏車",null).topic)
        assertEquals("情境提醒　嘗試 2 次、顯示 1 次。",
            CallPaths().summary(0,2,1).lines().single{it.startsWith("情境提醒")})
    }
}
