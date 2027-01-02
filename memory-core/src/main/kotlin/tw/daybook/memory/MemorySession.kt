package tw.daybook.memory

import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

enum class Mode { LIVE, PAUSED }
enum class Access { GENERAL, MANUAL, LOCAL }
enum class Speaker { USER, ASSISTANT }

data class SessionScope(val workspace:String,val mode:Mode) {
    init { require(workspace.isNotBlank()) }
    override fun toString()="SessionScope($mode)"
}
/** through is the timestamp of the last fragment. A late prefix can revise the same utterance. */
data class Utterance(val start:Long,val words:String,val speaker:Speaker=Speaker.USER,val through:Long=start) {
    override fun toString()="Utterance($speaker)"
}
data class Limits(val ttlMs:Long=90_000L,val maxFollowUps:Int=4,val workMs:Long=4_500L) {
    init { require(ttlMs>0 && maxFollowUps>=0 && workMs in 1..ttlMs) }
}
data class Stats(val issued:Int=0,val received:Int=0,val unconfirmed:Int=0) {
    val waiting get()=issued>received+unconfirmed
}

/** Revision must identify an immutable source AND its version; never rely just on display text. */
class Evidence(val revision:Any,val text:String,val access:Access,val until:LocalDate?=null) {
    internal fun matches(other:Evidence)=revision==other.revision && text==other.text &&
        access==other.access && until==other.until
    internal fun allowed(selected:Boolean,day:LocalDate)=access!=Access.LOCAL &&
        (selected || access==Access.GENERAL) && (until==null || day<until) && validText(text)
    companion object {
        fun validText(value:String)=validLine(value,120)
        internal fun validLine(value:String,maxLength:Int)=value.length in 1..maxLength && value.isNotBlank() &&
            value.codePoints().noneMatch {
                Character.isISOControl(it) || Character.getType(it)==Character.FORMAT.toInt() ||
                    it in 0xD800..0xDFFF || it==0x2028 || it==0x2029
            }
    }
}

class Proposal<T:Any> private constructor(
    val context:T,val evidence:Evidence,val follow:Boolean,internal val reminder:Boolean
) {
    constructor(context:T,evidence:Evidence,follow:Boolean=false):this(context,evidence,follow,false)
    companion object {
        /** A hidden offer requires an explicit preview and can never seed a later query. */
        fun <T:Any> reminder(context:T,evidence:Evidence)=Proposal(context,evidence,false,true)
    }
}
internal class Anchor<T:Any>(val proposal:Proposal<T>,val at:Long,val depth:Int)
class Turn<T:Any> internal constructor(val input:Utterance,internal val scope:SessionScope,
    internal val parent:Anchor<T>?) {
    val previous:T? get()=parent?.proposal?.context
    internal var started=false
}
class Preview internal constructor(internal val source:Evidence,internal val scope:SessionScope,
    internal val at:Long,internal val selected:Boolean) {
    val text get()=source.text
}
class Delivery internal constructor(val id:Long,val mode:Mode,val text:String)

/**
 * One instance per conversation, confined to one dispatcher. A suspended read may be
 * interrupted by a new turn or lifecycle event. Recheck identity on both sides of every await.
 * The host provides trusted reads and a real user gesture. The core never sends or saves.
 */
