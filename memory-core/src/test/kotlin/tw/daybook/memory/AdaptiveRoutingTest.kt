package tw.daybook.memory

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class AdaptiveRoutingTest {
    private var runs = 0
    private val live = RoutingContext(semantic = true, allowDecisionReview = true)
    private fun route(signal: IntentSignal, ctx: RoutingContext = live, score: IntentScore? = null) =
        immediate { AdaptiveRouter().choose(signal, ctx) { runs++; score } }

    @Test fun clearAndBlockedSignalsNeverUseAClassifier() {
        assertEquals(RecallPath.SKIP, route(IntentSignal.BLOCKED))
        assertEquals(RecallPath.RULE, route(IntentSignal.EXPLICIT))
        assertEquals(RecallPath.FOLLOW, route(IntentSignal.FOLLOW))
        assertEquals(RecallPath.REVIEW_DECISION, route(IntentSignal.AMBIGUOUS))
        assertEquals(RecallPath.CLARIFY, route(IntentSignal.AMBIGUOUS, RoutingContext()))
        assertEquals(0, runs)
    }

    @Test fun expensiveAndWeakRoutesCannotIssueAReadOrAnAutomaticPayment() {
        assertEquals(RecallPath.SEMANTIC, route(IntentSignal.INDIRECT, score = IntentScore(.91f,.50f)))
        assertEquals(RecallPath.SKIP, route(IntentSignal.INDIRECT, score = IntentScore(.47f,.83f)))
        assertEquals(RecallPath.REVIEW_DECISION, route(IntentSignal.INDIRECT, score = IntentScore(.84f,.83f)))
        assertEquals(RecallPath.CLARIFY, route(IntentSignal.INDIRECT, RoutingContext(), IntentScore(.8f,.78f)))
        assertEquals(4, runs)
        assertEquals(setOf(RecallPath.SEMANTIC, RecallPath.RULE, RecallPath.FOLLOW),
            RecallPath.entries.filter { it.maySearch }.toSet())
    }

    @Test fun noModelOrRestrictedResourcesNeverTriggerCloudEscalation() {
        assertEquals(RecallPath.CLARIFY, route(IntentSignal.INDIRECT, live.copy(semantic = false)))
        assertEquals(0, runs)
        assertEquals(RecallPath.CLARIFY, route(IntentSignal.INDIRECT))
        assertEquals(1, runs)
        assertThrows(IllegalArgumentException::class.java) { IntentScore(Float.NaN,0f) }
        assertThrows(IllegalArgumentException::class.java) { IntentScore(0f,1.1f) }
        assertThrows(CancellationException::class.java) {
            immediate { AdaptiveRouter().choose(IntentSignal.INDIRECT, live) { throw CancellationException() } }
        }
    }

    @Test fun trainingFindsAStrictImprovementWithoutSacrificingRecall() {
        val data = listOf(LabeledIntent(true, IntentScore(.91f,.5f)),
            LabeledIntent(false, IntentScore(.81f,.735f)))
        val result = RoutingEvaluation.select(data)
        assertEquals(1, RoutingEvaluation.measure(IntentThreshold.BASELINE, data).falseReads)
        assertEquals(0, RoutingEvaluation.measure(result, data).falseReads)
        assertTrue(result.accepts(data.first().score))
        assertEquals(result, RoutingEvaluation.select(data.reversed()))
        assertThrows(IllegalArgumentException::class.java) { IntentThreshold(.61f,.04f) }
        assertThrows(IllegalArgumentException::class.java) { RoutingEvaluation.select(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { RoutingEvaluation.select(data.take(1)) }
    }

    @Test fun tiesLeakageAndHoldoutRegressionKeepTheBaseline() {
        val yes=LabeledIntent(true,IntentScore(.76f,.69f))
        val no=LabeledIntent(false,IntentScore(.80f,.75f))
        val clean=listOf(yes,no)
        assertEquals(IntentThreshold.BASELINE,RoutingEvaluation.select(clean))
        val strict=IntentThreshold(.69f,.08f)
        assertFalse(RoutingEvaluation.acceptsCheck(strict,clean))
        assertEquals(IntentThreshold.BASELINE,RoutingEvaluation.select(listOf(yes,yes.copy(recall=false))))
    }

    @Test fun grantIsBoundToOneTextRevisionScopeAndDeadline() {
        var now=100L
        val gate=DecisionApproval({now},maxCalls=2)
        fun offer()=checkNotNull(gate.review("fiction",4))
        assertNull(gate.review(" ",1))
        assertNull(gate.review("a\nb",1))
        assertNull(gate.review("x".repeat(161),1))
        val old=offer()
        assertFalse(old.toString().contains("fiction"))
        gate.cancel()
        assertFalse(gate.take(old,"fiction",4,true))
        assertFalse(gate.take(offer(),"other",4,true))
        assertFalse(gate.take(offer(),"fiction",5,true))
        assertFalse(gate.take(offer(),"fiction",4,false))
        val late=offer()
        now+=90_000
        assertFalse(gate.take(late,"fiction",4,true))
        assertEquals(0,gate.calls)
        val first=offer()
        val second=offer()
        assertFalse(gate.take(first,"fiction",4,true))
        assertTrue(gate.take(second,"fiction",4,true))
        assertFalse(gate.take(second,"fiction",4,true))
        assertTrue(gate.take(offer(),"fiction",4,true))
        assertFalse(gate.available)
        assertNull(gate.review("fiction",4))
        assertEquals(2,gate.calls)
        assertThrows(IllegalArgumentException::class.java){ DecisionApproval({now},maxCalls=13) }
    }
}
