package tw.daybook.memory

enum class ShadowOutcome { SAME, RECOVERED, CHANGED, LOST }

/** Call-local counts. A changed result is an observation, not proof of a better answer. */
class ShadowTally {
    private val counts = IntArray(ShadowOutcome.entries.size)
    fun record(outcome: ShadowOutcome) { counts[outcome.ordinal]++ }
    operator fun get(outcome: ShadowOutcome) = counts[outcome.ordinal]
    val total get() = counts.sum()
}

class ShadowReport internal constructor(val delta: RetrievalDelta?) {
    val recovered get() = delta?.let { it.after.top3 - it.before.top3 } ?: 0
    /** No eligible source, a regression, or no gain all keep a term out of service. */
    val passed get() = delta != null && delta.safe && recovered > 0
}

object ShadowEvaluation {
    fun <T : Any> compare(baseline: T?, candidate: T?): ShadowOutcome = when {
        baseline == candidate -> ShadowOutcome.SAME
        baseline == null -> ShadowOutcome.RECOVERED
        candidate == null -> ShadowOutcome.LOST
        else -> ShadowOutcome.CHANGED
    }

    /**
     * Known-item replay. Labels come from the text of each source, never from consent.
     * The misheard spelling should find a source with the intended one. Every source that
     * really contains the misheard spelling must still find itself after a forced rewrite.
     * Sources without that spelling produce identical queries, so they are not ranked again.
     */
    fun replay(sources: List<String>, heard: String, meant: String, rank: (String) -> List<Int>): ShadowReport {
        require(LearnedTerm.valid(heard) && LearnedTerm.valid(meant))
        fun observe(query: String, targets: Set<Int>): RankedResult {
            val order = rank(query).take(3)
            require(order.all { it in sources.indices })
            return RankedResult(true, order.indexOfFirst { it in targets } + 1, order.isNotEmpty())
        }
        val before = mutableListOf<RankedResult>()
        val after = mutableListOf<RankedResult>()
        val relevant = sources.indices.filter { meant in sources[it] }.toSet()
        if (relevant.isEmpty()) return ShadowReport(null)
        before.add(observe(heard, relevant))
        after.add(observe(meant, relevant))
        for (i in sources.indices) {
            if (heard !in sources[i]) continue
            before.add(observe(sources[i], setOf(i)))
            after.add(observe(sources[i].replace(heard, meant), setOf(i)))
        }
        return ShadowReport(RetrievalQuality.compare(before, after))
    }
}
