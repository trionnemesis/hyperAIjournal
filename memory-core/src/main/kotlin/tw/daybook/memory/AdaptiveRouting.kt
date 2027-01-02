package tw.daybook.memory

/** Only the host can inspect user text, request consent, load models, or invoke a registry. */
enum class IntentSignal { BLOCKED, EXPLICIT, FOLLOW, INDIRECT, AMBIGUOUS }

enum class RecallPath(val maySearch: Boolean) {
    SKIP(false), RULE(true), FOLLOW(true), SEMANTIC(true), CLARIFY(false), REVIEW_DECISION(false)
}

data class RoutingContext(val semantic: Boolean = true, val allowDecisionReview: Boolean = false)

data class IntentScore(val yes: Float, val no: Float) {
    init { require(yes in -1f..1f && no in -1f..1f) }
}

data class IntentThreshold(val minimum: Float, val margin: Float) {
    init { require(minimum in .65f..1f && margin in .06f..1f) }
    fun accepts(score: IntentScore) = score.yes >= minimum && score.yes - score.no >= margin

    companion object { val BASELINE = IntentThreshold(.65f, .06f) }
}

/**
 * One selection, no implicit cloud invocation or fallback. A missing score is a local failure.
 * Even a positive result must go through WorkflowEngine and its policy before a tool can run.
 */
class AdaptiveRouter(private val threshold: IntentThreshold = IntentThreshold.BASELINE) {
    suspend fun choose(
        signal: IntentSignal, context: RoutingContext, classify: suspend () -> IntentScore?
    ): RecallPath {
        fun review() = if (context.allowDecisionReview) RecallPath.REVIEW_DECISION else RecallPath.CLARIFY
        return when (signal) {
            IntentSignal.BLOCKED -> RecallPath.SKIP
            IntentSignal.EXPLICIT -> RecallPath.RULE
            IntentSignal.FOLLOW -> RecallPath.FOLLOW
            IntentSignal.AMBIGUOUS -> review()
            IntentSignal.INDIRECT -> {
                if (!context.semantic) return RecallPath.CLARIFY
                val score = classify() ?: return RecallPath.CLARIFY
                when {
                    threshold.accepts(score) -> RecallPath.SEMANTIC
                    score.yes >= threshold.minimum && score.yes > score.no -> review()
                    else -> RecallPath.SKIP
                }
            }
        }
    }
}

/** Single-use handle. No text on the handle, even while held by a dismissed dialog. */
class DecisionReview internal constructor()

/**
 * One instance per conversation, on the same serial dispatcher as the host controls.
 * Does not authorize memory sharing. The host validates the current connection, page,
 * foreground state and pause acknowledgement at the time of the affirmative gesture.
 */
class DecisionApproval(
    private val clock: () -> Long,
    private val maxCalls: Int = 12,
    private val ttlMs: Long = 90_000
) {
    init { require(maxCalls in 0..12 && ttlMs in 1..90_000) }
    private class Open(val token: DecisionReview, val question: String, val revision: Int, val opened: Long)
    private var pending: Open? = null
    var calls = 0
        private set
    val available get() = calls < maxCalls

    fun review(question: String, revision: Int): DecisionReview? {
        pending = null
        if (!available || !Evidence.validLine(question, 160)) return null
        return DecisionReview().also { pending = Open(it, question, revision, clock()) }
    }

    fun cancel() { pending = null }

    fun take(token: DecisionReview, question: String, revision: Int, active: Boolean): Boolean {
        val before = pending ?: return false
        if (token !== before.token) return false
        pending = null
        val now = clock()
        if (!active || !available || before.question != question || before.revision != revision ||
            before.opened < 0L || now < before.opened || now - before.opened >= ttlMs) return false
        calls++
        return true
    }
}
