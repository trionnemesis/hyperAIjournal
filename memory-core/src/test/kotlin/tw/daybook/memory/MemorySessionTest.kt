package tw.daybook.memory

import java.time.LocalDate
import kotlin.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Single-thread dispatcher substitute. Only the tests decide when a suspended read completes. */
internal fun <T> immediate(block:suspend ()->T):T {
    var completed:Result<T>?=null
    block.startCoroutine(object:Continuation<T>{
        override val context=EmptyCoroutineContext
        override fun resumeWith(result:Result<T>){completed=result}
    })
    return checkNotNull(completed){"unexpected wait"}.getOrThrow()
}

class MemorySessionTest {
    private var time=1_000L
    private var day=LocalDate.of(2027,1,2)
    private var scope:SessionScope?=SessionScope("room-A",Mode.LIVE)
    private fun newSession()=MemorySession<String>({time},{day},{scope})
    private val session=newSession()
    private val card=Evidence("synthetic-version","private-fixture",Access.GENERAL)
    private fun next(at:Long=1,words:String="one")=session.begin(Utterance(at,words))!!
    private fun suggest(at:Long=1,item:Evidence=card):Preview {
        val turn=next(at)
        val answer=immediate{ session.retrieve(turn){ Proposal("answer",item) } }
        assertEquals("answer",answer)
        return session.preview(turn)!!
    }
    private fun pause(){session.clear();scope=SessionScope("room-A",Mode.PAUSED)}

