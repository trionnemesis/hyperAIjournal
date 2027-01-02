package tw.daybook.memory

import org.junit.Assert.*
import org.junit.Test

class AdaptiveWorkflowTest {
    @Test fun recoveryRequiresPersonalEvidenceAndBothFloors() {
        val cases = listOf(
            IntentScore(.61f,.47f) to true, IntentScore(.69f,.65f) to true,
            IntentScore(.60f,.53f) to true, IntentScore(.599f,.4f) to false,
            IntentScore(.8f,.78f) to false, IntentScore(.62f,.73f) to false
        )
        for ((score, hit) in cases) {
            assertEquals(hit, MemoryRecovery.accepts(score, true))
            assertFalse(MemoryRecovery.accepts(score, false))
        }
        assertFalse(MemoryRecovery.accepts(null, true))
        assertTrue(MemoryRecovery.accepts(IntentScore(.9f,.3f), false))
    }

    @Test fun aFollowUpCanNeverChangeASourceByItself() {
        for (previous in WorkflowTask.entries + null) {
            val valid = previous?.reads == true
            val next = AdaptiveWorkflow.select(TaskCue.MORE, previous)
            assertEquals(if (valid) previous else WorkflowTask.STOP, next.task)
            assertEquals(valid, next.linked)
            val fromNote = previous == WorkflowTask.SUMMARY || previous == WorkflowTask.PLAN
            assertEquals(fromNote, AdaptiveWorkflow.select(TaskCue.PRIOR_PLAN, previous).linked)
            assertEquals(fromNote, AdaptiveWorkflow.select(TaskCue.PRIOR_SUMMARY, previous).linked)
            for (cue in listOf(TaskCue.DRAFT,TaskCue.LISTEN,TaskCue.UNCLEAR,TaskCue.BLOCKED)) {
                val selected = AdaptiveWorkflow.select(cue, previous)
                assertFalse(selected.task.reads || selected.linked)
            }
            for (cue in listOf(TaskCue.FACT,TaskCue.SUMMARY,TaskCue.PLAN)) {
                val selected = AdaptiveWorkflow.select(cue, previous)
                assertTrue(selected.task.reads)
                assertFalse(selected.linked)
                assertEquals(cue.name,selected.task.name)
            }
        }
    }

    @Test fun gainsNeverHideAnIndividualRegression() {
        val labels=listOf(true,true,false,false)
        val baseline=listOf(true,false,false,false)
        val good=ContinuousEvaluation.compare(labels,baseline,listOf(true,true,false,false))
        assertTrue(good.safe)
        assertEquals(1,good.recovered)
        assertEquals(0,good.candidate.missed)
        assertFalse(ContinuousEvaluation.compare(labels,baseline,listOf(false,true,false,false)).safe)
        assertFalse(ContinuousEvaluation.compare(labels,baseline,listOf(true,true,true,false)).safe)
        assertThrows(IllegalArgumentException::class.java) { ContinuousEvaluation.compare(labels,baseline,listOf(true)) }
        assertThrows(IllegalArgumentException::class.java) { ContinuousEvaluation.compare(listOf(true),listOf(true),listOf(true)) }
    }

    @Test fun noFollowUpForDeniedReadEmptyToolOrStaleMiss()=immediate {
        var now=1L
        var scope=SessionScope("a",Mode.LIVE)
        val f=WorkflowEngine<String>({now},{java.time.LocalDate.of(2027,1,2)},{scope},
            PolicyEngine(mapOf("task" to setOf("read")),maxReads=1))
        val tool=ReadTool<String,String>("read",{true}) {_,_->null}
        val skill=AgentSkill<String,String>("task"){tool.request(it)}
        val registry=ToolRegistry(listOf(tool),listOf(skill),mapOf("task" to setOf("read")))
        var id=0L
        fun turn()=checkNotNull(f.begin(Utterance(++id,"test")))
        suspend fun miss():Turn<String>{
            val t=turn()
            check(f.dispatch(registry,t){_,_->null}.trace.outcome==Outcome.NO_MATCH)
            return t
        }
        val a=miss()
        val b=miss()
        check(f.requestLocal(a)==null)
        scope=SessionScope("b",Mode.LIVE)
        check(f.requestLocal(b)==null)
        val c=miss()
        now+=f.limits.ttlMs
        check(f.requestLocal(c)==null)
        val d=miss()
        val manual=checkNotNull(f.requestLocal(d))
        check(f.requestLocal(d)==null && manual.turn.input==d.input)
        check(f.dispatch(registry,manual.turn){_,_->"query"}.trace.outcome==Outcome.EMPTY)
        check(f.requestLocal(manual.turn)==null)
        val limit=turn()
        check(f.dispatch(registry,limit){_,_->"query"}.trace.outcome==Outcome.DENIED)
        check(f.requestLocal(limit)==null && f.snapshot().reads==1)
    }
}
