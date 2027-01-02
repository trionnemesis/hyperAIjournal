package tw.daybook.memory

import org.junit.Assert.*
import org.junit.Test

class PersonalizationTest {
    private val empty = PersonalVocabulary.EMPTY
    private val none = { _: String -> false }

    @Test fun twoConfirmationsAndReplayAreBothRequired() {
        val once = empty.confirm("物語", "霧嶼", true)
        assertEquals(TermState.TRIAL, once.find("物語")!!.state)
        assertNull(once.rewrite("物語茶", TermState.ACTIVE, none))
        assertEquals(TermState.TRIAL, once.confirm("物語", "霧嶼", false).find("物語")!!.state)
        val active = once.confirm("物語", "霧嶼", true)
        assertEquals(TermState.ACTIVE, active.find("物語")!!.state)
        assertEquals("我的霧嶼茶", active.rewrite("我的物語茶", TermState.ACTIVE, none)!!.text)
        // A later failed replay takes a term out of service instead of keeping old trust.
        assertEquals(TermState.TRIAL, active.confirm("物語", "霧嶼", false).find("物語")!!.state)
        // A different intended word starts again.
        val other = active.confirm("物語", "霧雨", true).find("物語")!!
        assertEquals(1, other.confirmed)
        assertEquals(TermState.TRIAL, other.state)
    }

    @Test fun oneObjectionStopsAnActiveTermAndTwoStopATrial() {
        val trial = empty.confirm("物語", "霧嶼", true)
        val active = trial.confirm("物語", "霧嶼", true)
        assertEquals(TermState.PAUSED, active.reject("物語").find("物語")!!.state)
        assertNull(active.reject("物語").rewrite("物語", TermState.ACTIVE, none))
        assertEquals(TermState.TRIAL, trial.reject("物語").find("物語")!!.state)
        assertEquals(TermState.PAUSED, trial.reject("物語").reject("物語").find("物語")!!.state)
        // Teaching a stopped word again does not restore its old count.
        assertEquals(1, active.reject("物語").confirm("物語", "霧嶼", true).find("物語")!!.confirmed)
        assertEquals(trial, trial.reject("不存"))
    }

    @Test fun literalEvidenceWinsAndReplacementIsASinglePass() {
        fun learn(vararg pairs: Pair<String, String>) = pairs.fold(empty) { v, (a, b) ->
            v.confirm(a, b, true).confirm(a, b, true)
        }
        val words = learn("物語" to "霧嶼", "霧嶼" to "物語", "物語茶" to "霧嶼茶")
        val result = words.rewrite("物語茶和霧嶼", TermState.ACTIVE, none)!!
        assertEquals("霧嶼茶和物語", result.text)
        assertEquals(2, result.terms.size)
        assertNull(learn("物語" to "霧嶼").rewrite("物語", TermState.ACTIVE) { it == "物語" })
    }

    @Test fun boundedStorageNeverDropsWorkingTermsSilently() {
        fun word(n: Int) = "甲" + ('一' + n)
        var words = empty
        for (i in 0 until PersonalVocabulary.LIMIT) words = words.confirm(word(i), "乙" + ('一' + i), false)
        assertThrows(IllegalStateException::class.java) { words.confirm("物語", "霧嶼", false) }
        val room = words.reject(word(5)).reject(word(5)).confirm("物語", "霧嶼", false)
        assertEquals(PersonalVocabulary.LIMIT, room.terms.size)
        assertNull(room.find(word(5)))
        assertThrows(IllegalArgumentException::class.java) {
            PersonalVocabulary.restore(listOf(LearnedTerm("物語", "霧嶼"), LearnedTerm("物語", "霧雨")), false)
        }
        for ((a, b) in listOf("一" to "二", "物語" to "霧", "物語" to "物語", "1二" to "二二", "物 語" to "霧嶼茶"))
            assertThrows(IllegalArgumentException::class.java) { LearnedTerm(a, b) }
        assertThrows(IllegalArgumentException::class.java) { LearnedTerm("物語", "霧嶼", 1, 0, TermState.ACTIVE) }
    }

    @Test fun erasedSourceRemovesOnlyOrphanedWordsAndTextIsNotLogged() {
        val words = empty.confirm("物語", "霧嶼", true).confirm("青藍", "青嵐", true).automatic(true)
        val kept = words.purge("霧嶼和青嵐", listOf("青嵐筆記本"))
        assertEquals(listOf("青嵐"), kept.terms.map { it.meant })
        assertTrue(kept.automatic)
        assertEquals(0, kept.forget("青藍").terms.size)
        for (value in listOf(words, words.terms.first(), words.rewrite("物語", TermState.TRIAL, none)!!))
            assertFalse(Regex("[一-鿿]").containsMatchIn(value.toString()))
    }

    private fun rank(sources: List<String>): (String) -> List<Int> = { query ->
        val parts = query.windowed(2).toSet()
        sources.indices.map { it to sources[it].windowed(2).count(parts::contains) }
            .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    @Test fun replayRequiresAGainAndNoRegression() {
        val good = listOf("霧嶼茶在櫃子", "紅茶在抽屜")
        val passed = ShadowEvaluation.replay(good, "物語", "霧嶼", rank(good))
        assertTrue(passed.passed)
        assertEquals(1, passed.recovered)
        // A source that genuinely uses the spelling loses itself after a forced rewrite.
        val conflict = listOf("霧嶼茶在櫃子", "物語")
        assertFalse(ShadowEvaluation.replay(conflict, "物語", "霧嶼", rank(conflict)).passed)
        val absent = listOf("紅茶在抽屜")
        assertNull(ShadowEvaluation.replay(absent, "物語", "霧嶼", rank(absent)).delta)
        assertFalse(ShadowEvaluation.replay(good, "物語", "霧嶼") { emptyList() }.passed)
    }

    @Test fun shadowOutcomesAreObservationsOnly() {
        val tally = ShadowTally()
        val pairs = listOf(null to null, "a" to "a", null to "a", "a" to "b", "a" to null)
        pairs.forEach { (a, b) -> tally.record(ShadowEvaluation.compare(a, b)) }
        assertEquals(listOf(2, 1, 1, 1), ShadowOutcome.entries.map { tally[it] })
        assertEquals(5, tally.total)
    }
}
