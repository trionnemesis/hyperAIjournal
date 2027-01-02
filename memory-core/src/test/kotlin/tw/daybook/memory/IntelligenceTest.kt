package tw.daybook.memory

import org.junit.Assert.*
import org.junit.Test

class IntelligenceTest {
    @Test fun noBroadThresholdChangeOrDoubleInference()=immediate {
        for((cue,expected) in listOf(MemoryCue.NONE to false,MemoryCue.PERSONAL to false,
                MemoryCue.SELF_RECALL to true)){
            var n=0
            val result=SemanticRouter.route(IntentSignal.INDIRECT,RoutingContext(),cue){n++;IntentScore(.60f,.62f)}
            assertEquals(1,n)
            assertEquals(expected,result.maySearch)
        }
        for(score in listOf(null,IntentScore(.56f,.12f),IntentScore(.58f,.65f))) {
            assertFalse(SemanticRouter.route(IntentSignal.INDIRECT,RoutingContext(),MemoryCue.SELF_RECALL){score}.maySearch)
        }
        for(signal in IntentSignal.entries) {
            val decision=SemanticRouter.route(signal,RoutingContext(false),MemoryCue.SELF_RECALL){error("power")}
            assertEquals(signal==IntentSignal.EXPLICIT || signal==IntentSignal.FOLLOW,decision.maySearch)
        }
    }

    @Test fun rankAndNoMatchQualityCannotTradeOff() {
        val ranks=listOf(RankedResult(true,1,true),RankedResult(true,2,true),
            RankedResult(true,3,true),RankedResult(true,0,false),RankedResult(false,0,true))
        val x=RetrievalQuality.measure(ranks)
        assertEquals(4,x.targets)
        assertEquals(1,x.first)
        assertEquals(3,x.top3)
        assertEquals(11.0/24,x.mrr3,1E-8)
        assertEquals(1,x.falseOffers)
        assertTrue(RetrievalQuality.compare(ranks,ranks).safe)
        assertThrows(IllegalArgumentException::class.java){RetrievalQuality.compare(ranks,ranks.reversed())}
        val mixed=ranks.toMutableList()
        mixed[0]=ranks[1]
        mixed[3]=ranks[0]
        assertFalse(RetrievalQuality.compare(ranks,mixed).safe)
        assertThrows(IllegalArgumentException::class.java){RankedResult(false,1,true)}
        assertThrows(IllegalArgumentException::class.java){RankedResult(true,2,false)}
        assertThrows(IllegalArgumentException::class.java){RankedResult(true,4,true)}
        assertThrows(IllegalArgumentException::class.java){RetrievalQuality.measure(emptyList())}
    }

    @Test fun optionalPromptBudgetsSurviveToggleAndDoNotRetainText(){
        var now=1_000L
        val w=ReminderWindow { now }
        fun take(key:String)=w.tryStart(key,allowed=true,waiting=false)
        assertFalse(take("alpha"))
        w.enable(true)
        assertFalse(w.tryStart("alpha",allowed=false,waiting=false))
        assertFalse(w.tryStart("alpha",allowed=true,waiting=true))
        assertFalse(take(""))
        assertTrue(take("alpha"))
        w.enable(false)
        w.enable(true)
        now+=29_999
        assertFalse(take("beta"))
        now++
        assertFalse(take("alpha"))
        assertTrue(take("beta"))
        now+=31_000
        assertFalse(take("gamma"))
        assertEquals(2,w.attempts)
        w.close()
        w.enable(true)
        assertFalse(w.enabled)
        assertFalse(take("delta"))
        assertFalse(w.toString().contains("alpha"))
    }
}
