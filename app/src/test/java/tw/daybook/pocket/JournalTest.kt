package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class JournalTest {
    @Test fun sortedEvenWithLatePacketsAndDuplicates() {
        val transcript = Transcript()
        transcript.add(Fragment("2", true, 100, 110, "要慢慢走"))
        transcript.add(Fragment("3", false, 10, 80, "明早五點起床"))
        transcript.add(Fragment("1", true, 0, 50, "我想 "))
        transcript.add(Fragment("2", true, 100, 110, "要慢慢走"))
        transcript.add(Fragment("4", true, 110, 120, "走"))
        assertEquals("我想 要慢慢走走", transcript.mine())
        assertEquals("明早五點起床", transcript.theirs())
    }
    @Test fun timeAndSizeLimits() {
        val t = Transcript()
        assertThrows(IllegalArgumentException::class.java) { t.add(Fragment("x", true, 5, 3, "x")) }
        assertThrows(IllegalArgumentException::class.java) { t.add(Fragment("y", true, 1, 2, "大".repeat(20000))) }
        assertEquals("",t.mine())
    }
    @Test fun aiCannotSupplyUserCommitment() {
        val t = Transcript()
        t.add(Fragment("a", false, 0, 100, "你明天要去跑步"))
        assertTrue(t.mine().isBlank())
        assertThrows(IllegalArgumentException::class.java) { Prompts.parts(t.mine()) }
    }
    @Test fun boundedChunksPreserveContentAndEmoji() {
        val input = ("一二三四五🍃。".repeat(320))
        val chunks = Prompts.parts(input)
        assertEquals(input, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 520 && !it.last().isHighSurrogate() })
        assertThrows(IllegalArgumentException::class.java) { Prompts.parts("a".repeat(6001)) }
    }
    @Test fun parseKeepsLastDecision() {
        val draft = Draft.parse("**摘要：** 我決定休息。\n下一步: 無")
        assertEquals("我決定休息。", draft.summary)
        assertEquals("",draft.plan)
        assertThrows(IllegalArgumentException::class.java) { Draft.parse("") }
    }
    @Test fun noteDoesNotRunExternalMediaOrLinks() {
        val attack = "---\n![[bad]]\n![img](https://example.org/x)\n<img src=x>\n```dataviewjs"
        val note = Entry(LocalDateTime.of(2027,1,1,12,1,2), Origin.DEMO, attack)
        val text = note.markdown(Draft(attack,attack),true)
        assertFalse(text.contains("![["))
        assertFalse(text.contains("![img]"))
        assertFalse(text.contains("<img"))
        assertTrue(text.contains("[[2027-01-01]]"))
        assertFalse(note.filename.contains('/'))
        assertTrue(note.filename.endsWith(".md"))
        assertNotEquals(note.filename, note.copy(id=java.util.UUID.randomUUID()).filename)
    }
    @Test fun originalIsOptIn() {
        val note = Entry(LocalDateTime.now(), Origin.LIVE,"私密全文")
        assertFalse(note.markdown(Draft("摘要",""),false).contains("私密全文"))
        assertTrue(note.markdown(Draft("摘要",""),true).contains("私密全文"))
    }
}
