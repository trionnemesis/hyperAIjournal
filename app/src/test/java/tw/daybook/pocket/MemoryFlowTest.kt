package tw.daybook.pocket

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Exercises the boundary between editable transcripts, persisted notes and the daily agent. */
class MemoryFlowTest {
    private val day=LocalDate.of(2028,3,1)
    private fun entry(offset:Long,hour:Int=12,id:UUID=UUID.randomUUID())=
        Entry(day.minusDays(offset).atTime(hour,0),Origin.DICTATION,"VerbatimOnly，沒有校正的版本。",id)
    private fun note(ago:Long,hour:Int=12,summary:String="我在老街散步。"):MemoryNote {
        val e=entry(ago,hour)
        return requireNotNull(MemoryNote.parse(e.filename,e.markdown(Draft(summary,""),false)))
    }

    @Test fun summaryFlowsIntoEvidenceAndResponseStaysOutsideSearch()=runBlocking {
        val text=Dictation.append("我在老街散步。","在樹下看見白鹿斯。").replace("白鹿斯","白鷺鷥")
        val e=entry(0)
        val files=mutableMapOf(e.filename to e.markdown(Draft(text,"明天回去看看"),true))
        val previous=entry(1)
        files[previous.filename]=previous.markdown(Draft("我在老街散步。",""),false)
        fun read()=MemoryShelf.read(files.keys) { files[it]?.toByteArray() }
        val plan=requireNotNull(ReflectionAgent.plan(day,read()))
        assertEquals(LocalDate.of(2028,2,29),plan.past.single().day)
        val generated=ReflectionAgent.run(plan) { prompt ->
            assertTrue("白鷺鷥" in prompt)
            assertFalse("白鹿斯" in prompt || "VerbatimOnly" in prompt || "回去看看" in prompt)
            "白鷺鷥"
        }
        assertTrue(generated.modelUsed)
        files[plan.filename]=plan.markdown(generated.question,"OnlyForMe")
        val next=read()
        assertNull(ReflectionAgent.plan(day,next))
        val search=NoteSearch(next.notes)
        assertEquals(2,search.find("老街散步").size)
        assertEquals(e.filename,search.find("白鷺鷥").single().file)
        assertTrue(search.find("OnlyForMe").isEmpty())
        assertTrue(search.find("VerbatimOnly").isEmpty())
    }

    @Test fun sourceWindowHasThreeCurrentNotesAndTwoDistinctOlderDays() {
        val rows=listOf(note(0,2),note(0,5),note(0,8),note(0,10),
            note(1,9),note(1,12),note(90),note(91))
        val plan=requireNotNull(ReflectionAgent.plan(day,MemoryShelf(rows,emptySet())))
        assertEquals(listOf("10","08","05"),plan.current.map {it.file.substring(11,13)})
        assertEquals(listOf(day.minusDays(1),day.minusDays(90)),plan.past.map {it.day})
        assertEquals(5,plan.markdown("哪一刻最清楚？","").lines().count { it.startsWith("- [[") })
    }

    @Test fun duplicateIdMalformedUtf8AndIndexBudgetAreHandled() {
        val first=entry(0)
        val duplicate=entry(1,id=first.id)
        val bad=entry(2)
        val text=Draft("聽見鳥鳴。","")
        val raw=mapOf(first.filename to first.markdown(text,false).toByteArray(),
            duplicate.filename to duplicate.markdown(text,false).toByteArray(),
            bad.filename to byteArrayOf(0xC3.toByte(),0x28))
        val shelf=MemoryShelf.read(raw.keys) {raw[it]}
        assertEquals(2,shelf.skipped)
        assertEquals(first.id,shelf.notes.single().id)
        val large=(0L..30L).associate { ago ->
            val e=entry(ago)
            e.filename to e.markdown(Draft("記".repeat(6000),""),false).toByteArray()
        }
        val limited=MemoryShelf.read(large.keys) {large[it]}
        assertTrue(limited.limited)
        assertEquals(MemoryShelf.MAX_INDEX_CHARS,limited.notes.sumOf {it.summary.length})
    }

    @Test fun concurrentChangeOfSelectedSummaryOrPlanRevokesCommit() {
        val recent=note(0)
        val old=note(1)
        val snapshot=MemoryShelf(listOf(recent,old),emptySet())
        val p=ReflectionAgent.plan(day,snapshot)!!
        val edited=entry(0,id=recent.id)
        for(draft in listOf(Draft(recent.summary,"更新待辦"), Draft("散步的事寫錯了。",""))){
            val changed=MemoryNote.parse(edited.filename,edited.markdown(draft,false))!!
            assertFalse(p.matches(day,MemoryShelf(listOf(changed,old),emptySet())))
        }
        assertFalse(p.matches(day,MemoryShelf(listOf(recent),emptySet())))
    }

    @Test fun cancellationStopsAgentAndNeverBecomesDraftOrRetry() {
        val plan=ReflectionAgent.plan(day,MemoryShelf(listOf(note(0)),emptySet()))!!
        var calls=0
        assertThrows(CancellationException::class.java) {
            runBlocking { ReflectionAgent.run(plan) { calls++; throw CancellationException("leave") } }
        }
        assertEquals(1,calls)
    }

    @Test fun olderPhraseAndUnseenSuffixCannotBePresentedAsTodaysFocus()=runBlocking {
        val recent=note(0,summary="我在老街散步。"+"記".repeat(150)+"許願池")
        val old=note(1,summary="經過老街散步，看見風車。")
        val plan=ReflectionAgent.plan(day,MemoryShelf(listOf(recent,old),emptySet()))!!
        assertTrue(plan.past.isNotEmpty())
        assertFalse("許願池" in ReflectionAgent.prompt(plan))
        for(focus in listOf("風車","許願池","記".repeat(25),"123456","<tool>")) {
            assertEquals(ReflectionAgent.fallback,ReflectionAgent.run(plan){focus})
        }
    }
}
