package tw.daybook.memory

import java.time.LocalDate
import java.util.concurrent.CancellationException

/** One local clarification requested by the user, never a grant to transmit. */
class UserLookup<T:Any> internal constructor(val turn: Turn<T>)

/** Correlation for the trusted transport. Never put this handle in a trace. */
class Handoff internal constructor(val id: Long, val mode: Mode)

/**
 * One serial dispatcher per conversation. Resolving, reading and checking may suspend.
 * The host owns user gestures, foreground checks, cancelling blocking I/O and a receipt timer.
 * A new turn may start while the previous handoff is awaiting its separate receipt.
 */
class WorkflowEngine<T : Any>(
    private val clock: () -> Long,
    private val today: () -> LocalDate,
    activeScope: () -> SessionScope?,
    policy: PolicyEngine,
    val limits: Limits = Limits(),
    historyLimit: Int = 48,
    val receiptMs: Long = 10_000
) {
    init { require(receiptMs > 0) }
    private val session = MemorySession<T>(clock, today, activeScope, limits)
    private val log = AgentObservability(historyLimit)
    private var rules = policy
    private var tool: String? = null
    private var open: Preview? = null
    private var pending: Handoff? = null
    private var issuedAt = 0L
    private var epoch = 0L
    private var missed: Turn<T>? = null
    private var manualTurn: Turn<T>? = null
    private var missedAt = 0L
    private var emptied: Turn<T>? = null
    var phase = WorkflowPhase.IDLE
        private set
    val waiting get() = session.waiting
    val stats get() = session.stats
    val hasTurn get() = session.hasTurn
    val closed get() = phase == WorkflowPhase.CLOSED
    fun current(ticket: Turn<T>) = session.current(ticket)
    fun snapshot() = log.snapshot(stats)
    private fun elapsed(start: Long) = (clock() - start).coerceAtLeast(0)

    private fun interrupted(stage: Stage, start: Long, run: Long) {
        val duration = elapsed(start)
        val reason = if (duration >= limits.workMs) StopReason.WORK_TIMEOUT else StopReason.CANCELLED
        if (epoch == run) clear()
        log.record(stage, reason, duration)
    }

    private fun transition(next: WorkflowPhase) {
        epoch++
        missed = null
        emptied = null
        manualTurn = null
        phase = next
        open = null
        tool = null
    }

    fun begin(input: Utterance): Turn<T>? {
        if (closed) return null
        val ticket = session.begin(input)
        if (ticket != null) {
            transition(WorkflowPhase.ROUTING)
            log.record(Stage.INPUT)
        } else if (!hasTurn && input.speaker == Speaker.USER) {
            transition(WorkflowPhase.IDLE)
        }
        return ticket
    }

    suspend fun <Q : Any> dispatch(
        registry: ToolRegistry<Q, T>, ticket: Turn<T>,
        resolve: suspend (Utterance, T?) -> Q?
    ): SkillResult<T> {
        if (!current(ticket) || ticket.started) return SkillResult(null, SkillTrace(Outcome.IGNORED))
        val run = epoch
        val start = clock()
        var denied: StopReason? = null
        val answer = try {
            registry.guarded(session, ticket,
                canRoute = {
                    denied = when {
                        !registry.intersects(rules::grants) -> StopReason.PERMISSION
                        log.reads >= rules.maxReads -> StopReason.READ_LIMIT
                        else -> null
                    }
                    denied == null
                },
                canRead = { skill, id ->
                    denied = rules.readStop(skill, id, log.reads)
                    if (denied == null) {
                        phase = WorkflowPhase.READING
                        log.record(Stage.READ)
                    }
                    denied == null
                },
                accept = { candidate ->
                    denied = rules.candidateStop(candidate, false, today())
                    denied == null
                }, resolve = resolve)
        } catch (e: CancellationException) {
            interrupted(Stage.LOOKUP, start, run)
            throw e
        }
        val reason = denied ?: when (answer.trace.outcome) {
            Outcome.READY -> null
            Outcome.NO_MATCH, Outcome.EMPTY -> StopReason.NO_MATCH
            Outcome.IGNORED, Outcome.STALE, Outcome.REJECTED -> StopReason.STALE
            Outcome.AMBIGUOUS -> StopReason.AMBIGUOUS
            Outcome.INVALID -> StopReason.INVALID
            Outcome.DENIED -> StopReason.PERMISSION
            Outcome.FAILED -> StopReason.FAILURE
            Outcome.TIMEOUT -> StopReason.WORK_TIMEOUT
        }
        log.record(Stage.LOOKUP, reason, elapsed(start))
        if (run == epoch) {
            tool = answer.trace.tool
            phase = if (answer.value == null) WorkflowPhase.IDLE else WorkflowPhase.OFFERED
            if (answer.trace.outcome == Outcome.NO_MATCH && answer.trace.calls == 0 && ticket !== manualTurn) {
                missed = ticket
                missedAt = clock()
            }
            if (answer.trace.outcome == Outcome.EMPTY && ticket !== manualTurn) {
                emptied = ticket
                missedAt = clock()
            }
        }
        return answer
    }

    /**
     * Call only from a deliberate tap after a no-tool result. The replacement ticket
     * loses its parent and any preview. Dispatch still enforces the original policy,
     * read budget and registry. This method never performs a lookup itself.
     */
    fun requestLocal(ticket: Turn<T>): UserLookup<T>? {
        if (missed !== ticket) return null
        return retry(ticket, ticket.input.words)
    }

    /**
     * Call only from a deliberate tap after a read that found nothing. The user corrects how
     * their own words were heard. One retry per turn, without a parent, on the same read budget.
     * This method never performs a lookup, shares evidence or records what was corrected.
     */
    fun requestCorrection(ticket: Turn<T>, words: String): UserLookup<T>? {
        if (emptied !== ticket || words == ticket.input.words || !Evidence.validLine(words, 160)) return null
        return retry(ticket, words)
    }

    private fun retry(ticket: Turn<T>, words: String): UserLookup<T>? {
        if (closed || phase != WorkflowPhase.IDLE || open != null) return null
        missed = null
        emptied = null
        val now = clock()
        if (waiting || !current(ticket) || missedAt < 0 || now < missedAt || now - missedAt >= limits.ttlMs) return null
        session.clear()
        val next = begin(ticket.input.copy(words = words)) ?: return null
        manualTurn = next
        return UserLookup(next)
    }

    fun preview(ticket: Turn<T>, inline: Boolean = false): Preview? {
        if (!current(ticket) || phase != WorkflowPhase.OFFERED) return null
        if (inline && session.requiresTap) {
            log.record(Stage.PREVIEW, StopReason.PERMISSION)
            return null
        }
        val item = session.preview(ticket) ?: return null
        return review(item, inline)
    }

    fun manual(item: Evidence, selected: Boolean = false): Preview? {
        if (closed || open != null || phase == WorkflowPhase.VERIFYING) return null
        val stop = rules.previewStop(item, Mode.PAUSED, selected, null, false, stats.issued, today())
        if (stop != null) {
            log.record(Stage.PREVIEW, stop)
            return null
        }
        val preview = session.manual(item, selected) ?: return null
        return review(preview, false)
    }

    private fun review(item: Preview, direct: Boolean): Preview? {
        val stop = rules.previewStop(item.source, item.scope.mode, item.selected, tool, direct, stats.issued, today())
        log.record(Stage.PREVIEW, stop)
        if (stop != null) {
            session.cancel(item)
            return null
        }
        open = item
        phase = WorkflowPhase.REVIEW
        return item
    }

    fun cancel(item: Preview) {
        if (item !== open) return
        session.cancel(item)
        open = null
        phase = if (item.scope.mode == Mode.LIVE) WorkflowPhase.OFFERED else WorkflowPhase.IDLE
        log.record(Stage.CANCEL, StopReason.CANCELLED)
    }

    /**
     * Only call from an explicit human approval. Consume the preview before awaiting a fresh
     * version. The transport is invoked once, synchronously, with no replay on error.
     * A returned handle counts an issued handoff, never proof of receipt.
     */
    suspend fun confirm(
        item: Preview, recheck: suspend () -> Evidence?, transmit: (Delivery) -> Boolean
    ): Handoff? {
        if (item !== open || phase != WorkflowPhase.REVIEW) return null
        open = null
        val run = epoch
        val start = clock()
        val stop = rules.previewStop(item.source, item.scope.mode, item.selected, tool, false, stats.issued, today())
        if (stop != null) {
            session.cancel(item)
            phase = WorkflowPhase.IDLE
            log.record(Stage.PREVIEW, stop)
            return null
        }
        phase = WorkflowPhase.VERIFYING
        var checked = false
        var reason: StopReason? = null
        val delivery = try {
            session.authorize(item) {
                checked = true
                val fresh = recheck()
                if (fresh != null && epoch == run) {
                    reason = rules.previewStop(fresh, item.scope.mode, item.selected, tool, false,
                        stats.issued, today())
                    if (reason == null) fresh else null
                } else null
            }
        } catch (e: CancellationException) {
            interrupted(Stage.VERIFY, start, run)
            throw e
        } catch (_: Exception) {
            reason = StopReason.FAILURE
            null
        }
        val duration = elapsed(start)
        if (delivery == null && reason == null) {
            reason = if (duration >= limits.workMs) StopReason.WORK_TIMEOUT else StopReason.STALE
        }
        log.record(if (checked) Stage.VERIFY else Stage.PREVIEW, reason, duration)
        if (epoch == run) phase = if (delivery == null) WorkflowPhase.IDLE else WorkflowPhase.COMPLETE
        if (delivery == null) return null
        val handle = Handoff(delivery.id, delivery.mode)
        pending = handle
        issuedAt = clock()
        log.record(Stage.HANDOFF)
        try {
            if (!transmit(delivery)) settle(handle.id, false, StopReason.FAILURE)
        } catch (e: CancellationException) {
            settle(handle.id, false, StopReason.CANCELLED)
            throw e
        } catch (_: Exception) {
            settle(handle.id, false, StopReason.FAILURE)
        }
        return handle
    }

    /** True means a matching pending handoff was settled. Inspect stats for its actual result. */
    fun receipt(id: Long, received: Boolean): Boolean {
        if (pending?.id != id) return false
        return when {
            clock() < issuedAt || elapsed(issuedAt) >= receiptMs ->
                settle(id, false, StopReason.RECEIPT_TIMEOUT)
            received -> settle(id, true, null)
            else -> settle(id, false, StopReason.UNCONFIRMED)
        }
    }

    private fun settle(id: Long, received: Boolean, reason: StopReason?): Boolean {
        if (pending?.id != id || !session.receipt(id, received)) return false
        pending = null
        log.record(Stage.RECEIPT, reason, elapsed(issuedAt))
        return true
    }

    /** A policy change revokes outstanding previews. It never refunds work or issued deliveries. */
    fun replacePolicy(next: PolicyEngine) {
        if (closed) return
        clear()
        rules = next
        log.record(Stage.POLICY)
    }

    fun clear() {
        if (closed) return
        session.clear()
        transition(WorkflowPhase.IDLE)
        log.record(Stage.RESET)
    }

    fun close() {
        if (closed) return
        pending?.let { settle(it.id, false, StopReason.UNCONFIRMED) }
        session.close()
        transition(WorkflowPhase.CLOSED)
        log.record(Stage.CLOSE)
    }
}
