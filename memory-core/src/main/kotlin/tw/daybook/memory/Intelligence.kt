package tw.daybook.memory

/** Hosts establish speaker and safety first. Cues cannot turn a veto into a read. */
enum class MemoryCue { NONE, PERSONAL, SELF_RECALL }

object SemanticRouter {
    /**
     * SELF_RECALL requires both a memory gap and the speaker's own habit, preference
     * or past record. The extra evidence can resolve near ties, not missing scores.
     * A host without validated cues should pass NONE.
     */
    suspend fun route(signal:IntentSignal, context:RoutingContext, cue:MemoryCue,
                      classify:suspend ()->IntentScore?):RecallPath {
        var recovered=false
        val prior=MemoryRecovery.route(signal,context,cue!=MemoryCue.NONE) {
            classify()?.also { score ->
                recovered=cue==MemoryCue.SELF_RECALL && score.yes>=.57f && score.no-score.yes<=.05f
            }
        }
        return if(recovered) RecallPath.SEMANTIC else prior
    }
}

/**
 * Optional, call-local attention budget on the host's serial dispatcher. Store only two
 * in-memory topic fingerprints. A collision suppresses a reminder, never permits one.
 * This does not grant tool access or delivery. Every lookup still goes through policy.
 */
class ReminderWindow(private val clock:()->Long) {
    private val seen=mutableSetOf<Int>()
    private var last:Long?=null
    private var closed=false
    var enabled=false
        private set
    var attempts=0
        private set

    fun enable(value:Boolean) { enabled=value && !closed }

    fun tryStart(topic:String,allowed:Boolean,waiting:Boolean):Boolean {
        if(!enabled || !allowed || waiting || attempts>=2 || topic.isBlank() || topic.length>64)return false
        val now=clock()
        if(now<0 || last?.let { now<it || now-it<30_000 }==true)return false
        if(!seen.add(topic.trim().hashCode()))return false
        attempts++
        last=now
        return true
    }

    fun close() {
        closed=true
        enabled=false
        seen.clear()
        last=null
    }
}
