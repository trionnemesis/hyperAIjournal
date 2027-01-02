package tw.daybook.pocket

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.daybook.memory.AgentSkill
import tw.daybook.memory.AdaptiveWorkflow
import tw.daybook.memory.TaskCue
import tw.daybook.memory.UserLookup
import tw.daybook.memory.WorkflowTask
import tw.daybook.memory.ReminderWindow
import tw.daybook.memory.RecallPath
import tw.daybook.memory.RoutingContext
import tw.daybook.memory.MemorySession
import tw.daybook.memory.ReadTool
import tw.daybook.memory.SkillResult
import tw.daybook.memory.ToolRegistry
import tw.daybook.memory.Turn
import tw.daybook.memory.WorkflowEngine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Same visibility rule for live suggestions, manual searches and final source checks. */
internal fun Cards.liveShelf(shelf:MemoryShelf,day:LocalDate):MemoryShelf {
    val protected=rows.filter { it.privacy!=Privacy.NORMAL || it.expired(day) }.mapNotNull { it.source }.toSet()
    return shelf.copy(notes=shelf.notes.filterNot { it.id in hidden || it.id in protected })
}

internal data class LiveSuggestion(
    val topic:String,val at:Long,val depth:Int,
    val card:Confirmed?=null,val diary:RecallTurn?=null,val seen:Set<UUID> = emptySet(),
    val proactive:Boolean=false
) {
    companion object { val limits=tw.daybook.memory.Limits() }
    init { require((card!=null) != (diary!=null));require(!proactive || card!=null && depth==0) }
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

/** The local selection controls automatic tools only. Unknown future skills start disabled. */
internal enum class LiveSkill(val id:String,val tool:String,val title:String) {
    CARDS("card.recall","card.search","一般記憶卡"),
    SUMMARY("diary.recall","diary.summary","日記摘要"),
    PLAN("diary.next","diary.plan","日記下一步");

    companion object {
        val defaults get()=setOf(CARDS,SUMMARY,PLAN)
        fun fromIds(saved:Set<String>?):Set<LiveSkill> =
            if(saved==null)defaults else entries.filterTo(mutableSetOf()){it.id in saved}
        fun notice(selected:Set<LiveSkill>):String {
            if(selected.isEmpty())return "本通不會自動搜尋記憶。"
            val choices=entries.filter{it in selected}.joinToString("、"){it.title}
            return "本通只會自動搜尋${choices}，可隨時關閉。"
        }
        fun allowCardSuggestions(selected:Set<LiveSkill>,enabled:Boolean)=enabled && CARDS in selected
    }
}

/** Planning gets a query, never a file handle, model or consent capability. */
private sealed interface Lookup
private class CardQuery(val topic:String,val follow:Boolean,val proactive:Boolean=false):Lookup
private class DiaryQuery(val spec:RecallQuery):Lookup

internal class LiveMemoryAgent(
    private val read:()->Cards,private val notes:suspend ()->MemoryShelf,private val open:()->SentenceEncoder
) {
    /** Session state always stays on the caller's dispatcher. Recognition and reads run on IO. */
    suspend fun dispatch(
        session:MemorySession<LiveSuggestion>,ticket:Turn<LiveSuggestion>,day:LocalDate,now:Long,
        selected:Set<LiveSkill> = LiveSkill.defaults,onLookup:()->Unit={}
    ):SkillResult<LiveSuggestion> {
        return registry(day,now,selected,onLookup).dispatch(session,ticket){input,last->
            withContext(Dispatchers.IO){resolve(input.words,last,day,now)}
        }
    }

    suspend fun dispatch(
        flow:WorkflowEngine<LiveSuggestion>,ticket:Turn<LiveSuggestion>,day:LocalDate,now:Long,
        selected:Set<LiveSkill> = LiveSkill.defaults,routing:RoutingContext=RoutingContext(),
        memo:IntentReferences=IntentReferences(),onRoute:(RecallPath)->Unit={},
        onTask:(WorkflowTask)->Unit={},manual:UserLookup<LiveSuggestion>?=null,
        reminders:ReminderWindow?=null,onReminder:()->Unit={},onLookup:()->Unit={}
    ):SkillResult<LiveSuggestion> {
        return flow.dispatch(registry(day,now,selected,onLookup,routing.semantic),ticket) route@{input,last->
            if(manual!=null){
                val skill=SpokenIntent.localOption(input.words)
                if(manual.turn!==ticket || last!=null || skill==null || skill !in selected)return@route null
                val local=SpokenIntent.inspect(input.words,null).input.request ?: return@route null
                val selectedPlan=plan(local,null,day,onTask=onTask)
                val correct=when(selectedPlan){
                    is CardQuery->skill==LiveSkill.CARDS
                    is DiaryQuery->skill==if(selectedPlan.spec.planOnly)LiveSkill.PLAN else LiveSkill.SUMMARY
                    null->false
                }
                return@route selectedPlan.takeIf {correct}
            }
            val previous=last?.takeIf { !it.proactive && it.fresh(now) && it.depth<LiveSuggestion.limits.maxFollowUps }
            val frame=SpokenIntent.inspect(input.words,previous)
            val choice=withContext(Dispatchers.IO){SpokenIntent.route(frame,routing,memo,open)}
            if(!flow.current(ticket))return@route null
            val topic=frame.topic
            if(topic!=null && choice.path==RecallPath.SKIP &&
                reminders?.tryStart(topic,routing.semantic && LiveSkill.CARDS in selected,flow.waiting)==true){
                onReminder()
                onTask(WorkflowTask.FACT)
                return@route CardQuery(topic,false,proactive=true)
            }
            onRoute(choice.path)
            plan(choice.request,previous,day,choice.suggestion,onTask)
        }
    }

    private fun registry(day:LocalDate,now:Long,selected:Set<LiveSkill>,onLookup:()->Unit,semantic:Boolean=true):ToolRegistry<Lookup,LiveSuggestion>{
        val cards=ReadTool<CardQuery,LiveSuggestion>(LiveSkill.CARDS.tool,
            {it.topic.isNotBlank() && it.topic.length<=160}){ query,last->
            onLookup()
            withContext(Dispatchers.IO){
                currentCoroutineContext().ensureActive()
                card(query,last,day,now)?.proposal()
            }
        }
        fun diaryTool(kind:LiveSkill)=ReadTool<RecallQuery,LiveSuggestion>(kind.tool,{spec->
            spec.error==null && spec.through<=day && spec.planOnly==(kind==LiveSkill.PLAN) &&
                (spec.from==null || spec.from<=spec.through)
        }){spec,last->
            onLookup()
            withContext(Dispatchers.IO){
                currentCoroutineContext().ensureActive()
                diary(spec,last,day,now,semantic)?.proposal()
            }
        }
        val summary=diaryTool(LiveSkill.SUMMARY)
        val plan=diaryTool(LiveSkill.PLAN)
        val skills=listOf(
            AgentSkill<Lookup,LiveSuggestion>(LiveSkill.CARDS.id){q->
                if(q is CardQuery)cards.request(q) else null
            },
            AgentSkill<Lookup,LiveSuggestion>(LiveSkill.SUMMARY.id){q->
                if(q is DiaryQuery && !q.spec.planOnly)summary.request(q.spec) else null
            },
            AgentSkill<Lookup,LiveSuggestion>(LiveSkill.PLAN.id){q->
                if(q is DiaryQuery && q.spec.planOnly)plan.request(q.spec) else null
            }
        )
        return ToolRegistry(listOf(cards,summary,plan),skills,selected.associate{it.id to setOf(it.tool)})
    }

    private suspend fun resolve(input:String,last:LiveSuggestion?,day:LocalDate,now:Long):Lookup? {
        val previous=last?.takeIf { !it.proactive && it.fresh(now) && it.depth<LiveSuggestion.limits.maxFollowUps }
        val request=LiveIntent.decide(input,previous,open) ?: return null
        return plan(request,previous,day)
    }
    private fun plan(request:LiveIntent.Request?,previous:LiveSuggestion?,day:LocalDate,
                     suggestion:TaskCue=TaskCue.BLOCKED,onTask:(WorkflowTask)->Unit={}):Lookup? {
        val parent=when{
            previous?.card!=null->WorkflowTask.FACT
            previous?.diary?.query?.planOnly==true->WorkflowTask.PLAN
            previous?.diary!=null->WorkflowTask.SUMMARY
            else->null
        }
        val spec=request?.takeIf { it.journal }?.let {
            RecallAgent.plan(it.words,day,if(it.follow)previous?.diary else null)
        }
        val cue=when{
            request==null->suggestion
            spec!=null && (spec.error!=null || request.follow!=spec.follow)->TaskCue.BLOCKED
            request.follow && request.words=="還有嗎"->TaskCue.MORE
            spec==null->TaskCue.FACT
            spec.follow->if(spec.planOnly)TaskCue.PRIOR_PLAN else TaskCue.PRIOR_SUMMARY
            spec.planOnly->TaskCue.PLAN
            else->TaskCue.SUMMARY
        }
        val next=AdaptiveWorkflow.select(cue,parent)
        onTask(next.task)
        if(request==null || request.follow!=next.linked)return null
        return when(next.task) {
            WorkflowTask.FACT->if(request.journal)null else
                CardQuery(if(next.linked)previous?.topic ?: return null else request.words,next.linked)
            WorkflowTask.SUMMARY,WorkflowTask.PLAN->spec?.takeIf {
                it.planOnly==(next.task==WorkflowTask.PLAN)
            }?.let(::DiaryQuery)
            else->null
        }
    }

    private fun card(query:CardQuery,last:LiveSuggestion?,day:LocalDate,now:Long):LiveSuggestion? {
        val anchor=last?.takeIf {query.follow}
        val cards=read()
        if(query.follow && anchor?.valid(cards,null,day)!=true)return null
        val seen=anchor?.seen.orEmpty()
        val candidate=CardRanking.rank(cards.rows.filterNot {it.id in seen},query.topic,day,query.proactive)
            .firstOrNull() ?: return null
        return LiveSuggestion(query.topic,now,anchor?.let{it.depth+1} ?: 0,card=candidate,seen=seen+candidate.id,proactive=query.proactive)
    }

    private suspend fun diary(spec:RecallQuery,last:LiveSuggestion?,day:LocalDate,now:Long,semantic:Boolean):LiveSuggestion? {
        val anchor=last?.takeIf {spec.follow}
        val data=notes()
        currentCoroutineContext().ensureActive()
        val cards=read()
        if(spec.follow && (anchor?.diary==null || !anchor.valid(cards,data,day)))return null
        val shelf=cards.liveShelf(data,day)
        val turn=HybridIndex(shelf.notes,VectorMemo(),open).use { index->
            val result=index.search(spec.topic,spec.from,spec.through,semantic=semantic,limit=3,promptPrefix=true,
                scope=if(spec.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                exclude=spec.exclude,restrict=spec.restrict,semanticBudget=12)
            val hit=eligiblePassages(spec,result).firstOrNull() ?: return null
            LiveRecall.turn(spec,listOf(hit)) ?: return null
        }
        // A plan-only follow-up narrows the source, but preserves the earlier topic.
        val topic=anchor?.topic ?: spec.topic
        return LiveSuggestion(topic,now,anchor?.let{it.depth+1} ?: 0,diary=turn.copy(query=spec.copy(topic=topic)))
    }
}

/** The evaluation harness ranks the exact candidates eligible for a live preview. */
internal fun eligiblePassages(spec:RecallQuery,result:Retrieval):List<RecallHit> {
    val keywords=NoteSearch.anchors(spec.topic)-setOf("哪些","什麼","幾次","怎麼","如何","哪裡","喜歡")
    return result.hits.filter {
        val aligned=keywords.any { word->word in NoteSearch.normalize(it.passage) }
        spec.permits(it) && (spec.topic.isBlank() || it.lexical || (it.similarity ?: 0f)>=(if(aligned).48f else .70f))
    }
}