    @Test fun duplicateAssistantAndLateResultsDoNotAdvance(){
        val t=next()
        assertNull(session.begin(Utterance(1,"one")))
        assertNull(session.begin(Utterance(2,"assistant",Speaker.ASSISTANT)))
        assertTrue(session.current(t))
        var reads=0
        immediate {session.retrieve(t){reads++;Proposal("alpha",card)}}
        assertNull(immediate {session.retrieve(t){reads++;Proposal("beta",card)}})
        assertEquals(1,reads)
        val f=next(2,"more")
        assertEquals("alpha",f.previous)
        immediate {session.retrieve(f){Proposal("beta",card,true)}}
        val refined=next(2,"more?")
        assertEquals("alpha",refined.previous)
        assertNull(session.preview(f))
        session.clear()
        assertNull(immediate { session.retrieve(refined){fail("read cancelled turn");null} })
    }
    @Test fun olderEventCannotReplaceNewerPreview(){
        val current=next(9)
        immediate{ session.retrieve(current){Proposal("first",card)} }
        val p=session.preview(current)!!
        assertNull(session.begin(Utterance(8,"late")))
        assertTrue(session.current(current))
        assertNotNull(immediate{session.authorize(p){card}})
    }
    @Test fun omittedSelectionIsNeverAConsentForPrivateEvidence(){
        pause()
        assertNull(session.manual(Evidence(1,"manual",Access.MANUAL)))
    }
    @Test fun failingRecheckDoesNotBlockANewerGrant(){
        val old=suggest(1)
        var latest:Delivery?=null
        assertNull(immediate{session.authorize(old){
            val newPreview=suggest(2)
            latest=session.authorize(newPreview){card}
            card
        }})
        val sent=checkNotNull(latest)
        assertTrue(session.receipt(sent.id,true))
        assertEquals(Stats(issued=1,received=1),session.stats)
    }
    @Test fun onlyFreshUserActionMayYieldPayload(){
        val p=suggest()
        assertFalse(p.toString().contains(card.text))
        assertFalse(card.toString().contains(card.text))
        assertFalse(SessionScope("room-secret",Mode.LIVE).toString().contains("secret"))
        assertFalse(Utterance(1,"do-not-log").toString().contains("do-not-log"))
        assertNull(immediate{newSession().authorize(p){error("wrong session")}})
        val out=immediate{session.authorize(p){card}}!!
        assertEquals(card.text,out.text)
        assertEquals(Mode.LIVE,out.mode)
        assertFalse(out.toString().contains(card.text))
        assertNull(immediate{session.authorize(p){error("duplicate")}})
        assertTrue(session.waiting)
        assertFalse(session.receipt(out.id+1,true))
        assertTrue(session.receipt(out.id,true))
        assertFalse(session.receipt(out.id,true))
        assertEquals(1,session.stats.received)
        assertNull(immediate{session.authorize(p){error("old")}})
    }
    @Test fun cancelAllowsAnotherPreviewWithoutReusingConsent(){
        val turn=next()
        immediate{session.retrieve(turn){Proposal("a",card)}}
        val old=session.preview(turn)!!
        session.cancel(old)
        val p=session.preview(turn)!!
        session.cancel(old)
        assertNull(immediate{session.authorize(old){card}})
        val sent=immediate{session.authorize(p){card}}!!
        assertNull(session.preview(turn))
        session.receipt(sent.id,true)
        assertNull(session.preview(turn))
        assertEquals("a",next(2).previous)
    }
    @Test fun localOnlyPrivateAndExpiredStayOutOfAutomaticResults(){
        for((i,item) in listOf(Evidence(1,"x",Access.LOCAL),Evidence(2,"x",Access.MANUAL),
            Evidence(3,"x",Access.GENERAL,day)).withIndex()){
            val turn=next(i+1L)
            assertNull(immediate{session.retrieve(turn){Proposal("not allowed",item)}})
            assertNull(session.preview(turn))
        }
        val private=Evidence(4,"one",Access.MANUAL)
        assertNull(session.manual(private))
        pause()
        assertNull(session.manual(Evidence(5,"x",Access.LOCAL)))
        assertNull(session.manual(private,selected=false))
        val p=session.manual(private,selected=true)!!
        val out=immediate{session.authorize(p){private}}!!
        assertEquals(Mode.PAUSED,out.mode)
        assertFalse(session.receipt(0,true))
        assertTrue(session.receipt(out.id,false))
        assertFalse(session.receipt(out.id,true))
        assertEquals(1,session.stats.unconfirmed)
    }
    @Test fun rejectControlsMalformedAndOversizedPreviews(){
        pause()
        for(s in listOf("", " ", "line\nbreak","zero\u200bwidth","para\u2029end","bad\ud800","bad\udb40\udc01","a".repeat(121)))
            assertNull(session.manual(Evidence(1,s,Access.GENERAL)))
        assertNotNull(session.manual(Evidence(1,"a".repeat(118)+"🌱",Access.GENERAL)))
    }
    @Test fun recheckBoundToVersionTextScopeTimeAndPolicy(){
        pause()
        for(replacement in listOf(null,Evidence("new",card.text,Access.GENERAL),
            Evidence(card.revision,"substitution",Access.GENERAL),Evidence(card.revision,card.text,Access.MANUAL),
            Evidence(card.revision,card.text,Access.GENERAL,day.plusDays(1)))){
            val p=session.manual(card)!!
            assertNull(immediate{session.authorize(p){replacement}})
            assertNull(immediate{session.authorize(p){card}})
        }
        val limited=Evidence(2,"expires",Access.GENERAL,day.plusDays(1))
        val p=session.manual(limited)!!
        assertNull(immediate{session.authorize(p){day=day.plusDays(1);limited}})
        val other=session.manual(card)!!
        assertNull(immediate{session.authorize(other){scope=SessionScope("room-B",Mode.PAUSED);card}})
        assertEquals(0,session.stats.issued)
    }
    @Test fun foregroundModeAndFailureConsumeTheAttempt(){
        val p=suggest()
        scope=null
        assertNull(immediate{session.authorize(p){error("background")}})
        scope=SessionScope("room-A",Mode.LIVE)
        assertNull(immediate{session.authorize(p){error("consumed")}})
        val q=suggest(2)
        assertNull(immediate{session.authorize(q){pause();card}})
        val third=session.manual(card)!!
        assertThrows(IllegalStateException::class.java){immediate{session.authorize(third){error("fixture")}}}
        assertNull(immediate{session.authorize(third){card}})
        assertFalse(session.waiting)
    }
    @Test fun interruptDuringReadAndClosePreventLateDelivery(){
        val p=suggest()
        var suspended:Continuation<Evidence?>?=null
        var returned=false
        val authorize:suspend ()->Delivery?={session.authorize(p){suspendCoroutine{suspended=it}}}
        authorize.startCoroutine(object:Continuation<Delivery?>{
            override val context=EmptyCoroutineContext
            override fun resumeWith(result:Result<Delivery?>){assertNull(result.getOrThrow());returned=true}
        })
        assertNull(immediate{session.authorize(p){error("double tap")}})
        session.close()
        checkNotNull(suspended).resume(card)
        assertTrue(returned)
        assertNull(session.begin(Utterance(7,"old conversation")))
        assertEquals(0,session.stats.issued)
    }
    @Test fun limitedDepthTtlAndIndependentTimeouts(){
        suggest()
        for(i in 1..4){
            val turn=next(1L+i,"again")
            assertNotNull(turn.previous)
            assertNotNull(immediate{session.retrieve(turn){Proposal("item$i",card,true)}})
        }
        val exhausted=next(6,"again")
        assertNull(exhausted.previous)
        assertNull(immediate{session.retrieve(exhausted){Proposal("wrong",card,true)}})
        val late=next(7)
        assertNull(immediate{session.retrieve(late){time+=4501;Proposal("late",card)}})
        val p=suggest(8)
        assertNull(immediate{session.authorize(p){time+=4501;card}})
        val q=suggest(9)
        time+=90000
        assertNull(immediate{session.authorize(q){error("expired")}})
        assertNull(next(10).previous)
    }
    @Test fun timeoutNeverAcknowledgesAnotherHandoff(){
        val a=immediate{session.authorize(suggest(1)){card}}!!
        assertTrue(session.receipt(a.id,false))
        val b=immediate{session.authorize(suggest(2)){card}}!!
        assertNotEquals(a.id,b.id)
        assertFalse(session.receipt(a.id,true))
        assertTrue(session.waiting)
        session.close()
        assertFalse(session.receipt(b.id,true))
        assertEquals(2,session.stats.unconfirmed)
        assertFalse(session.waiting)
    }
}
