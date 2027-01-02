package tw.daybook.pocket

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Same visibility rule for live suggestions, manual searches and final source checks. */
internal fun Cards.liveShelf(shelf:MemoryShelf,day:LocalDate):MemoryShelf {
    val protected=rows.filter { it.privacy!=Privacy.NORMAL || it.expired(day) }.mapNotNull { it.source }.toSet()
    return shelf.copy(notes=shelf.notes.filterNot { it.id in hidden || it.id in protected })
}

internal data class LiveSuggestion(
    val topic:String,val at:Long,val depth:Int,
    val card:Confirmed?=null,val diary:RecallTurn?=null,val seen:Set<UUID> = emptySet()
) {
    companion object { val limits=tw.daybook.memory.Limits() }
    init { require((card!=null) != (diary!=null)) }
    val text:String get()=card?.body ?: diary!!.answers.single().hit.let { hit->
        (hit.note.day.toString()+"  "+hit.passage.replace(Regex("""\s+""")," ")).take(120).trimEnd { it.isHighSurrogate() }
    }
    fun fresh(now:Long)=now-at in 0 until limits.ttlMs
    fun valid(cards:Cards,shelf:MemoryShelf?,day:LocalDate):Boolean {
        if(card!=null)return card.privacy==Privacy.NORMAL && card.shareable(day) && card in cards.rows
        val turn=diary ?: return false
        val hit=turn.answers.single().hit
        return shelf!=null && hit.note.day<=day && turn.query.permits(hit) && turn.matches(cards.liveShelf(shelf,day))
    }
}

/** Single-pass read-only tool loop. No network, writer, audio or consent capability. */
internal class LiveMemoryAgent(
    private val read:()->Cards,private val notes:suspend ()->MemoryShelf,private val open:()->SentenceEncoder
) {
    suspend fun find(input:String,day:LocalDate,now:Long,last:LiveSuggestion?,
                     onLookup:suspend ()->Unit={}):LiveSuggestion? {
        val previous=last?.takeIf { it.fresh(now) && it.depth<LiveSuggestion.limits.maxFollowUps }
        val request=LiveIntent.decide(input,previous,open) ?: return null
        val anchor=previous?.takeIf { request.follow }
        val depth=anchor?.let { it.depth+1 } ?: 0
        currentCoroutineContext().ensureActive()
        val result=if(!request.journal){
            onLookup()
            val cards=read()
            if(anchor!=null && !anchor.valid(cards,null,day))return null
            val seen=anchor?.seen.orEmpty()
            val topic=anchor?.topic ?: request.words
            val candidate=Adaptive.recommend(cards.rows.filterNot {it.id in seen},topic,day).firstOrNull() ?: return null
            LiveSuggestion(topic,now,depth,card=candidate,seen=seen+candidate.id)
        }else{
            val query=RecallAgent.plan(request.words,day,anchor?.diary)
            if(query.error!=null || request.follow!=query.follow)return null
            onLookup()
            val data=notes()
            val cards=read()
            if(anchor!=null && !anchor.valid(cards,data,day))return null
            val shelf=cards.liveShelf(data,day)
            val spec=LiveRecall.plan(request.words,day,anchor?.diary,shelf)
            if(spec.error!=null)return null
            val turn=HybridIndex(shelf.notes,VectorMemo(),open).use { index->
                val result=index.search(spec.topic,spec.from,spec.through,limit=3,promptPrefix=true,
                    scope=if(spec.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                    exclude=spec.exclude,restrict=spec.restrict,semanticBudget=12)
                val keywords=NoteSearch.anchors(spec.topic)-setOf("哪些","什麼","幾次","怎麼","如何","哪裡","喜歡")
                val hit=result.hits.firstOrNull {
                    val aligned=keywords.any { word->word in NoteSearch.normalize(it.passage) }
                    spec.permits(it) && (spec.topic.isBlank() || it.lexical || (it.similarity ?: 0f)>=(if(aligned).48f else .70f))
                } ?: return null
                LiveRecall.turn(spec,listOf(hit)) ?: return null
            }
            // A plan-only follow-up narrows the source, but must not erase the topic on later turns.
            val topic=anchor?.topic ?: spec.topic
            LiveSuggestion(topic,now,depth,diary=turn.copy(query=spec.copy(topic=topic)))
        }
        currentCoroutineContext().ensureActive()
        return result.takeIf { Confirmed.valid(it.text) }
    }
}
