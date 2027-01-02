package tw.daybook.memory

/** Domain adapters supply a bounded cue, never data, effects or credentials. */
enum class TaskCue { BLOCKED, LISTEN, DRAFT, UNCLEAR, FACT, SUMMARY, PLAN, MORE, PRIOR_SUMMARY, PRIOR_PLAN }
enum class WorkflowTask(val reads: Boolean = false) {
    STOP, LISTEN, DRAFT, CLARIFY, FACT(true), SUMMARY(true), PLAN(true)
}

class TaskChoice internal constructor(val task: WorkflowTask, val linked: Boolean = false)

/**
 * Select one action for the new turn. Only pass a previous task if the workflow
 * supplied a fresh parent. Revalidate the underlying evidence inside the tool.
 * DRAFT is a local suggestion, never permission to finish a call or write a file.
 */
object AdaptiveWorkflow {
    fun select(cue: TaskCue, previous: WorkflowTask? = null): TaskChoice {
        val fromNote = previous == WorkflowTask.SUMMARY || previous == WorkflowTask.PLAN
        fun stop() = TaskChoice(WorkflowTask.STOP)
        return when (cue) {
            TaskCue.BLOCKED -> stop()
            TaskCue.LISTEN -> TaskChoice(WorkflowTask.LISTEN)
            TaskCue.DRAFT -> TaskChoice(WorkflowTask.DRAFT)
            TaskCue.UNCLEAR -> TaskChoice(WorkflowTask.CLARIFY)
            TaskCue.FACT -> TaskChoice(WorkflowTask.FACT)
            TaskCue.SUMMARY -> TaskChoice(WorkflowTask.SUMMARY)
            TaskCue.PLAN -> TaskChoice(WorkflowTask.PLAN)
            TaskCue.MORE -> if (previous?.reads == true) TaskChoice(previous, true) else stop()
            TaskCue.PRIOR_SUMMARY -> if (fromNote) TaskChoice(WorkflowTask.SUMMARY, true) else stop()
            TaskCue.PRIOR_PLAN -> if (fromNote) TaskChoice(WorkflowTask.PLAN, true) else stop()
        }
    }
}

/** Only for eligible, indirect queries. Never use this method to bypass a veto. */
object MemoryRecovery {
    fun accepts(score: IntentScore?, personalCue: Boolean): Boolean =
        score != null && (IntentThreshold.BASELINE.accepts(score) ||
            (personalCue && score.yes >= .60f && score.yes - score.no >= .03f))

    /** Wrap the original router. At most one classifier call, no score retention. */
    suspend fun route(signal: IntentSignal, context: RoutingContext, personalCue: Boolean,
                      classify: suspend () -> IntentScore?): RecallPath {
        var hit = false
        val path = AdaptiveRouter().choose(signal, context) {
            classify().also { hit = accepts(it, personalCue) }
        }
        return if (hit) RecallPath.SEMANTIC else path
    }
}
