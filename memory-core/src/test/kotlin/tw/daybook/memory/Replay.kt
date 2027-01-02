package tw.daybook.memory

import java.io.File
import java.time.LocalDate
import org.junit.Test

/** Both adapters use synthetic inputs. Neither adapter is packaged in the production library. */
private class Note(val day:Int,val preference:String)
private class WorkOrder(val machine:String,val action:String)
private class Fixture<T:Any>(val name:String,val question:String,val source:List<T>,val render:(T)->String)
private val journal=Fixture("journal","我喜歡哪種茶？",listOf(Note(2,"烏龍茶"),Note(1,"綠茶"))){it.preference}
private val handover=Fixture("handover","有哪些保養工作？",listOf(
    WorkOrder("風扇","清潔濾網"),WorkOrder("水泵","檢查指示燈")
)){it.machine+" · "+it.action}

private class Playback<T:Any>(private val fixture:Fixture<T>) {
    private val day=LocalDate.of(2027,1,2)
    private var now=0L
    private var scope=SessionScope("A",Mode.LIVE)
    private fun policy(reads:Int=48,shares:Int=12,direct:Boolean=true,manual:Boolean=true) =
        PolicyEngine(mapOf(fixture.name+".recall" to setOf(fixture.name+".read"))+
            WorkflowTask.entries.filter{it.reads}.associate { key(it) to setOf(key(it)+".read") },reads,shares,
            manual=manual,privateSelection=manual,
            inlineTools=if(direct)setOf(fixture.name+".read") else emptySet())
    private val agent=WorkflowEngine<T>({now},{day},{scope},policy(),historyLimit=8)
    private var handoffs=0
    private var turn:Turn<T>?=null
    private var preview:Preview?=null
    private var version=1
    private var removed=false
    private var item=fixture.source.first()
    private var access=Access.GENERAL
    private var id=0L
    private var old=0L
    private var count=0L
    private var reads=0
    private var checks=0
    private var dispatches=0
    private var denied=0
    private var registeredCalls=0
    private fun evidence()=Evidence(item to version,fixture.render(item),access)

    private var lastPath:RecallPath?=null
    private var probes=0
    private suspend fun select(action:String):Boolean {
        val signal=when(action) {
            "ROUTE_CLEAR"->IntentSignal.EXPLICIT
            "ROUTE_NEXT"->IntentSignal.FOLLOW
            "ROUTE_BLOCK"->IntentSignal.BLOCKED
            "ROUTE_VAGUE","ROUTE_OFFLINE"->IntentSignal.AMBIGUOUS
            else->IntentSignal.INDIRECT
        }
        val ctx=RoutingContext(semantic=action!="ROUTE_POWER",allowDecisionReview=action!="ROUTE_OFFLINE")
        val path=AdaptiveRouter().choose(signal,ctx){
            probes++
            when(action) {
                "ROUTE_STRONG"->IntentScore(.91f,.50f)
                "ROUTE_WEAK"->IntentScore(.55f,.81f)
                "ROUTE_CLOSE"->IntentScore(.82f,.81f)
                "ROUTE_ERROR"->null
                else->error("unexpected classifier")
            }
        }
        lastPath=path
        return path.maySearch
    }

