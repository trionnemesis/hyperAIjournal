package tw.daybook.pocket

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.daybook.memory.AgentSkill
import tw.daybook.memory.LearnedTerm
import tw.daybook.memory.PersonalVocabulary
import tw.daybook.memory.ShadowEvaluation
import tw.daybook.memory.ShadowOutcome
import tw.daybook.memory.TermState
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

/** What one read noticed about the user's words. In memory for this turn only, never logged. */
internal class WordTrace {
    @Volatile var applied:LearnedTerm?=null
    @Volatile var option:SoundPair?=null
    @Volatile var shadow:ShadowOutcome?=null
}

/** Planning gets a query, never a file handle, model or consent capability. */
private sealed interface Lookup
private class CardQuery(val topic:String,val follow:Boolean,val proactive:Boolean=false,
                        val names:List<String> = emptyList()):Lookup
private class DiaryQuery(val spec:RecallQuery):Lookup

internal class LiveMemoryAgent(
    private val read:()->Cards,private val notes:suspend ()->MemoryShelf,
    private val words:()->PersonalVocabulary={PersonalVocabulary.EMPTY},private val sounds:()->Sounds?={null},
    private val open:()->SentenceEncoder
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
        reminders:ReminderWindow?=null,onReminder:()->Unit={},
        corrected:UserLookup<LiveSuggestion>?=null,meant:String?=null,
        trace:WordTrace?=null,onLookup:()->Unit={}
    ):SkillResult<LiveSuggestion> {
        return flow.dispatch(registry(day,now,selected,onLookup,routing.semantic,trace.takeIf {corrected==null}),ticket) route@{input,last->
            if(corrected!=null){
                // The tap states which word was said. It does not widen the source, policy or intent.
                if(corrected.turn!==ticket || last!=null)return@route null
                val request=SpokenIntent.inspect(input.words,null).input.request ?: return@route null
                return@route plan(request,null,day,onTask=onTask,names=listOfNotNull(meant))
            }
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

    private fun registry(day:LocalDate,now:Long,selected:Set<LiveSkill>,onLookup:()->Unit,semantic:Boolean=true,trace:WordTrace?=null):ToolRegistry<Lookup,LiveSuggestion>{
        val cards=ReadTool<CardQuery,LiveSuggestion>(LiveSkill.CARDS.tool,
            {it.topic.isNotBlank() && it.topic.length<=160}){ query,last->
            onLookup()
            withContext(Dispatchers.IO){
                currentCoroutineContext().ensureActive()
                card(query,last,day,now,trace)?.proposal()
            }
        }
        fun diaryTool(kind:LiveSkill)=ReadTool<RecallQuery,LiveSuggestion>(kind.tool,{spec->
            spec.error==null && spec.through<=day && spec.planOnly==(kind==LiveSkill.PLAN) &&
                (spec.from==null || spec.from<=spec.through)
        }){spec,last->
            onLookup()
            withContext(Dispatchers.IO){
                currentCoroutineContext().ensureActive()
                diary(spec,last,day,now,semantic,trace)?.proposal()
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
                     suggestion:TaskCue=TaskCue.BLOCKED,onTask:(WorkflowTask)->Unit={},
                     names:List<String> = emptyList()):Lookup? {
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
                CardQuery(if(next.linked)previous?.topic ?: return null else request.words,next.linked,names=names)
            WorkflowTask.SUMMARY,WorkflowTask.PLAN->spec?.takeIf {
                it.planOnly==(next.task==WorkflowTask.PLAN)
            }?.let(::DiaryQuery)
            else->null
        }
    }

    /** Use, compare or ask about personal words without another read of the source. */
    private suspend fun <T:Any> personal(topic:String,sources:List<String>,trace:WordTrace?,
                                            rank:suspend (String,List<String>)->T?,find:suspend (String,List<String>)->T?):Pair<String,T?> {
        if(trace==null)return topic to find(topic,emptyList())
        val vocabulary=words()
        val own=vocabulary.terms.filter {it.state==TermState.ACTIVE}.map {it.meant}
        val seen=HashMap<String,Boolean>()
        fun attested(word:String)=seen.getOrPut(word){sources.any {word in it}}
        val plain=Sounds.plain(topic)
        val active=vocabulary.rewrite(plain,TermState.ACTIVE,::attested)
        val used=active?.text ?: topic
        val result=find(used,own)
        if(result!=null)trace.applied=active?.terms?.first()
        vocabulary.rewrite(Sounds.plain(used),TermState.TRIAL,::attested)?.let { trial->
            val candidate=rank(trial.text,own+trial.terms.map {it.meant})
            trace.shadow=ShadowEvaluation.compare(rank(used,own),candidate)
            if(result==null && candidate!=null)trace.option=trial.terms.singleOrNull()?.let {SoundPair(it.heard,it.meant)}
        }
        if(result==null && trace.option==null)trace.option=sounds()?.suggest(used,sources){ pair->
            vocabulary.find(pair.heard).let {it==null || it.meant!=pair.meant || it.state!=TermState.PAUSED} &&
                rank(Sounds.plain(used).replace(pair.heard,pair.meant),own+pair.meant)!=null
        }
        return used to result
    }

    private suspend fun card(query:CardQuery,last:LiveSuggestion?,day:LocalDate,now:Long,trace:WordTrace?=null):LiveSuggestion? {
        val anchor=last?.takeIf {query.follow}
        val cards=read()
        if(query.follow && anchor?.valid(cards,null,day)!=true)return null
        val seen=anchor?.seen.orEmpty()
        val rows=cards.rows.filterNot {it.id in seen}
        fun first(topic:String,names:List<String> = query.names)=
            CardRanking.rank(rows,topic,day,query.proactive,names).firstOrNull()
        // A follow-up keeps its resolved topic. A reminder stays literal and never asks about words.
        val (topic,candidate)=if(query.follow || query.proactive)query.topic to first(query.topic) else {
            val sources=rows.filter {it.privacy==Privacy.NORMAL && it.shareable(day)}.map {Sounds.plain(it.body)}
            personal(query.topic,sources,trace,
                {text,names->first(text,names)},{text,names->first(text,names+query.names)})
        }
        if(candidate==null)return null
        return LiveSuggestion(topic,now,anchor?.let{it.depth+1} ?: 0,card=candidate,seen=seen+candidate.id,proactive=query.proactive)
    }

    private suspend fun diary(asked:RecallQuery,last:LiveSuggestion?,day:LocalDate,now:Long,semantic:Boolean,trace:WordTrace?=null):LiveSuggestion? {
        var spec=asked
        val anchor=last?.takeIf {spec.follow}
        val data=notes()
        currentCoroutineContext().ensureActive()
        val cards=read()
        if(spec.follow && (anchor?.diary==null || !anchor.valid(cards,data,day)))return null
        val shelf=cards.liveShelf(data,day)
        val turn=HybridIndex(shelf.notes,VectorMemo(),open).use { index->
            suspend fun search(query:RecallQuery,model:Boolean):RecallHit? {
                val result=index.search(query.topic,query.from,query.through,semantic=model,limit=3,promptPrefix=true,
                    scope=if(query.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                    exclude=query.exclude,restrict=query.restrict,semanticBudget=12)
                return eligiblePassages(query,result).firstOrNull()
            }
            var hit:RecallHit?=null
            if(trace!=null && !asked.follow && asked.topic.isNotBlank()){
                val sources=shelf.notes.filter {it.day<=asked.through && (asked.from==null || it.day>=asked.from)}
                    .map {Sounds.plain(if(asked.planOnly)it.plan else it.summary)}
                // Comparison is literal only. The one semantic query is spent on the actual answer.
                val (topic,_)=personal(asked.topic,sources,trace,
                    {text,_->search(asked.copy(topic=text),false)},
                    {text,_->search(asked.copy(topic=text),semantic).also {hit=it}})
                spec=asked.copy(topic=topic)
            }else hit=search(asked,semantic)
            LiveRecall.turn(spec,listOf(hit ?: return null)) ?: return null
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