class MemorySession<T:Any>(
    private val clock:()->Long,
    private val today:()->LocalDate,
    private val activeScope:()->SessionScope?,
    val limits:Limits=Limits()
) {
    companion object {
        // Process-local correlation only. Neither a credential nor a provider event identifier.
        private val sequence=AtomicLong()
    }
    private var closed=false
    private var turn:Turn<T>?=null
    private var anchor:Anchor<T>?=null
    private var consumed=false
    private var preview:Preview?=null
    private var verifying:Preview?=null
    private var pending:Long?=null
    var stats=Stats()
        private set
    val waiting get()=pending!=null
    val hasTurn get()=turn!=null
    private fun scope()=if(closed)null else activeScope()
    private fun fresh(at:Long,limit:Long=limits.ttlMs):Boolean {
        val now=clock()
        return at>=0 && now>=at && now-at<limit
    }
    internal val requiresTap get()=anchor?.proposal?.reminder==true
    private fun parentAllowed(a:Anchor<T>)=!a.proposal.reminder && fresh(a.at) && a.depth<limits.maxFollowUps &&
        a.proposal.evidence.allowed(false,today())

    fun begin(input:Utterance):Turn<T>? {
        if(input.speaker!=Speaker.USER)return null
        val scope=scope()
        if(scope==null || scope.mode!=Mode.LIVE){ clear();return null }
        val prior=turn?.takeIf { it.scope==scope }
        if(prior!=null && (input.through<prior.input.through ||
            (prior.input.start==input.start && prior.input.words==input.words)))return null
        val previous=when {
            prior==null -> null
            prior.input.start==input.start || prior.input.through==input.through -> prior.parent
            else -> anchor
        }?.takeIf(::parentAllowed)
        clear()
        if(input.start<0 || input.through<input.start || !Evidence.validLine(input.words,160))return null
        return Turn(input,scope,previous).also {turn=it}
    }

    fun current(ticket:Turn<T>)=turn===ticket && ticket.scope==scope()
    internal fun mark()=clock()
    internal fun withinBudget(start:Long)=fresh(start,limits.workMs)
    internal fun parentCurrent(ticket:Turn<T>,previous:T?)=previous==null ||
        ticket.parent?.let { it.proposal.context===previous && parentAllowed(it) }==true

    /** A ticket can start one read. The previous context belongs to actual accepted evidence. */
    suspend fun retrieve(ticket:Turn<T>,read:suspend (T?)->Proposal<T>?):T? {
        if(!current(ticket) || ticket.started)return null
        ticket.started=true
        val at=clock()
        val parent=ticket.parent?.takeIf(::parentAllowed)
        val found=read(parent?.proposal?.context) ?: return null
        if(!current(ticket) || !fresh(at,limits.workMs) || !found.evidence.allowed(false,today()))return null
        val depth=if(found.follow){
            if(parent==null || !parentAllowed(parent))return null
            parent.depth+1
        }else 0
        anchor=Anchor(found,at,depth)
        return found.context
    }

    fun preview(ticket:Turn<T>):Preview? {
        if(!current(ticket) || consumed)return null
        val found=anchor ?: return null
        if(!fresh(found.at))return null
        return open(found.proposal.evidence,ticket.scope,found.at,false)
    }
    /** Only an explicit manual selection in paused review can include MANUAL evidence. */
    fun manual(item:Evidence,selected:Boolean=false):Preview? {
        val scope=scope()?.takeIf {it.mode==Mode.PAUSED} ?: return null
        return open(item,scope,clock(),selected)
    }
    private fun open(item:Evidence,scope:SessionScope,at:Long,selected:Boolean):Preview? {
        if(waiting || verifying!=null || !item.allowed(selected,today()))return null
        return Preview(item,scope,at,selected).also {preview=it}
    }
    fun cancel(item:Preview){
        if(preview===item){
            if(item.scope.mode==Mode.LIVE && requiresTap)consumed=true
            preview=null
        }
        if(verifying===item)verifying=null
    }
    private fun allowed(item:Preview)=!waiting && item.scope==scope() && fresh(item.at) &&
        item.source.allowed(item.selected,today())

    /**
     * Invoke from the explicit confirmation handler. Consume before re-reading. Failure,
     * cancellation or a stale result never yields a second attempt or automatic retry.
     */
    suspend fun authorize(item:Preview,recheck:suspend ()->Evidence?):Delivery? {
        if(item!==preview)return null
        preview=null
        if(item.scope.mode==Mode.LIVE)consumed=true
        if(!allowed(item))return null
        verifying=item
        try {
            val at=clock()
            val freshSource=recheck() ?: return null
            if(verifying!==item || !fresh(at,limits.workMs) || !allowed(item) ||
                !item.source.matches(freshSource))return null
            val id=sequence.incrementAndGet()
            pending=id
            stats=stats.copy(issued=stats.issued+1)
            return Delivery(id,item.scope.mode,item.text)
        } finally {
            if(verifying===item)verifying=null
        }
    }

    fun receipt(id:Long,received:Boolean):Boolean {
        if(pending!=id)return false
        pending=null
        stats=if(received)stats.copy(received=stats.received+1)
            else stats.copy(unconfirmed=stats.unconfirmed+1)
        return true
    }
    /** Cancel work and revoke unspent grants; a sent item still needs a receipt. */
    fun clear(){
        turn=null
        anchor=null
        consumed=false
        preview=null
        verifying=null
    }
    fun close(){
        closed=true
        clear()
        pending?.let { receipt(it,false) }
    }
}
