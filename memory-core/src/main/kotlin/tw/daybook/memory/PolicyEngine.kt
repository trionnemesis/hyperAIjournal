package tw.daybook.memory

import java.time.LocalDate

/** A second, immutable ceiling on registry grants. Empty policy grants no rights. */
class PolicyEngine(
    grants: Map<String, Set<String>> = emptyMap(),
    val maxReads: Int = 0,
    val maxDeliveries: Int = 0,
    val manual: Boolean = false,
    val privateSelection: Boolean = false,
    inlineTools: Set<String> = emptySet(),
    val maxChars: Int = 120
) {
    private val allowed = grants.mapValues { (_, tools) -> tools.toSet() }
    private val inline = inlineTools.toSet()

    init {
        require(maxReads >= 0 && maxDeliveries >= 0 && maxChars in 1..120)
        require(!privateSelection || manual)
        require(allowed.all { (name, tools) ->
            toolIdentifier.matches(name) && tools.all { toolIdentifier.matches(it) }
        })
        require(inline.all { tool -> allowed.values.any { tool in it } })
    }

    internal fun grants(skill: String, tool: String) = tool in allowed[skill].orEmpty()

    internal fun readStop(skill: String, tool: String, reads: Int): StopReason? = when {
        !grants(skill, tool) -> StopReason.PERMISSION
        reads >= maxReads -> StopReason.READ_LIMIT
        else -> null
    }

    internal fun candidateStop(source: Evidence, selected: Boolean, day: LocalDate): StopReason? = when {
        source.access == Access.LOCAL -> StopReason.PROTECTED
        source.access == Access.MANUAL && (!selected || !privateSelection) -> StopReason.PROTECTED
        source.until != null && source.until <= day -> StopReason.EXPIRED
        source.text.length > maxChars || !Evidence.validText(source.text) -> StopReason.INVALID
        else -> null
    }

    internal fun previewStop(
        source: Evidence, mode: Mode, selected: Boolean, tool: String?, direct: Boolean,
        issued: Int, day: LocalDate
    ): StopReason? = when {
        issued >= maxDeliveries -> StopReason.SHARE_LIMIT
        mode == Mode.PAUSED && !manual -> StopReason.PERMISSION
        direct && (mode != Mode.LIVE || tool !in inline || source.access != Access.GENERAL) ->
            StopReason.PERMISSION
        else -> candidateStop(source, selected && mode == Mode.PAUSED, day)
    }
}
