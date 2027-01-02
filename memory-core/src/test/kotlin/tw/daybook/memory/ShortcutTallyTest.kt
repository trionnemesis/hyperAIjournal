package tw.daybook.memory

import org.junit.Assert.*
import org.junit.Test

class ShortcutTallyTest {
    @Test fun oneVisitCannotMoveAnActionAndTheLeaderMustWinByTwo() {
        val original=ShortcutTally.empty(5)
        val first=original.record(2)
        assertEquals(0,first.selected)
        val chosen=first.record(2)
        assertEquals(2,chosen.selected)
        val close=chosen.record(1).record(1).record(1)
        assertEquals(2,close.selected)
        assertEquals(1,close.record(1).selected)
        assertEquals(0,original.totals.sum())
    }

    @Test fun decayBoundsRetentionAndLetsNewHabitsWin() {
        var state=ShortcutTally.empty(6)
        repeat(500) {
            state=state.record(4)
            assertTrue(state.totals.sum()<=12)
        }
        repeat(15){state=state.record(5)}
        assertEquals(5,state.selected)
        assertTrue(state.totals[4] < state.totals[5])
        // A full histogram halves at the next visit. Four halvings remove a count of 12.
        val full=ShortcutTally.restore(0,listOf(12,0))
        assertEquals(listOf(6,1),full.record(1).totals)
        repeat(30){state=state.record(5)}
        assertEquals(0,state.totals[4])
    }

    @Test fun hostCannotMutateCountersOrRestoreUnboundedData() {
        val counts=mutableListOf(0,2,1)
        val tally=ShortcutTally.restore(1,counts)
        counts[0]=999
        assertEquals(listOf(0,2,1),tally.totals)
        assertThrows(IllegalArgumentException::class.java){ShortcutTally.restore(3,listOf(0,0,0))}
        assertThrows(IllegalArgumentException::class.java){ShortcutTally.restore(0,listOf(Int.MAX_VALUE,1))}
        assertThrows(IllegalArgumentException::class.java){ShortcutTally.restore(0,listOf(9,4))}
        assertThrows(IllegalArgumentException::class.java){ShortcutTally.empty(1)}
        assertThrows(IllegalArgumentException::class.java){tally.record(-1)}
    }
}
