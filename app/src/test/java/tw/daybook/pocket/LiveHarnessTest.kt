package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

class LiveHarnessTest {
    private val day=LocalDate.of(2027,1,2)
    private var now=0L
    private var scope=SessionScope("fiction",Mode.LIVE)
    private var cards=Cards().save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.NORMAL)
        .save(null,Kind.PREFERENCE,"我也喜歡黃色風箏",privacy=Privacy.NORMAL)
        .save(null,Kind.PREFERENCE,"我喜歡灰色風箏",privacy=Privacy.MANUAL)
    private val entry=Entry(day.minusDays(1).atTime(9,0),Origin.TEXT,"NEVER_SHARE")
    private val note=MemoryNote.parse(entry.filename,entry.markdown(Draft("公園跑步三公里","準備飲水"),true))!!
    private var reads=0
    private var scans=0
    private val agent=LiveMemoryAgent({reads++;cards},{scans++;MemoryShelf(listOf(note),emptySet())}){
        error("no embedding for fixture")
    }
    private var index=0L
    private val q="我喜歡什麼顏色的風箏？"
    private fun flow(quick:Boolean,skills:Set<LiveSkill> = LiveSkill.defaults)=
        WorkflowEngine<LiveSuggestion>({now},{day},{scope},LiveHarness.policy(skills,quick))
    private suspend fun ask(f:WorkflowEngine<LiveSuggestion>,words:String):Pair<Turn<LiveSuggestion>,SkillResult<LiveSuggestion>>{
        val t=f.begin(Utterance(++index,words))!!
        return t to agent.dispatch(f,t,day,now)
    }

    @Test fun paidEntryRequiresBlankPageAndMatchesDisclosedSkills(){
        val selected=LiveSkill.defaults
        assertTrue(LiveHarness.quickAllowed(Space.WRITE,"",true,true))
        assertFalse(LiveHarness.quickAllowed(Space.CHAT,"",true,true))
        assertFalse(LiveHarness.quickAllowed(Space.WRITE,"未存",true,true))
        assertFalse(LiveHarness.quickAllowed(Space.WRITE," ",true,true))
        assertFalse(LiveHarness.quickAllowed(Space.WRITE,"",false,true))
        assertFalse(LiveHarness.quickAllowed(Space.WRITE,"",true,false))
        val all=LiveHarness.disclosure(selected)
        for(label in listOf("OpenAI","原音","計費","5 分鐘","一般卡直接顯示","同意","日記摘要","日記下一步"))
            assertTrue(label,all.contains(label))
        val off=LiveHarness.disclosure(emptySet())
        assertTrue(off.contains("不會自動搜尋"))
        assertFalse(off.contains("一般卡直接顯示"))
        val noCard=LiveHarness.disclosure(setOf(LiveSkill.SUMMARY))
        assertFalse(noCard.contains("一般卡直接顯示"))
    }

    @Test fun microphoneCallbackCannotRestoreQuickModeOnARegularCall(){
        val gate=MicRequest()
        val selected=mutableSetOf(LiveSkill.CARDS)
        val ticket=gate.checkLive()
        assertTrue(gate.ready(ticket,"code",true,selected))
        selected.clear()
        val quick=gate.takeLaunch()!!
        assertTrue(quick.quick)
        assertEquals(setOf(LiveSkill.CARDS),quick.skills)
        assertFalse(quick.toString().contains("code"))
        assertNull(gate.takeLaunch())
        val next=gate.checkLive()
        assertTrue(gate.ready(next,"another"))
        assertFalse(gate.takeLaunch()!!.quick)
        gate.ready(gate.checkLive(),"other",true,selected)
        gate.clear()
        assertNull(gate.takeLaunch())
    }

    @Test fun quickModeStillNeedsOneChoicePerCardAndNeverSendsThroughAStalePreview()=runBlocking{
        val f=flow(true)
        val sent=mutableListOf<String>()
        for(words in listOf(q,"還有別的嗎？")){
            val (ticket,result)=ask(f,words)
            assertEquals(LiveSkill.CARDS.tool,result.trace.tool)
            val card=result.value!!
            val p=f.preview(ticket,inline=true)!!
            assertEquals(p.text,card.text)
            assertEquals(sent.size,f.stats.issued)
            val delivery=f.confirm(p,{card.source().reread(cards,null,day)}){sent.add(it.text)}!!
            assertNull(f.confirm(p,{error("duplicate")}){error("duplicate")})
            assertTrue(f.receipt(delivery.id,true))
        }
        assertEquals(2,sent.toSet().size)
        assertTrue(sent.none{it.contains("灰")})
        assertEquals(Stats(2,2,0),f.stats)
        val explanation=LiveHarness.describe(f.snapshot())
        assertTrue(explanation.contains("讀取 2 次"))
        assertTrue(explanation.contains("核對 2 次"))
        for(secret in listOf("風箏","顏色","fiction","我喜歡","灰","還有別的"))assertFalse(explanation.contains(secret))
        assertEquals(2,reads)
        assertEquals(0,scans)
    }

    @Test fun quickModeNeverOpensDiaryOrManualContentInline()=runBlocking{
        val f=flow(true)
        val (turn,result)=ask(f,"昨天我有去公園跑步嗎？")
        assertEquals("diary.summary",result.trace.tool)
        assertNull(f.preview(turn,inline=true))
        assertNotNull(f.preview(turn))
        f.clear()
        val manual=LiveSource.Card(cards.rows.single{it.privacy==Privacy.MANUAL})
        assertNull(f.manual(manual.evidence,true))
        scope=scope.copy(mode=Mode.PAUSED)
        assertNull(f.manual(manual.evidence))
        assertNotNull(f.manual(manual.evidence,true))
        assertEquals(0,f.stats.issued)
    }

    @Test fun standardCallStillWaitsForOpenAndHonorsCancellationAndRevision()=runBlocking{
        val f=flow(false)
        val (turn,result)=ask(f,q)
        assertNull(f.preview(turn,inline=true))
        val cancelled=f.preview(turn)!!
        f.cancel(cancelled)
        assertNull(f.confirm(cancelled,{error("cancelled")}){error("cancelled")})
        val again=f.preview(turn)!!
        val old=result.value!!.card!!
        cards=cards.save(old,old.kind,old.body,privacy=Privacy.LOCAL)
        assertNull(f.confirm(again,{result.value!!.source().reread(cards,null,day)}){error("changed")})
        assertEquals(Stats(),f.stats)
    }

    @Test fun workflowPolicyNarrowsRegistryEvenIfTheCallerForgetsToFilter()=runBlocking{
        val f=flow(true,setOf(LiveSkill.SUMMARY))
        val (turn,result)=ask(f,q)
        assertEquals(Outcome.DENIED,result.trace.outcome)
        assertNull(f.preview(turn,inline=true))
        assertEquals(0,reads+scans)
        assertEquals(1,f.snapshot().blocked)
        assertTrue(LiveHarness.describe(f.snapshot()).contains("範圍"))
    }
}