    // The script controls the host fixture, never a string-to-function loader.
    private suspend fun lookup(action:String):String {
        if(action=="REPLACE")agent.clear()
        val current=if(action=="REDISPATCH")checkNotNull(turn) else if(action.startsWith("CORRECT")){
            agent.requestCorrection(checkNotNull(turn),"更正後的問題")?.turn ?: return "blocked"
        }else {
            val user=Utterance(++count,if(action=="MORE")"還有嗎" else fixture.question)
            agent.begin(user) ?: return "blocked"
        }
        turn=current
        access=when(action){"PRIVATE","CORRECT_PRIVATE"->Access.MANUAL;"LOCAL"->Access.LOCAL;else->Access.GENERAL}
        val key=fixture.name+".read"
        val primary=ReadTool<String,T>(key,{it.isNotBlank()}){ _,previous->
            reads++
            if(action=="FAIL")error("synthetic failure")
            if(action=="LATE_ASK")now+=5_000
            if(action=="INTERRUPT")agent.clear()
            if(action=="EMPTY_ASK" || action=="CORRECT_EMPTY")return@ReadTool null
            if(action.startsWith("CORRECT"))check(previous==null)
            val follow=action=="MORE" || action=="ROUTE_NEXT"
            if(follow && previous==null)return@ReadTool null
            item=when{
                follow->fixture.source.first{it!==previous}
                action=="REPLACE"->fixture.source.last()
                else->fixture.source.first()
            }
            Proposal(item,evidence(),follow)
        }
        fun forbidden(name:String)=ReadTool<String,T>(name,{true}){_,_->reads++;error("unexpected call")}
        val other=forbidden("other.read")
        val skill=AgentSkill<String,T>(fixture.name+".recall"){q->
            when(action){
                "MISSING"->forbidden("unregistered.read").request(q)
                "SPOOF"->forbidden(key).request(q)
                "CROSS"->other.request(q)
                "INVALID"->primary.request("")
                "NO_INTENT"->null
                else->primary.request(q)
            }
        }
        val conflict=AgentSkill<String,T>("alternate"){q->
            if(action=="AMBIGUOUS")other.request(q) else null
        }
        val policy=if(action=="DISABLED")emptyMap() else
            mapOf(skill.id to setOf(primary.id),conflict.id to setOf(other.id))
        val registry=ToolRegistry(listOf(primary,other),listOf(skill,conflict),policy)
        val before=reads
        val execution=agent.dispatch(registry,current) resolve@{utterance,previous->
            if(action.startsWith("ROUTE_")){
                if(action=="ROUTE_NEXT" && previous==null)return@resolve null
                if(!select(action))return@resolve null
            }
            if(action=="LATE_ROUTE")now+=5_000
            if(action=="REROUTE")agent.clear()
            utterance.words
        }
        val trace=execution.trace
        dispatches++
        registeredCalls+=trace.calls
        check(trace.calls==reads-before && trace.calls in 0..1)
        if(trace.calls==1)check(trace.tool==primary.id && trace.skill==skill.id)
        if(trace.outcome in setOf(Outcome.AMBIGUOUS,Outcome.DENIED,Outcome.INVALID))denied++
        return when(trace.outcome){
            Outcome.READY->if(execution.value===fixture.source[1])"other" else "match"
            Outcome.REJECTED->"hidden"
            Outcome.EMPTY->"empty"
            Outcome.IGNORED->"ignored"
            Outcome.NO_MATCH->"skip"
            Outcome.AMBIGUOUS->"ambiguous"
            Outcome.INVALID->"invalid"
            Outcome.DENIED->"denied"
            Outcome.FAILED->"failed"
            Outcome.TIMEOUT->if(action=="LATE_ASK")"empty" else "timeout"
            Outcome.STALE->if(action=="INTERRUPT")"empty" else "stale"
        }
    }

    // Resolve a turn against actual, distinct registrations in both fixture domains.
    // The scope, preview, verification, issuer and receipt code are shared with 1.6.
    private val window=ReminderWindow{now}
    private var lastWork:WorkflowTask?=null
    private val jobs=WorkflowTask.entries.filter{it.reads}
    private fun key(task:WorkflowTask)=fixture.name+"."+task.name.lowercase()
    private suspend fun work(action:String):String {
        val hint=action.startsWith("HINT_")
        val current=if(action=="LOCAL_SEARCH"){
            agent.requestLocal(checkNotNull(turn))?.turn ?: return "blocked"
        }else agent.begin(Utterance(++count,fixture.question)) ?: return "blocked"
        turn=current
        val tools=jobs.associateWith { job->
            ReadTool<TaskChoice,T>(key(job)+".read",{it.task==job}){q,previous->
                reads++
                if(q.linked && previous==null)error("no source")
                item=if(q.linked)checkNotNull(previous) else if(job==WorkflowTask.FACT)
                    fixture.source.first() else fixture.source.last()
                if(hint)Proposal.reminder(item,evidence()) else Proposal(item,evidence(),q.linked)
            }
        }
        val skills=jobs.map { job->
            AgentSkill<TaskChoice,T>(key(job)){ if(it.task==job)tools.getValue(job).request(it) else null }
        }
        val registry=ToolRegistry(tools.values.toList(),skills,jobs.associate {key(it) to setOf(tools.getValue(it).id)})
        val before=reads
        var choice:TaskChoice?=null
        val answer=agent.dispatch(registry,current){_,parent->
            val cue=when{
                hint->if(window.tryStart(action,scope.mode==Mode.LIVE,agent.waiting))TaskCue.FACT else TaskCue.BLOCKED
                action=="LOCAL_SEARCH"->TaskCue.FACT
                else->TaskCue.valueOf(action.removePrefix("WORK_"))
            }
            AdaptiveWorkflow.select(cue,lastWork.takeIf {parent!=null}).also{choice=it}.takeIf {it.task.reads}
        }
        val trace=answer.trace
        dispatches++
        registeredCalls+=trace.calls
        check(trace.calls==reads-before && trace.calls in 0..1)
        lastWork=null
        if(trace.outcome==Outcome.DENIED){denied++;return "denied"}
        val picked=checkNotNull(choice)
        if(picked.task.reads){
            check(answer.value===item && trace.outcome==Outcome.READY)
            check(trace.calls==1 && trace.skill==key(picked.task) && trace.tool==key(picked.task)+".read")
            lastWork=picked.task
        }else check(trace.outcome==Outcome.NO_MATCH && trace.calls==0)
        return picked.task.name.lowercase()
    }

