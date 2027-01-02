package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

class WorkflowChoiceTest {
    private val day=LocalDate.of(2027,1,2)

    @Test fun onlyPersonalHistoryCanUseTheSecondBand(){
        for(s in listOf("我忘了我最愛的點心","我想不起平常點的飲料","我記不清喜歡的書名",
            "我記不清自己愛聽的樂器","我想不起來我最愛吃的早餐","我忘了上回寫過的目標"))
            assertTrue(s,LiveIntent.personalCue(LiveIntent.normalize(s)))
        for(s in listOf("我忘了這個字的讀音","我記不清大家愛聽的樂器","我想知道小狗愛吃的早餐",
            "我喜歡唱歌","別查我最喜歡的東西","我忘了他最愛的果汁","我忘了媽媽喜歡的書名"))
            assertFalse(s,LiveIntent.personalCue(LiveIntent.normalize(s)))
    }

    @Test fun draftListenAndConflictsDoNotReadOrReuseContext()=runBlocking {
        val f=WorkflowEngine<LiveSuggestion>({0L},{day},{SessionScope("fiction",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        var count=0L
        var reads=0
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡黃色風箏",privacy=Privacy.NORMAL)
        val agent=LiveMemoryAgent({reads++;cards},{error("no vault")}){error("no inference")}
        suspend fun ask(s:String,task:WorkflowTask){
            var actual:WorkflowTask?=null
            val r=agent.dispatch(f,f.begin(Utterance(++count,s))!!,day,0L,onTask={actual=it})
            assertEquals(s,task,actual)
            assertEquals(task.reads,r.value!=null)
        }
        ask("我喜歡什麼顏色的風箏",WorkflowTask.FACT)
        ask("先聽我說就好",WorkflowTask.LISTEN)
        ask("還有別的嗎",WorkflowTask.STOP)
        ask("請幫我整理成今天的日記草稿",WorkflowTask.DRAFT)
        ask("不要幫我整理成日記",WorkflowTask.STOP)
        ask("幫我找日記再整理成草稿",WorkflowTask.CLARIFY)
        ask("先聽我說，幫我查一下昨天的日記",WorkflowTask.CLARIFY)
        ask("不要查我的密碼，幫我整理成日記",WorkflowTask.STOP)
        assertEquals(1,reads)
        assertEquals(0,f.stats.issued)
    }

    @Test fun switchTasksWithFreshTopicsAndLimitPlanToReferencedNote()=runBlocking {
        fun note(offset:Long,name:String,plan:String):MemoryNote {
            val e=Entry(day.minusDays(offset).atTime(10,0),Origin.TEXT,"private")
            return MemoryNote.parse(e.filename,e.markdown(Draft(name,plan),true))!!
        }
        val today=note(0,"海邊拍照","洗照片")
        val yesterday=note(1,"公園散步","整理步數")
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡黃色風箏",privacy=Privacy.NORMAL)
        var scans=0
        val agent=LiveMemoryAgent({cards},{scans++;MemoryShelf(listOf(today,yesterday),emptySet())}){error("offline")}
        val flow=WorkflowEngine<LiveSuggestion>({0L},{day},{SessionScope("demo",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        var id=0L
        suspend fun query(q:String,task:WorkflowTask,tool:LiveSkill?):LiveSuggestion? {
            val t=flow.begin(Utterance(++id,q))!!
            var observed:WorkflowTask?=null
            val r=agent.dispatch(flow,t,day,0,routing=RoutingContext(false),onTask={observed=it})
            assertEquals(q,task,observed)
            assertEquals(q,tool?.id,r.trace.skill)
            assertEquals(if(tool==null)0 else 1,r.trace.calls)
            return r.value
        }
        query("我喜歡什麼顏色的風箏",WorkflowTask.FACT,LiveSkill.CARDS)
        assertNull(query("下一步呢",WorkflowTask.STOP,null))
        assertEquals(0,scans)
        val a=query("改查昨天的散步日記",WorkflowTask.SUMMARY,LiveSkill.SUMMARY)!!
        assertTrue(a.text.contains("公園散步"))
        val b=query("那下一步呢",WorkflowTask.PLAN,LiveSkill.PLAN)!!
        assertTrue(b.text.contains("整理步數"))
        assertEquals(setOf(yesterday.file),b.diary!!.query.restrict)
        val c=query("換查記憶卡，我喜歡什麼顏色的風箏",WorkflowTask.FACT,LiveSkill.CARDS)!!
        assertEquals(0,c.depth)
        assertEquals(2,scans)
        assertEquals(0,flow.stats.issued)
    }

    @Test fun oldOrInconsistentWireResultsNeverTriggerSearchOrLeakValues(){
        for(code in listOf(null,"","other","low_probability","bad_model","bad_schema","http_401","http_429","accepted ")){
            val r=DecisionAnswer.parse("recall",code)
            assertEquals(null,r.intent)
            assertFalse(r.reason==DecisionReason.ACCEPTED)
        }
        assertEquals("recall",DecisionAnswer.parse("recall","accepted").intent)
        assertEquals(DecisionReason.UNCLEAR,DecisionAnswer.parse("clarify","accepted").reason)
        assertEquals(DecisionReason.LEGACY,DecisionAnswer.parse("clarify",null).reason)
        assertEquals(DecisionReason.TIMEOUT,DecisionAnswer.parse("none","timeout").reason)
        assertEquals(DecisionReason.INVALID,DecisionAnswer.parse("private","accepted").reason)
        val paths=CallPaths()
        paths.record(DecisionAnswer.parse("clarify","http_429").reason)
        val summary=paths.summary(1)
        assertTrue(summary.contains("服務限流"))
        assertFalse(summary.contains("private") || summary.contains("http_429"))
    }

    @Test fun anAutomaticDialogIsOnlyAPreviewBoundToTheSameUtterance() {
        val turn=Utterance(34L,"幫我想想那件事")
        val p=PausePreview(turn,100)
        assertTrue(p.matches(turn,turn.words,110))
        assertFalse(p.matches(turn,"有改字",110))
        assertFalse(p.matches(turn.copy(start=33),turn.words,110))
        assertFalse(p.matches(null,turn.words,110))
        assertFalse(p.matches(turn,turn.words,4600))
        assertFalse(p.matches(turn,turn.words,99))
        val secret=turn.copy(words="我的信用卡")
        assertFalse(PausePreview(secret,100).matches(secret,secret.words,110))
        val other=turn.copy(speaker=Speaker.ASSISTANT)
        assertFalse(PausePreview(other,100).matches(other,other.words,110))
    }

    @Test fun diagnosticsDistinguishProviderFromTransportAndNeverInferSuccess() {
        val named=listOf("low_confidence","low_probability","refusal","bad_schema","bad_model",
            "bad_distribution","bad_json","transport","http_429","http_failure","http_401")
        val diagnoses=named.map{DecisionAnswer.parse("clarify",it)}
        assertEquals(named.size,diagnoses.map{it.reason}.toSet().size)
        assertTrue(diagnoses.all{it.intent==null && it.reason!=DecisionReason.INVALID})
        assertEquals(DecisionReason.EXPIRED,DecisionAnswer.failed(GatewayFailure(403)).reason)
        assertEquals(DecisionReason.TIMEOUT,DecisionAnswer.failed(java.net.SocketTimeoutException()).reason)
        assertEquals(DecisionReason.DEVICE,DecisionAnswer.failed(java.io.IOException("private")).reason)
        assertFalse(DecisionAnswer.failed(java.io.IOException("private")).explanation().contains("private"))
    }

    @Test fun explicitLocalSearchIsASeparateScopedActionAfterASemanticMiss()=runBlocking {
        val cards=Cards().save(null,Kind.PREFERENCE,"我最愛吃的早餐是蛋餅",privacy=Privacy.NORMAL)
        var opens=0
        var reads=0
        var now=13L
        var seq=0L
        val agent=LiveMemoryAgent({reads++;cards},{error("no diary")}){
            opens++
            SentenceEncoder { if(it in LiveIntent.positive)floatArrayOf(1f,0f) else floatArrayOf(0f,1f) }
        }
        val flow=WorkflowEngine<LiveSuggestion>({now},{day},{SessionScope("demo",Mode.LIVE)},
            LiveHarness.policy(setOf(LiveSkill.CARDS),true))
        val text="我想不起來我最愛吃的早餐"
        suspend fun miss():Turn<LiveSuggestion>{
            val t=flow.begin(Utterance(++seq,text))!!
            val r=agent.dispatch(flow,t,day,now)
            assertEquals(Outcome.NO_MATCH,r.trace.outcome)
            assertEquals(0,r.trace.calls)
            return t
        }
        val original=miss()
        assertEquals(LiveSkill.CARDS,LiveIntent.localOption(text))
        for(q in listOf("不要想我的早餐","我想知道水的沸點","幫我想想那件事","我忘了我的銀行密碼","還有嗎"))
            assertNull(LiveIntent.localOption(q))
        assertEquals(0,reads)
        val manual=flow.requestLocal(original)!!
        assertNull(flow.requestLocal(original))
        val result=agent.dispatch(flow,manual.turn,day,now,manual=manual)
        assertEquals(1,opens)
        assertEquals(1,reads)
        assertTrue(result.value!!.text.contains("蛋餅"))
        assertEquals(0,flow.stats.issued)
        assertNull(flow.requestLocal(manual.turn))
        assertNull(agent.dispatch(flow,manual.turn,day,now,manual=manual).value)
        val t2=miss()
        now+=90_000
        assertNull(flow.requestLocal(t2))
        val t3=miss()
        flow.clear()
        assertNull(flow.requestLocal(t3))
        val t4=miss()
        flow.replacePolicy(PolicyEngine())
        assertNull(flow.requestLocal(t4))
        assertEquals(1,reads)
    }
}
