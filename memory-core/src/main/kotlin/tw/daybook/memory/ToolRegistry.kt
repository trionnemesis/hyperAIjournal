package tw.daybook.memory

import java.util.concurrent.CancellationException

internal val toolIdentifier = Regex("[a-z][a-z0-9._-]{0,47}")

/** Only a registered instance can execute the captured read. Inputs must be immutable values. */
class ReadTool<I : Any, T : Any>(
    val id: String,
    private val accepts: (I) -> Boolean,
    private val read: suspend (I, T?) -> Proposal<T>?
) {
    init { require(toolIdentifier.matches(id)) { "Invalid tool identifier" } }

    fun request(input: I): ToolCall<T> = ToolCall(this, { accepts(input) }) { previous ->
        read(input, previous)
    }
}

/** Opaque plan. No public invoke method and no string-to-code conversion. */
class ToolCall<T : Any> internal constructor(
    internal val tool: ReadTool<*, T>,
    internal val valid: () -> Boolean,
    internal val execute: suspend (T?) -> Proposal<T>?
)

/** A pure, bounded planner. Null means the skill does not handle this query. */
class AgentSkill<Q : Any, T : Any>(
    val id: String,
    internal val plan: (Q) -> ToolCall<T>?
) {
    init { require(toolIdentifier.matches(id)) { "Invalid skill identifier" } }
}

enum class Outcome {
    IGNORED, NO_MATCH, AMBIGUOUS, DENIED, INVALID, EMPTY, FAILED, STALE, TIMEOUT, REJECTED, READY
}

/** Only host-defined identifiers and counters. No arguments, exceptions, excerpts or provider IDs. */
data class SkillTrace(
    val outcome: Outcome,
    val skill: String? = null,
    val tool: String? = null,
    val calls: Int = 0
)

class SkillResult<T : Any> internal constructor(val value: T?, val trace: SkillTrace)

/**
 * Immutable host configuration. Skills with no granted tools are not invoked. Replace the registry
 * after cancelling work and clearing the session. This is not a sandbox for untrusted host code.
 */
class ToolRegistry<Q : Any, T : Any>(
    tools: List<ReadTool<*, T>>,
    skills: List<AgentSkill<Q, T>>,
    grants: Map<String, Set<String>>
) {
    private val catalog = tools.associateBy { it.id }
    private val permissions = grants.mapValues { (_, ids) -> ids.toSet() }
    private val enabled = skills.filterNot { permissions[it.id].isNullOrEmpty() }
    val toolIds: Set<String> get() = catalog.keys.toSet()
    val enabledSkillIds: Set<String> get() = enabled.map { it.id }.toSet()

    init {
        val names = skills.map { it.id }.toSet()
        require(catalog.size == tools.size) { "Duplicate tool" }
        require(names.size == skills.size) { "Duplicate skill" }
        require(permissions.keys.all { it in names }) { "Unknown skill grant" }
        require(permissions.values.all { catalog.keys.containsAll(it) }) { "Unknown tool grant" }
    }

    /**
     * Run on the session's dispatcher. Resolve may suspend for intent recognition. Only one
     * approved typed read may run per turn, even if another registry is used for the same ticket.
     * The host is responsible for cancelling blocked I/O. A late result cannot become a preview.
     */
    suspend fun dispatch(
        session: MemorySession<T>,
        ticket: Turn<T>,
        resolve: suspend (Utterance, T?) -> Q?
    ): SkillResult<T> = guarded(session, ticket, { true }, { _, _ -> true }, { true }, resolve)

    internal fun intersects(allowed: (String, String) -> Boolean) = enabled.any { skill ->
        permissions.getValue(skill.id).any { tool -> allowed(skill.id, tool) }
    }

    /** Policy gates are internal. They can narrow the registry, never substitute another call. */
    internal suspend fun guarded(
        session: MemorySession<T>,
        ticket: Turn<T>,
        canRoute: () -> Boolean,
        canRead: (String, String) -> Boolean,
        accept: (Evidence) -> Boolean,
        resolve: suspend (Utterance, T?) -> Q?
    ): SkillResult<T> {
        var status = Outcome.IGNORED
        var skillId: String? = null
        var toolId: String? = null
        var calls = 0
        val accepted = session.retrieve(ticket) read@{ previous ->
            val start = session.mark()
            fun inScope(): Boolean {
                if (!session.current(ticket) || !session.parentCurrent(ticket, previous)) {
                    status = Outcome.STALE
                    return false
                }
                if (!session.withinBudget(start)) {
                    status = Outcome.TIMEOUT
                    return false
                }
                return true
            }
            status = Outcome.NO_MATCH
            if (enabled.isEmpty()) return@read null
            try {
                if (!canRoute()) {
                    status = Outcome.DENIED
                    return@read null
                }
                val query = resolve(ticket.input, previous)
                if (!inScope() || query == null) return@read null
                var chosen: ToolCall<T>? = null
                for (skill in enabled) {
                    val request = skill.plan(query) ?: continue
                    if (chosen != null) {
                        skillId = null
                        status = Outcome.AMBIGUOUS
                        return@read null
                    }
                    chosen = request
                    skillId = skill.id
                }
                val call = chosen ?: return@read null
                val key = call.tool.id
                if (catalog[key] !== call.tool || key !in permissions.getValue(checkNotNull(skillId))) {
                    status = Outcome.DENIED
                    return@read null
                }
                toolId = key
                if (!call.valid()) {
                    status = Outcome.INVALID
                    return@read null
                }
                if (!inScope()) return@read null
                if (!canRead(checkNotNull(skillId), key)) {
                    status = Outcome.DENIED
                    return@read null
                }
                calls++
                val proposal = call.execute(previous)
                if (!inScope()) return@read null
                status = if (proposal == null) Outcome.EMPTY else Outcome.REJECTED
                proposal?.takeIf { accept(it.evidence) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = Outcome.FAILED
                null
            }
        }
        if (accepted != null) status = Outcome.READY
        return SkillResult(accepted, SkillTrace(status, skillId, toolId, calls))
    }
}
