package tw.daybook.memory

import java.util.ArrayDeque

enum class WorkflowPhase { IDLE, ROUTING, READING, OFFERED, REVIEW, VERIFYING, COMPLETE, CLOSED }
enum class Stage { INPUT, LOOKUP, READ, PREVIEW, CANCEL, VERIFY, HANDOFF, RECEIPT, RESET, POLICY, CLOSE }
enum class StopReason {
    PERMISSION, READ_LIMIT, SHARE_LIMIT, PROTECTED, EXPIRED, INVALID, AMBIGUOUS, STALE, NO_MATCH,
    CANCELLED, FAILURE, WORK_TIMEOUT, RECEIPT_TIMEOUT, UNCONFIRMED
}

/** Values are intentionally limited to finite categories and monotonic durations. */
data class WorkflowEvent(val stage: Stage, val stop: StopReason?, val elapsedMs: Long)
data class WorkflowReport(
    val events: Long, val turns: Int, val reads: Int, val offers: Int, val previews: Int,
    val checks: Int, val cancelled: Int, val blocked: Int, val failures: Int, val timeouts: Int,
    val lookupMs: Long, val verifyMs: Long, val lastStop: StopReason?, val stats: Stats,
    val recent: List<WorkflowEvent>
)

/** Separate from session data. No caller-supplied strings, object references or wall clock. */
internal class AgentObservability(private val capacity: Int) {
    init { require(capacity in 0..128) }
    private val history = ArrayDeque<WorkflowEvent>()
    private var events = 0L
    private var turns = 0
    var reads = 0
        private set
    private var offers = 0
    private var previews = 0
    private var cancelled = 0
    private var checks = 0
    private var blocked = 0
    private var failures = 0
    private var timeouts = 0
    private var lookupMs = 0L
    private var verifyMs = 0L
    private var lastStop: StopReason? = null

    fun record(stage: Stage, stop: StopReason? = null, elapsedMs: Long = 0L) {
        events++
        if (capacity > 0) {
            if (history.size == capacity) history.removeFirst()
            history.addLast(WorkflowEvent(stage, stop, elapsedMs))
        }
        when (stage) {
            Stage.INPUT -> turns++
            Stage.READ -> reads++
            Stage.LOOKUP -> {
                if (stop == null) offers++
                lookupMs += elapsedMs
            }
            Stage.PREVIEW -> if (stop == null) previews++
            Stage.VERIFY -> {
                checks++
                verifyMs += elapsedMs
            }
            else -> Unit
        }
        if (stop == null) return
        lastStop = stop
        when (stop) {
            StopReason.WORK_TIMEOUT, StopReason.RECEIPT_TIMEOUT -> timeouts++
            StopReason.FAILURE -> failures++
            StopReason.CANCELLED -> cancelled++
            StopReason.NO_MATCH, StopReason.UNCONFIRMED -> Unit
            else -> blocked++
        }
    }

    fun snapshot(stats: Stats) = WorkflowReport(events, turns, reads, offers, previews, checks,
        cancelled, blocked, failures, timeouts, lookupMs, verifyMs, lastStop, stats, history.toList())
}
