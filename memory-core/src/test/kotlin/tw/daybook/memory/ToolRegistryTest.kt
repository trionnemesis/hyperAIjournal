package tw.daybook.memory

import java.time.LocalDate
import java.util.concurrent.CancellationException
import kotlin.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ToolRegistryTest {
    private var now=10L
    private val day=LocalDate.of(2027,1,2)
    private var scope:SessionScope?=SessionScope("team_A",Mode.LIVE)
    private val session=MemorySession<String>({now},{day},{scope})
    private val evidence=Evidence(1,"private_fixture",Access.GENERAL)
    private var calls=0
    private var plans=0
    private var inputs=0
    private var checks=0
    private val tool=ReadTool<Int,String>("card.search",{it in 1..3}) { number,previous->
        calls++
        Proposal("card-$number",evidence,previous!=null)
    }
    private val skill=AgentSkill<String,String>("card.recall"){ q->
        plans++
        q.toIntOrNull()?.let(tool::request)
    }
    private val allow=mapOf(skill.id to setOf(tool.id))
    private fun registry()=ToolRegistry(listOf(tool),listOf(skill),allow)
    private fun turn(id:Long=1)=session.begin(Utterance(id,"secret_prompt"))!!
    private fun run(registry:ToolRegistry<String,String>,ticket:Turn<String>,input:String="1")=immediate{
        registry.dispatch(session,ticket){_,_->inputs++;input}
    }
    @Test fun readsOnceAndStillNeedsAnExplicitCurrentPreview(){
        val first=turn()
        val result=run(registry(),first)
        assertEquals("card-1",result.value)
        assertEquals(SkillTrace(Outcome.READY,skill.id,tool.id,1),result.trace)
        assertEquals(0,session.stats.issued)
        assertEquals(Outcome.IGNORED,run(registry(),first).trace.outcome)
        assertEquals(1,inputs)
        assertEquals(1,calls)
        val preview=session.preview(first)!!
        session.cancel(preview)
        assertNull(immediate{session.authorize(preview){checks++;evidence}})
        val current=session.preview(first)!!
        val sent=immediate{session.authorize(current){checks++;evidence}}!!
        assertEquals(1,checks)
        assertTrue(session.receipt(sent.id,true))
        val second=turn(2)
        assertEquals("card-1",second.previous)
        assertEquals("card-2",run(registry(),second,"2").value)
        assertEquals(1,session.stats.received)
        assertEquals(2,calls)
    }

    @Test fun rejectsInvalidCatalogAndUnknownGrants(){
        for(id in listOf("","tool name","../evil","allow\nsend","A","a".repeat(49))){
            assertThrows(IllegalArgumentException::class.java){AgentSkill<String,String>(id){null}}
            assertThrows(IllegalArgumentException::class.java){ReadTool<Int,String>(id,{true}){_,_->null}}
        }
        assertThrows(IllegalArgumentException::class.java){ToolRegistry(listOf(tool,tool),listOf(skill),allow)}
        assertThrows(IllegalArgumentException::class.java){ToolRegistry(listOf(tool),listOf(skill,skill),allow)}
        assertThrows(IllegalArgumentException::class.java){
            ToolRegistry(listOf(tool),listOf(skill),mapOf("unknown" to setOf(tool.id)))
        }
        assertThrows(IllegalArgumentException::class.java){
            ToolRegistry(listOf(tool),listOf(skill),mapOf(skill.id to setOf("unknown")))
        }
    }
    @Test fun denyByDefaultAndSnapshotMutableCollections(){
        val tools=mutableListOf(tool)
        val skills=mutableListOf(skill)
        val permissions=mutableSetOf<String>()
        val grants=mutableMapOf(skill.id to permissions)
        val disabled=ToolRegistry(tools,skills,grants)
        permissions.add(tool.id)
        val enabled=ToolRegistry(tools,skills,grants)
        permissions.clear();tools.clear();skills.clear();grants.clear()
        assertEquals(Outcome.NO_MATCH,run(disabled,turn()).trace.outcome)
        assertEquals(0,inputs)
        assertEquals(0,plans)
        assertEquals(0,calls)
        assertEquals(Outcome.READY,run(enabled,turn(2)).trace.outcome)
        assertEquals(1,calls)
    }
    @Test fun overlappingSkillsStopBeforeReadingEitherTool(){
        val second=AgentSkill<String,String>("another"){tool.request(1)}
        val r=ToolRegistry(listOf(tool),listOf(skill,second),allow+(second.id to setOf(tool.id)))
        val t=turn()
        assertEquals(SkillTrace(Outcome.AMBIGUOUS),run(r,t).trace)
        assertNull(session.preview(t))
        assertEquals(0,calls)
    }
    @Test fun sameNameWrongInstanceAndCrossToolRequestsCannotRun(){
        val other=ReadTool<String,String>("notes.read",{true}){_,_->calls++;null}
        val forged=ReadTool<Int,String>(tool.id,{true}){_,_->calls++;null}
        val unknown=ReadTool<String,String>("not.registered",{true}){_,_->calls++;null}
        for((i,request) in listOf(other.request("x"),forged.request(1),unknown.request("x")).withIndex()){
            val confused=AgentSkill<String,String>(skill.id){request}
            val r=ToolRegistry(listOf(tool,other),listOf(confused),allow)
            val t=turn(i+1L)
            val trace=run(r,t).trace
            assertEquals(Outcome.DENIED,trace.outcome)
            assertNull(trace.tool)
            assertEquals(0,trace.calls)
            assertNull(session.preview(t))
        }
        assertEquals(0,calls)
    }
    @Test fun malformedArgsNoMatchAndFailedToolDoNotFallback(){
        val r=registry()
        assertEquals(Outcome.INVALID,run(r,turn(),"42").trace.outcome)
        assertEquals(Outcome.NO_MATCH,run(r,turn(2),"card.search").trace.outcome)
        assertEquals(0,calls)
        val failed=ReadTool<Int,String>(tool.id,{true}){_,_->calls++;error("private_failure")}
        val s=AgentSkill<String,String>(skill.id){failed.request(1)}
        val t=turn(3)
        val result=run(ToolRegistry(listOf(failed),listOf(s),allow),t)
        assertEquals(Outcome.FAILED,result.trace.outcome)
        assertEquals(1,result.trace.calls)
        assertFalse(result.trace.toString().contains("private"))
        assertEquals(1,calls)
        assertNull(session.preview(t))
        assertNull(run(r,t).value)
    }
    @Test fun staleAfterRoutingAndExpiredBudgetPreventToolIo(){
        val r=registry()
        val old=turn()
        val switched=immediate{r.dispatch(session,old){_,_->scope=SessionScope("other",Mode.LIVE);"2"}}
        assertEquals(Outcome.STALE,switched.trace.outcome)
        val ticket=turn(2)
        val slow=immediate{r.dispatch(session,ticket){_,_->now+=session.limits.workMs;"1"}}
        assertEquals(Outcome.TIMEOUT,slow.trace.outcome)
        assertEquals(0,calls)
        assertNull(session.preview(ticket))
    }
    @Test fun cancellationDoesNotBecomeAnEmptyAnswer(){
        val r=registry()
        val t=turn()
        assertThrows(CancellationException::class.java){
            immediate{r.dispatch(session,t){_,_->throw CancellationException()}}
        }
        assertEquals(Outcome.IGNORED,run(r,t).trace.outcome)
        assertNull(session.preview(t))
        assertEquals(0,calls)
    }
    @Test fun rejectedEvidenceAndLateToolsNeverLeakTheirCandidate(){
        val variants=listOf(Access.LOCAL,Access.MANUAL,Access.GENERAL)
        for((i,level) in variants.withIndex()){
            val read=ReadTool<Int,String>(tool.id,{true}){_,_->
                if(level==Access.GENERAL)now+=session.limits.workMs
                Proposal("secret_answer",Evidence(4,"x",level))
            }
            val pick=AgentSkill<String,String>(skill.id){read.request(1)}
            val t=turn(i+1L)
            val result=run(ToolRegistry(listOf(read),listOf(pick),allow),t)
            assertNull(result.value)
            assertNull(session.preview(t))
            assertEquals(if(level==Access.GENERAL)Outcome.TIMEOUT else Outcome.REJECTED,result.trace.outcome)
            assertFalse(result.toString().contains("secret"))
            assertFalse(result.trace.toString().contains("secret"))
        }
        assertEquals(0,session.stats.issued)
    }
    @Test fun suspendedToolCannotOverwriteTheNewerPreview(){
        var pending:Continuation<Proposal<String>?>?=null
        var returned:SkillResult<String>?=null
        val slow=ReadTool<Int,String>(tool.id,{true}){_,_->suspendCoroutine{pending=it}}
        val ask=AgentSkill<String,String>(skill.id){slow.request(1)}
        val r=ToolRegistry(listOf(slow),listOf(ask),allow)
        val old=turn()
        val dispatch:suspend ()->SkillResult<String> = {r.dispatch(session,old){_,_->"1"}}
        dispatch.startCoroutine(object:Continuation<SkillResult<String>>{
            override val context=EmptyCoroutineContext
            override fun resumeWith(result:Result<SkillResult<String>>){returned=result.getOrThrow()}
        })
        assertNotNull(pending)
        assertNull(returned)
        assertEquals(Outcome.IGNORED,run(registry(),old).trace.outcome)
        val newer=turn(2)
        assertEquals("card-2",run(registry(),newer,"2").value)
        val preview=session.preview(newer)!!
        checkNotNull(pending).resume(Proposal("stale",Evidence(9,"outdated",Access.GENERAL)))
        assertEquals(Outcome.STALE,checkNotNull(returned).trace.outcome)
        assertNull(checkNotNull(returned).value)
        assertNull(session.preview(old))
        assertEquals(evidence.text,immediate{session.authorize(preview){evidence}}!!.text)
        assertEquals(1,session.stats.issued)
    }
    @Test fun priorContextExpiringDuringRecognitionBlocksFollowUpBeforeIo(){
        val registry=registry()
        assertEquals("card-1",run(registry,turn()).value)
        now+=session.limits.ttlMs-1
        val follow=turn(2)
        val result=immediate{registry.dispatch(session,follow){_,prior->
            assertEquals("card-1",prior)
            now++
            "2"
        }}
        assertEquals(Outcome.STALE,result.trace.outcome)
        assertEquals(0,result.trace.calls)
        assertEquals(1,calls)
        assertNull(session.preview(follow))
    }
    @Test fun providerCanChangeWithoutChangingSkillLogicOrSession(){
        fun configured(provider:String):ToolRegistry<String,String> {
            val read=ReadTool<String,String>("work.read",{it=="open"}){_,_->Proposal(provider,evidence)}
            val plan=AgentSkill<String,String>("work.list"){read.request(it)}
            return ToolRegistry(listOf(read),listOf(plan),mapOf(plan.id to setOf(read.id)))
        }
        assertEquals("alpha",run(configured("alpha"),turn(),"open").value)
        session.clear()
        assertEquals("beta",run(configured("beta"),turn(2),"open").value)
        assertEquals(0,session.stats.issued)
    }
}
