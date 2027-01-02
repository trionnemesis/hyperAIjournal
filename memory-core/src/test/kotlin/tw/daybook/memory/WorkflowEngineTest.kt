package tw.daybook.memory

import java.time.LocalDate
import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WorkflowEngineTest {
    private val day=LocalDate.of(2027,1,2)
    private var now=100L
    private var scope:SessionScope?=SessionScope("hidden_workspace",Mode.LIVE)
    private var reads=0
    private var checks=0
    private var sends=0
    private var id=0L
    private val data=Evidence(17,"private_fixture",Access.GENERAL)
    private val pair=mapOf("task.current" to setOf("task.read"))
    private fun policy(reads:Int=8,sends:Int=3)=PolicyEngine(pair,reads,sends,
        manual=true,privateSelection=true,inlineTools=setOf("task.read"))
    private fun newFlow(policy:PolicyEngine=policy())=WorkflowEngine<String>({now},{day},{scope},policy,historyLimit=6)
    private val flow=newFlow()
    private fun catalog(read:suspend ()->Proposal<String>?):ToolRegistry<String,String>{
        val tool=ReadTool<String,String>("task.read",{it.isNotEmpty()}){_,_->reads++;read()}
        val skill=AgentSkill<String,String>("task.current"){tool.request(it)}
        return ToolRegistry(listOf(tool),listOf(skill),pair)
    }
    private val registry=catalog{now+=7;Proposal("private_match",data)}
    private fun begin(f:WorkflowEngine<String> = flow)=checkNotNull(f.begin(Utterance(++id,"private_query")))
    private fun query(f:WorkflowEngine<String> = flow):Turn<String>{
        val turn=begin(f)
        assertEquals(Outcome.READY,immediate{f.dispatch(registry,turn){q,_->q.words}}.trace.outcome)
        return turn
    }
    private fun send(item:Preview,latest:Evidence?=data)=immediate{
        flow.confirm(item,{checks++;now+=3;latest}){sends++;true}
    }

    @Test fun rejectsBeforeReadAndCopiesTheGrantTable(){
        val grants=mutableSetOf<String>()
        val choice=mutableMapOf("task.current" to grants)
        val f=newFlow(PolicyEngine(choice,3,1))
        grants.add("task.read")
        val result=immediate{f.dispatch(registry,begin(f)){_,_->error("no recognition")}}
        assertEquals(Outcome.DENIED,result.trace.outcome)
        assertEquals(0,reads)
        assertEquals(1,f.snapshot().blocked)
        assertEquals(StopReason.PERMISSION,f.snapshot().lastStop)
        assertThrows(IllegalArgumentException::class.java){PolicyEngine(pair,-1,1)}
        assertThrows(IllegalArgumentException::class.java){PolicyEngine(pair,1,1,maxChars=121)}
        assertThrows(IllegalArgumentException::class.java){PolicyEngine(pair,1,1,inlineTools=setOf("other"))}
        assertThrows(IllegalArgumentException::class.java){newFlowWithBadHistory()}
    }
    private fun newFlowWithBadHistory()=WorkflowEngine<String>({now},{day},{scope},policy(),historyLimit=129)

    @Test fun checksTheExactPairBeforeIoEvenWhenAnotherGrantExists(){
        val policy=PolicyEngine(mapOf("task.current" to setOf("task.allowed")),2,1)
        val f=newFlow(policy)
        val ok=ReadTool<Int,String>("task.allowed",{true}){_,_->error("no fallback")}
        val other=ReadTool<Int,String>("task.other",{true}){_,_->reads++;null}
        val plan=AgentSkill<Int,String>("task.current"){other.request(it)}
        val registry=ToolRegistry(listOf(ok,other),listOf(plan),mapOf(plan.id to setOf(ok.id,other.id)))
        val result=immediate{f.dispatch(registry,begin(f)){_,_->1}}
        assertEquals(Outcome.DENIED,result.trace.outcome)
        assertEquals(0,reads)
        assertEquals(0,f.snapshot().reads)
    }

    @Test fun happyFlowStopsForARealChoiceAndSettlesOnlyTheMatchingReceipt(){
        val ticket=query()
        assertEquals(WorkflowPhase.OFFERED,flow.phase)
        val first=flow.preview(ticket,inline=true)!!
        assertEquals(WorkflowPhase.REVIEW,flow.phase)
        assertEquals(0,sends)
        flow.cancel(first)
        assertNull(send(first))
        val next=flow.preview(ticket)!!
        val sent=send(next)!!
        assertTrue(flow.waiting)
        assertNull(send(next))
        assertFalse(flow.receipt(sent.id+1,true))
        assertTrue(flow.receipt(sent.id,true))
        assertFalse(flow.receipt(sent.id,true))
        assertEquals(1,checks)
        assertEquals(1,sends)
        assertEquals(Stats(1,1,0),flow.stats)
        val report=flow.snapshot()
        assertEquals(1,report.reads)
        assertEquals(1,report.offers)
        assertEquals(1,report.cancelled)
        assertEquals(1,report.checks)
        assertEquals(7L,report.lookupMs)
        assertEquals(3L,report.verifyMs)
        assertFalse(report.toString().contains("private"))
        assertFalse(report.toString().contains("hidden"))
    }

    @Test fun readAndDeliveryBudgetsSurviveClearAndPolicySwap(){
        flow.replacePolicy(policy(2,1))
        val first=send(flow.preview(query())!!)!!
        flow.receipt(first.id,false)
        flow.clear()
        flow.replacePolicy(policy(2,1))
        assertNull(flow.preview(query()))
        assertEquals(StopReason.SHARE_LIMIT,flow.snapshot().lastStop)
        val t=begin()
        val result=immediate{flow.dispatch(registry,t){_,_->error("budget exhausted")}}
        assertEquals(Outcome.DENIED,result.trace.outcome)
        assertEquals(StopReason.READ_LIMIT,flow.snapshot().lastStop)
        assertEquals(2,reads)
        scope=scope!!.copy(mode=Mode.PAUSED)
        assertNull(flow.manual(data,true))
        assertEquals(1,sends)
    }
    @Test fun deliveryFailureUsesBudgetIsNotRetriedAndFollowingTurnCanRecover(){
        val item=flow.preview(query())!!
        val out=immediate{flow.confirm(item,{data}){sends++;error("private_failure")}}!!
        assertNull(send(item))
        assertFalse(flow.waiting)
        assertFalse(flow.receipt(out.id,true))
        assertEquals(Stats(1,0,1),flow.stats)
        assertEquals(1,sends)
        val next=send(flow.preview(query())!!)!!
        assertTrue(flow.receipt(next.id,true))
        assertEquals(Stats(2,1,1),flow.stats)
        assertEquals(1,flow.snapshot().failures)
        assertFalse(flow.snapshot().toString().contains("private"))
    }
    @Test fun lateReceiptIsClosedEvenIfTheHostTimerWasDelayed(){
        val first=send(flow.preview(query())!!)!!
        now+=10_000
        assertTrue(flow.receipt(first.id,true))
        assertEquals(Stats(1,0,1),flow.stats)
        assertEquals(1,flow.snapshot().timeouts)
        assertEquals(StopReason.RECEIPT_TIMEOUT,flow.snapshot().lastStop)
        val second=send(flow.preview(query())!!)!!
        flow.close()
        assertEquals(WorkflowPhase.CLOSED,flow.phase)
        assertFalse(flow.receipt(second.id,true))
        assertEquals(Stats(2,0,2),flow.stats)
        assertNull(flow.begin(Utterance(12,"ignored")))
    }
    @Test fun noInlineUnlessAllowedAndNoPrivateUntilExplicitPausedSelection(){
        val f=newFlow(PolicyEngine(pair,2,2))
        val turn=query(f)
        assertNull(f.preview(turn,inline=true))
        assertNotNull(f.preview(turn))
        val p=Evidence(18,"secret",Access.MANUAL)
        assertNull(flow.manual(p,true))
        scope=scope!!.copy(mode=Mode.PAUSED)
        assertNull(f.manual(data,true))
        assertNull(flow.manual(p))
        assertNull(flow.manual(Evidence(19,"secret",Access.LOCAL),true))
        assertNull(flow.manual(Evidence(20,"secret",Access.GENERAL,day),true))
        assertNotNull(flow.manual(p,true))
        flow.replacePolicy(PolicyEngine(pair,2,2,manual=true))
        assertNull(flow.manual(p,true))
        assertNotNull(flow.manual(data,true))
    }
    @Test fun revokedOrRevisedWhileVerifyingNeverSent(){
        val item=flow.preview(query())!!
        assertNull(send(item,Evidence(18,data.text,Access.GENERAL)))
        assertNull(send(item))
        val next=flow.preview(query())!!
        assertNull(immediate{flow.confirm(next,{flow.replacePolicy(PolicyEngine());data}){sends++;true}})
        assertEquals(0,sends)
        assertEquals(0,flow.stats.issued)
        assertEquals(WorkflowPhase.IDLE,flow.phase)
    }
    @Test fun suspendedToolCannotClobberNewerRunOrReopenAfterPolicyReplacement(){
        var hold:Continuation<Proposal<String>?>?=null
        var completed:SkillResult<String>?=null
        val slow=catalog{suspendCoroutine{hold=it}}
        val t=begin()
        val run:suspend ()->SkillResult<String> = {flow.dispatch(slow,t){q,_->q.words}}
        run.startCoroutine(object:Continuation<SkillResult<String>>{
            override val context=EmptyCoroutineContext
            override fun resumeWith(result:Result<SkillResult<String>>){completed=result.getOrThrow()}
        })
        assertEquals(WorkflowPhase.READING,flow.phase)
        flow.replacePolicy(policy())
        val current=flow.preview(query())!!
        checkNotNull(hold).resume(Proposal("old",data))
        val settled=checkNotNull(completed)
        assertEquals(Outcome.STALE,settled.trace.outcome)
        assertNull(settled.value)
        assertEquals(WorkflowPhase.REVIEW,flow.phase)
        assertNotNull(send(current))
        assertEquals(2,flow.snapshot().reads)
    }
    @Test fun boundedHistoryAndNoExceptionOrPayloadInEvents(){
        val faulty=catalog{throw IllegalStateException("private_error")}
        repeat(8){
            val t=begin()
            assertEquals(Outcome.FAILED,immediate{flow.dispatch(faulty,t){_,_->"private"}}.trace.outcome)
        }
        val r=flow.snapshot()
        assertEquals(8,r.failures)
        assertEquals(8,r.reads)
        assertEquals(6,r.recent.size)
        assertTrue(r.events>r.recent.size)
        assertFalse(r.toString().contains("private"))
        assertEquals(0,r.stats.issued)
    }
    @Test fun strictTextLimitHidesCandidateAndDoesNotSeedFollowUp(){
        val f=newFlow(PolicyEngine(pair,3,1,maxChars=4))
        val ticket=begin(f)
        assertNull(immediate{f.dispatch(registry,ticket){_,_->"go"}}.value)
        assertNull(f.preview(ticket))
        assertNull(begin(f).previous)
    }
    @Test fun cancellationPropagatesAndReleasesTheWorkflow(){
        val t=begin()
        assertThrows(CancellationException::class.java){
            immediate{flow.dispatch(registry,t){_,_->throw CancellationException()}}
        }
        assertNull(flow.preview(t))
        val p=flow.preview(query())!!
        assertThrows(CancellationException::class.java){
            immediate{flow.confirm(p,{throw CancellationException()}){sends++;true}}
        }
        assertNull(send(p))
        assertEquals(0,sends)
        assertNotNull(flow.preview(query()))
    }
    @Test fun timeoutCancellationIsCountedOnceAndNeverLoggedAsAVoluntaryDecline(){
        val slow=catalog{now+=flow.limits.workMs;throw CancellationException("private_timer")}
        val t=begin()
        assertThrows(CancellationException::class.java){
            immediate{flow.dispatch(slow,t){_,_->"x"}}
        }
        val p=flow.preview(query())!!
        assertThrows(CancellationException::class.java){
            immediate{flow.confirm(p,{now+=flow.limits.workMs;throw CancellationException("private_timer")}){false}}
        }
        val r=flow.snapshot()
        assertEquals(2,r.timeouts)
        assertEquals(0,r.cancelled)
        assertEquals(StopReason.WORK_TIMEOUT,r.lastStop)
        assertEquals(0,r.stats.issued)
        assertFalse(r.toString().contains("private_timer"))
    }
    @Test fun transportCanSettleImmediatelyAndAnOldTimerCannotClearTheNextHandoff(){
        val first=flow.preview(query())!!
        var immediateReceipt=false
        val old=immediate{flow.confirm(first,{data}){
            immediateReceipt=flow.receipt(it.id,true)
            true
        }}!!
        assertTrue(immediateReceipt)
        val next=send(flow.preview(query())!!)!!
        assertFalse(flow.receipt(old.id,false))
        assertTrue(flow.waiting)
        assertTrue(flow.receipt(next.id,true))
        assertEquals(Stats(2,2,0),flow.stats)
    }
    @Test fun tracingCanBeDisabledWithoutDisablingBudgetEnforcement(){
        val f=WorkflowEngine<String>({now},{day},{scope},policy(1,1),historyLimit=0)
        query(f)
        val t=begin(f)
        assertEquals(Outcome.DENIED,immediate{f.dispatch(registry,t){_,_->"1"}}.trace.outcome)
        val report=f.snapshot()
        assertTrue(report.recent.isEmpty())
        assertEquals(1,report.reads)
        assertEquals(1,report.blocked)
    }
    @Test fun anotherPageCannotConsumeThePaidAuthorization(){
        val p=flow.preview(query(),inline=true)!!
        scope=SessionScope("other",Mode.LIVE)
        assertNull(send(p))
        scope=SessionScope("hidden_workspace",Mode.LIVE)
        assertNull(send(p))
        assertEquals(0,checks+sends)
    }
}
