package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test

class MicRequestTest {
    @Test fun leavingPageBeforeVerificationRevokesLiveEvenAfterReturning() {
        val gate=MicRequest()
        val earlier=gate.checkLive()
        gate.clear()
        val next=gate.checkLive()
        assertFalse(gate.ready(earlier,"00000000"))
        assertNull(gate.takeLive())
        assertTrue(gate.ready(next,"00000000"))
        assertFalse(gate.ready(next,"00000000"))
        assertEquals("00000000",gate.takeLive())
        assertNull(gate.takeLive())
    }
    @Test fun backgroundOrNavigationDiscardsLatePermissions() {
        val gate=MicRequest()
        val check=gate.checkLive()
        assertTrue(gate.ready(check,"00000000"))
        gate.clear()
        assertNull(gate.takeLive())
        gate.askLocal()
        gate.clear()
        assertFalse(gate.takeLocal())
    }
    @Test fun localAndLiveCallbacksCannotAuthorizeEachOther() {
        val gate=MicRequest()
        val old=gate.checkLive()
        gate.askLocal()
        assertFalse(gate.ready(old,"00000000"))
        assertNull(gate.takeLive())
        assertTrue(gate.takeLocal())
        assertFalse(gate.takeLocal())
        gate.askLocal()
        val check=gate.checkLive()
        assertTrue(gate.ready(check,"00000000"))
        assertFalse(gate.takeLocal())
        assertEquals("00000000",gate.takeLive())
    }
    @Test fun pauseDuringVerificationCancelsOnlyUnconfirmedCheck() {
        val gate=MicRequest()
        val check=gate.checkLive()
        gate.interruptCheck()
        assertFalse(gate.ready(check,"00000000"))
        val active=gate.checkLive()
        assertTrue(gate.ready(active,"00000000"))
        gate.interruptCheck() // Android permission dialog may pause the underlying activity.
        assertEquals("00000000",gate.takeLive())
    }
}
