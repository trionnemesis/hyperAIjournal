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
    private val agent=MemorySession<T>({now},{day},{scope})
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
    private fun evidence()=Evidence(item to version,fixture.render(item),access)
    private suspend fun act(action:String):String {
        when(action){
            "ASK","MORE","PRIVATE","LOCAL","LATE_ASK","INTERRUPT"->{
                val user=Utterance(++count,if(action=="MORE")"還有嗎" else fixture.question)
                val current=agent.begin(user) ?: return "blocked"
                turn=current
                access=when(action){"PRIVATE"->Access.MANUAL;"LOCAL"->Access.LOCAL;else->Access.GENERAL}
                val result=agent.retrieve(current){ previous->
                    reads++
                    if(action=="LATE_ASK")now+=5_000
                    if(action=="INTERRUPT")agent.clear()
                    val follow=action=="MORE"
                    if(follow && previous==null)return@retrieve null
                    item=if(follow)fixture.source.first{it!==previous} else fixture.source.first()
                    Proposal(item,evidence(),follow)
                }
                return when {
                    result==null && access!=Access.GENERAL -> "hidden"
                    result==null -> "empty"
                    result===fixture.source[1] -> "other"
                    else -> "match"
                }
            }
            "OLDER"->return if(agent.begin(Utterance(count-1,"late"))==null)"ignored" else "extra"
            "REPEAT"->return if(agent.begin(checkNotNull(turn).input)==null)"ignored" else "extra"
            "ASSISTANT"->return if(agent.begin(Utterance(22,fixture.question,Speaker.ASSISTANT))==null)"ignored" else "extra"
            "PREVIEW","CHOOSE","AUTO"->{
                preview=when(action){
                    "CHOOSE"->agent.manual(evidence(),selected=true)
                    "AUTO"->agent.manual(evidence())
                    else->agent.preview(checkNotNull(turn))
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
            "CONFIRM","LATE_CONFIRM","INTERRUPT_CONFIRM"->{
                val p=checkNotNull(preview)
                val delivery=agent.authorize(p){
                    checks++
                    if(action=="LATE_CONFIRM")now+=5_000
                    if(action=="INTERRUPT_CONFIRM")agent.clear()
                    if(removed)null else evidence()
                } ?: return "blocked"
                check(delivery.text==p.text && delivery.text==fixture.render(item) && delivery.mode==scope.mode)
                old=id
                id=delivery.id
                return "issued"
            }
            "ACK","STALE","TIMEOUT"->{
                if(!agent.receipt(if(action=="STALE")old else id,action!="TIMEOUT"))return "ignored"
                return if(action=="TIMEOUT")"unconfirmed" else "received"
            }
            "CLOSE"->{agent.close();return "closed"}
            else->error("unknown fixture action")
        }
    }
    fun run(id:String,budget:String,steps:List<String>):String=immediate {
        var issues=0
        for((i,step) in steps.withIndex()){
            val (action,expected)=step.split('=').also {require(it.size==2)}
            check(act(action)==expected){"${fixture.name}/$id failed at step ${i+1}"}
            if(expected=="issued")issues++
            check(agent.stats.issued==issues)
        }
        check(budget=="$reads/$checks"){"${fixture.name}/$id lookup or verification count changed"}
        val stats=agent.stats
        check(!stats.waiting && stats.received+stats.unconfirmed==issues)
        agent.close()
        """{"domain":"${fixture.name}","case":"$id","steps":${steps.size},"reads":$reads,"checks":$checks,"issued":$issues,"received":${stats.received},"unconfirmed":${stats.unconfirmed}}"""
    }
}

object Replay {
    fun run():List<String> {
        val rows=checkNotNull(javaClass.getResourceAsStream("/replay.txt")).bufferedReader().use { it.readLines() }
            .map{it.trim()}.filter{it.isNotEmpty() && !it.startsWith('#')}
        val ids=mutableSetOf<String>()
        return rows.flatMap { line->
            val (id,budget,script)=line.split(" | ").also {require(it.size==3)}
            require(id.matches(Regex("[a-z_]+")) && ids.add(id))
            val steps=script.split(' ')
            listOf(Playback(journal).run(id,budget,steps),Playback(handover).run(id,budget,steps))
        }.also {check(ids.size>=24)}
    }
    @JvmStatic fun main(args:Array<String>){
        val file=File(args.single(),"reports/replay/summary.json")
        file.parentFile.mkdirs()
        file.writeText("""{"passed":0,"complete":false}""")
        val runs=run()
        file.writeText(runs.joinToString(",\n","""{"passed":${runs.size},"complete":true,"runs":[
""","\n]}\n"))
        println("PASS ${runs.size} replays across journal and handover")
    }
}

class ReplayTest {
    @Test fun aWrongToolCountFailsEvenWhenTheAnswerMatches(){
        val case=listOf("ASK=match","PREVIEW=open","CONFIRM=issued","ACK=received")
        val result=runCatching{Playback(handover).run("budget","1/0",case)}
        check(result.exceptionOrNull()?.message?.contains("count changed")==true)
    }
    @Test fun repeatableAndNoPayloadInReport(){
        val first=Replay.run()
        check(first==Replay.run() && first.size>=48)
        check(first.none{it.contains("烏龍茶") || it.contains("風扇") || it.contains("還有嗎")})
    }
}
