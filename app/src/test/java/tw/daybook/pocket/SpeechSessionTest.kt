package tw.daybook.pocket

import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

class SpeechSessionTest {
    private class Model:AutoCloseable {
        var closes=0
        override fun close(){closes++}
    }
    @Test fun preloadAndBorrowReuseOneModelUntilDismissed()=runBlocking {
        val slot=SpeechSession {Model()}
        val first=slot.borrow {it}
        assertSame(first,slot.borrow {it})
        slot.detach()?.close()
        assertEquals(1,first.closes)
        val second=slot.borrow {it}
        assertNotSame(first,second)
        slot.detach()?.close()
        assertNull(slot.detach())
        assertEquals(1,second.closes)
    }
    @Test fun noUseAfterCloseWhenLeavingDuringInference()=runBlocking {
        val slot=SpeechSession {Model()}
        val started=CompletableDeferred<Model>()
        val gate=CompletableDeferred<Unit>()
        val running=launch {slot.borrow {started.complete(it);gate.await()}}
        val first=started.await()
        assertNull(slot.detach())
        assertEquals(0,first.closes)
        gate.complete(Unit)
        running.join()
        assertEquals(1,first.closes)
        assertNull(slot.detach())
    }
    @Test fun cancellationOrFailedRunCannotFeedTheNextTurn()=runBlocking {
        val slot=SpeechSession {Model()}
        val ready=CompletableDeferred<Model>()
        val job=launch {slot.borrow {ready.complete(it);awaitCancellation()}}
        val first=ready.await()
        job.cancelAndJoin()
        assertEquals(1,first.closes)
        val second=slot.borrow {it}
        assertNotSame(first,second)
        assertTrue(runCatching {slot.borrow<Unit>{error("failed model")}}.isFailure)
        assertEquals(1,second.closes)
        assertNull(slot.detach())
    }
}