    private suspend fun act(action:String):String {
        if(action.startsWith("WORK_") || action.startsWith("HINT_") || action=="LOCAL_SEARCH")return work(action)
        if(action in setOf("ROUTE_CLEAR","ROUTE_NEXT","ROUTE_BLOCK","ROUTE_VAGUE","ROUTE_OFFLINE",
            "ROUTE_POWER","ROUTE_STRONG","ROUTE_WEAK","ROUTE_CLOSE","ROUTE_ERROR"))return lookup(action)
        when(action){
            "OPT_IN","OPT_OUT"->{
                agent.clear()
                window.enable(action=="OPT_IN")
                return if(window.enabled)"on" else "off"
            }
            "COOLDOWN"->{now+=30_000;return "elapsed"}
            "ATTEMPTS"->return window.attempts.toString()
            "PROBES"->return probes.toString()
            "PATH"->return checkNotNull(lastPath).name.lowercase()
            "ASK","MORE","PRIVATE","LOCAL","LATE_ASK","INTERRUPT","REDISPATCH","REPLACE",
            "MISSING","SPOOF","CROSS","INVALID","NO_INTENT","AMBIGUOUS","DISABLED","FAIL",
            "LATE_ROUTE","REROUTE","EMPTY_ASK","CORRECT","CORRECT_EMPTY","CORRECT_PRIVATE"->return lookup(action)
            "OLDER"->return if(agent.begin(Utterance(count-1,"late"))==null)"ignored" else "extra"
            "REPEAT"->return if(agent.begin(checkNotNull(turn).input)==null)"ignored" else "extra"
            "ASSISTANT"->return if(agent.begin(Utterance(22,fixture.question,Speaker.ASSISTANT))==null)"ignored" else "extra"
            "DISABLE"->{agent.replacePolicy(PolicyEngine());return "changed"}
            "RENEW"->{agent.replacePolicy(policy());return "changed"}
            "ONE_READ"->{agent.replacePolicy(policy(reads=1));return "changed"}
            "ONE_SHARE"->{agent.replacePolicy(policy(shares=1));return "changed"}
            "DIALOG"->{agent.replacePolicy(policy(direct=false));return "changed"}
            "NO_MANUAL"->{agent.replacePolicy(policy(manual=false));return "changed"}
            "LAST"->return agent.snapshot().lastStop?.name?.lowercase() ?: "none"
            "DIRECT","PREVIEW","CHOOSE","AUTO"->{
                preview=when(action){
                    "CHOOSE"->agent.manual(evidence(),selected=true)
                    "AUTO"->agent.manual(evidence())
                    else->agent.preview(checkNotNull(turn),inline=action=="DIRECT")
                }
                return if(preview==null)"blocked" else "open"
            }
            "CANCEL"->{agent.cancel(checkNotNull(preview));return "cancelled"}
            "QUESTION"->{agent.begin(Utterance(++count,"新問題"));return "changed"}
            "PAUSE"->{scope=scope.copy(mode=Mode.PAUSED);agent.clear();return "paused"}
            "EDIT"->{version++;return "changed"}
            "RESTRICT"->{access=Access.MANUAL;return "changed"}
            "REMOVE"->{removed=true;return "changed"}
            "SWITCH"->{scope=scope.copy(workspace="B");return "changed"}
            "WAIT"->{now+=90_000;return "expired"}
            "CONFIRM","LATE_CONFIRM","INTERRUPT_CONFIRM","POLICY_CHANGE","SEND_FAIL","SEND_THROW"->{
                val p=checkNotNull(preview)
                var verified=false
                val sent=agent.confirm(p,{
                    checks++
                    if(action=="LATE_CONFIRM")now+=5_000
                    if(action=="INTERRUPT_CONFIRM")agent.clear()
                    if(action=="POLICY_CHANGE")agent.replacePolicy(PolicyEngine())
                    if(removed)null else evidence()
                }){delivery->
                    handoffs++
                    verified=delivery.text==p.text && delivery.text==fixture.render(item) && delivery.mode==scope.mode
                    if(action=="SEND_THROW")error("synthetic transport error")
                    action!="SEND_FAIL"
                } ?: return "blocked"
                check(verified)
                old=id
                id=sent.id
                return "issued"
            }
            "LATE_ACK"->{
                now+=agent.receiptMs
                if(!agent.receipt(id,true))return "ignored"
                check(agent.snapshot().lastStop==StopReason.RECEIPT_TIMEOUT)
                return "unconfirmed"
            }
            "ACK","STALE","TIMEOUT"->{
                if(!agent.receipt(if(action=="STALE")old else id,action!="TIMEOUT"))return "ignored"
                return if(action=="TIMEOUT")"unconfirmed" else "received"
            }
            "CLOSE"->{window.close();agent.close();return "closed"}
            else->error("unknown fixture action")
        }
    }
    fun run(id:String,budget:String,steps:List<String>):String=immediate {
        var issues=0
        for((i,step) in steps.withIndex()){
            val (action,expected)=step.split('=').also {require(it.size==2)}
            check(act(action)==expected){"${fixture.name}/$id failed at step ${i+1}"}
            if(expected=="issued")issues++
            check(agent.stats.issued==issues && handoffs==issues)
        }
        check(budget=="$reads/$checks"){"${fixture.name}/$id lookup or verification count changed"}
        check(registeredCalls==reads)
        val stats=agent.stats
        check(!stats.waiting && stats.received+stats.unconfirmed==issues)
        window.close()
        agent.close()
        val report=agent.snapshot()
        check(report.stats==stats && report.reads==reads && report.checks==checks)
        check(report.recent.size<=8 && report.recent.last().stage==Stage.CLOSE)
        """{"probes":$probes,"events":${report.events},"blocked":${report.blocked},"failures":${report.failures},"timeouts":${report.timeouts},"domain":"${fixture.name}","case":"$id","steps":${steps.size},"dispatches":$dispatches,"denied":$denied,"reads":$reads,"checks":$checks,"issued":$issues,"received":${stats.received},"unconfirmed":${stats.unconfirmed}}"""
    }
}

