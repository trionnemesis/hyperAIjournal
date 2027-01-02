package tw.daybook.memory

enum class TermState { TRIAL, ACTIVE, PAUSED }

/** Two equal-length spellings of one spoken term. The host proves that they sound alike. */
data class LearnedTerm(
    val heard: String, val meant: String, val confirmed: Int = 1, val rejected: Int = 0,
    val state: TermState = TermState.TRIAL
) {
    init {
        require(valid(heard) && valid(meant) && heard != meant && heard.length == meant.length)
        require(confirmed in 0..MAX_COUNT && rejected in 0..MAX_COUNT)
        require(state != TermState.ACTIVE || confirmed >= PersonalVocabulary.CONFIRMATIONS)
    }
    /** Personal words must not reach a log through a generated string. */
    override fun toString() = "LearnedTerm($state)"

    companion object {
        const val MAX_COUNT = 99
        fun valid(text: String) = text.length in 2..6 && text.all { Character.isLetter(it) && !it.isSurrogate() }
    }
}

class Rewrite internal constructor(val text: String, val terms: List<LearnedTerm>) {
    override fun toString() = "Rewrite(${terms.size})"
}

/**
 * Immutable. Only an explicit statement about the word itself may call confirm or reject.
 * Sharing, declining a result, silence and dwell time are not feedback about a word.
 */
class PersonalVocabulary private constructor(val terms: List<LearnedTerm>, val automatic: Boolean) {
    /** Opt-in for recording later corrections without a second tap. It never activates a term. */
    fun automatic(value: Boolean) = PersonalVocabulary(terms, value)
    fun find(heard: String) = terms.find { it.heard == heard }

    /** A failed replay keeps the term in trial even after enough confirmations. */
    fun confirm(heard: String, meant: String, replayPassed: Boolean): PersonalVocabulary {
        val old = find(heard)?.takeIf { it.meant == meant && it.state != TermState.PAUSED }
        val count = minOf((old?.confirmed ?: 0) + 1, LearnedTerm.MAX_COUNT)
        val ready = replayPassed && count >= CONFIRMATIONS
        val next = LearnedTerm(heard, meant, count, 0, if (ready) TermState.ACTIVE else TermState.TRIAL)
        var rest = terms.filterNot { it.heard == heard }
        if (rest.size >= LIMIT) {
            val spare = rest.lastOrNull { it.state == TermState.PAUSED }
            check(spare != null) { "Vocabulary is full" }
            rest = rest - spare
        }
        return PersonalVocabulary(listOf(next) + rest, automatic)
    }

    /** One objection stops an active term. A trial term stops on the second. */
    fun reject(heard: String): PersonalVocabulary = replace(heard) {
        val count = minOf(it.rejected + 1, LearnedTerm.MAX_COUNT)
        val stop = it.state != TermState.TRIAL || count >= 2
        it.copy(rejected = count, state = if (stop) TermState.PAUSED else TermState.TRIAL)
    }

    private fun replace(heard: String, change: (LearnedTerm) -> LearnedTerm) =
        PersonalVocabulary(terms.map { if (it.heard == heard) change(it) else it }, automatic)

    fun forget(heard: String) = PersonalVocabulary(terms.filterNot { it.heard == heard }, automatic)

    /** Call when a source is erased. Words still present in another source are kept. */
    fun purge(erased: String, remaining: List<String>) = PersonalVocabulary(terms.filterNot { term ->
        term.meant in erased && remaining.none { term.meant in it }
    }, automatic)

    /**
     * One left-to-right pass, longest spelling first. Replaced text is never matched again.
     * Skip a spelling that really occurs in an eligible source, so literal evidence always wins.
     */
    fun rewrite(text: String, state: TermState, attested: (String) -> Boolean): Rewrite? {
        val usable = terms.filter { it.state == state && it.heard in text && !attested(it.heard) }
            .sortedByDescending { it.heard.length }
        if (usable.isEmpty()) return null
        val used = linkedSetOf<LearnedTerm>()
        val out = StringBuilder()
        var at = 0
        while (at < text.length) {
            val term = usable.firstOrNull { text.startsWith(it.heard, at) }
            if (term == null) out.append(text[at++]) else {
                out.append(term.meant)
                used.add(term)
                at += term.heard.length
            }
        }
        return Rewrite(out.toString(), used.toList())
    }

    override fun equals(other: Any?) = other is PersonalVocabulary && other.terms == terms && other.automatic == automatic
    override fun hashCode() = 31 * terms.hashCode() + automatic.hashCode()
    override fun toString() = "PersonalVocabulary(${terms.size})"

    companion object {
        const val LIMIT = 200
        const val CONFIRMATIONS = 2
        val EMPTY = PersonalVocabulary(emptyList(), false)
        fun restore(terms: List<LearnedTerm>, automatic: Boolean): PersonalVocabulary {
            require(terms.size <= LIMIT && terms.distinctBy { it.heard }.size == terms.size)
            return PersonalVocabulary(terms.toList(), automatic)
        }
    }
}