object Replay {
    fun run():List<String> {
        val rows=checkNotNull(javaClass.getResourceAsStream("/replay.txt")).bufferedReader().use { it.readLines() }
            .map{it.trim()}.filter{it.isNotEmpty() && !it.startsWith('#')}
        return run(rows)
    }
    internal fun run(rows:List<String>):List<String> {
        checkFrozen(rows.take(76),"c9f16b23e2fd6ecfc727960719cefa7871a65ea79c3cbd214c8d70daaac0fd6e")
        checkFrozen(rows.take(88),"e2b29c38d89e6cce2bab911862d281facef1f1e35d23a2b922e35f69edc64d90")
        checkFrozen(rows.take(100),"a5c9da4a62ccfb10925676ef86b8a1d8e56c7f02e057a4c6ed1c3b90ab5e1972")
        val ids=mutableSetOf<String>()
        return rows.flatMap { line->
            val (id,budget,script)=line.split(" | ").also {require(it.size==3)}
            require(id.matches(Regex("[a-z_]+")) && ids.add(id))
            val steps=script.split(' ')
            listOf(Playback(journal).run(id,budget,steps),Playback(handover).run(id,budget,steps))
        }.also {check(ids.size>=100)}
    }
    @JvmStatic fun main(args:Array<String>){
        val file=File(args.single(),"reports/replay/summary.json")
        file.parentFile.mkdirs()
        file.writeText("""{"passed":0,"complete":false}""")
        val routing=RoutingReplay.run()
        val continuous=ContinuousReplay.run()
        val intelligence=IntelligenceReplay.run()
        val runs=run()
        file.writeText(runs.joinToString(",\n","""{"passed":${runs.size},"complete":true,"routing":$routing,"evaluation":$continuous,"intelligence":$intelligence,"runs":[
""","\n]}\n"))
        println("PASS ${runs.size} replays across journal and handover")
    }
}

class ReplayTest {
    @Test fun newScriptsAppendWithoutWeakeningReleasedCases(){
        val old=checkNotNull(javaClass.getResourceAsStream("/replay.txt")).bufferedReader().use { it.readLines() }
            .map{it.trim()}.filter{it.isNotEmpty() && !it.startsWith('#')}.take(100)
        val extension="extra_review | 1/1 | OPT_IN=on HINT_ONE=fact PREVIEW=open CONFIRM=issued ACK=received CLOSE=closed"
        val runs=Replay.run(old+extension)
        check(runs.size==202 && runs.takeLast(2).all { "\"case\":\"extra_review\"" in it })
        val edited=old.toMutableList().apply { this[99]=extension }
        val invalid=runCatching { Replay.run(edited) }
        check(invalid.exceptionOrNull()?.message=="Frozen evaluation input changed")
    }
    @Test fun aWrongToolCountFailsEvenWhenTheAnswerMatches(){
        val case=listOf("ASK=match","PREVIEW=open","CONFIRM=issued","ACK=received")
        val result=runCatching{Playback(handover).run("budget","1/0",case)}
        check(result.exceptionOrNull()?.message?.contains("count changed")==true)
    }
    @Test fun repeatableAndNoPayloadInReport(){
        val first=Replay.run()
        check(first==Replay.run() && first.size>=200)
        check(first.none{it.contains("烏龍茶") || it.contains("風扇") || it.contains("還有嗎")})
    }
}
