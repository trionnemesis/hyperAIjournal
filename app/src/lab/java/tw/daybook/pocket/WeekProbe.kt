package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

/** Only the isolated, fixed-content lab directory can enter this probe. */
internal object WeekProbe {
    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit) {
        val vault=Vault(app)
        check(vault.title==RecallFixtures.FOLDER)
        val folder=requireNotNull(vault.tree)
        val today=LocalDate.now()
        val prev=BookWeek.of(today).previous()
        val fixtures=RecallFixtures.vault(today)
        if(mode=="seed") {
            val input=vault.memory(folder)
            check(input.notes.isEmpty() && input.weeks.isEmpty() && input.reflected.isEmpty() &&
                input.skipped==0 && input.excluded==0)
            for((n,draft) in fixtures)check(vault.create(n,draft,true)==n.filename)
            report("created",JSONObject().put("rows",fixtures.size))
        }
        val live=vault.memory(folder)
        check(live.notes.size==8 && live.excluded==2 && live.skipped==0 && !live.limited)
        check(live.notes.all {n->fixtures.any { (e,d) ->
            e.id==n.id && e.filename==n.file && d.summary==n.summary && d.plan==n.plan && e.source==n.source
        }})
        val plan=requireNotNull(WeekAgent.plan(today,prev,live.copy(weeks=emptySet())))
        check(plan.items.size==6 && plan.total==6 && plan.complete)
        val current=requireNotNull(WeekAgent.plan(today,BookWeek.of(today),live.copy(weeks=emptySet())))
        check(current.total==2 && !current.complete)
        report("sources",JSONObject().put("eligible",live.notes.size).put("excluded",live.excluded)
            .put("previousDays",plan.items.size).put("currentCount",current.total))
        val local=PhoneRecall(app)
        when(mode) {
            "seed","week" -> {
                check(prev.start !in live.weeks)
                val time=elapsedRealtime()
                val pair=WeekAgent.related(plan){BgeEncoder(app)}
                var calls=0
                val result=WeekAgent.reflect(plan,pair){ prompt->
                    check("RawOnly" !in prompt && "芒果" !in prompt && "開銷" !in prompt && "週末再去跑一圈" !in prompt)
                    calls++
                    local.generate(prompt)
                }
                val duration=elapsedRealtime()-time
                val stale=plan.copy(items=plan.items.drop(1))
                val blocked=try{
                    vault.createWeek(folder,stale,"這是過期預覽嗎？","","")
                    false
                } catch(_:Vault.Changed){true}
                report("week",JSONObject().put("used",result.modelUsed).put("calls",calls)
                    .put("question",result.question).put("elapsedMs",duration).put("staleBlocked",blocked)
                    .put("pair",pair?.let{"${it.first},${it.second}"} ?: "none"))
                check(calls==1 && blocked && result.modelUsed && pair==WeekPair(0,5))
                check(plan.items[0].day.toString() in result.question && plan.items[5].day.toString() in result.question)
                var last:RecallTurn?=null
                for((i,q) in listOf("今天的河堤慢跑","更早之前呢？","上週慢跑","下一步呢？").withIndex()){
                    val begin=elapsedRealtime()
                    val turn=local.ask(live,q,today,last)
                    check(turn.answers.all {a->a.quote in a.hit.note.text && turn.query.permits(a.hit)})
                    val ids=turn.answers.map {a->fixtures.indexOfFirst {it.first.id==a.hit.note.id}}
                    report("dialogue",JSONObject().put("case",i).put("ids",ids.joinToString(","))
                        .put("model",turn.fromModel).put("elapsedMs",elapsedRealtime()-begin)
                        .put("tasks",turn.answers.count { it.hit.plan }).put("follow",turn.query.follow)
                        .put("passes",turn.passes).put("calls",turn.calls))
                    check(turn.fromModel && turn.query.follow==(i==1 || i==3))
                    check(ids==when(i){0->listOf(6);3->listOf(0);else->listOf(0,5)})
                    check(turn.answers.all { it.hit.plan==(i==3) })
                    last=turn
                }
            }
            "stored"->{
                check(prev.start in live.weeks && WeekAgent.plan(today,prev,live)==null)
                val blocked=try{vault.createWeek(folder,plan,"第二次儲存？","","");false}
                    catch(_:Vault.Changed){true}
                check(blocked)
                val hits=local.search(live,"RawOnly",null,today,false)
                check(hits.hits.isEmpty())
                report("duplicate",JSONObject().put("blocked",blocked).put("noOriginal",true))
            }
            "due"->{
                check(prev.start in live.weeks)
                vault.autoHour=0
                vault.markRun(today.minusDays(1))
                vault.weekHour=0
                vault.markWeek(prev.previous())
                check(ReflectionGate.due(LocalDateTime.now(),vault.autoHour,vault.lastRun,vault.weekHour,vault.weekRun)==ScheduledReview.WEEK)
                report("due",JSONObject().put("weeklyFirst",true))
            }
            "finished"->{
                val first=vault.weekRun==prev.start
                val noDouble=vault.lastRun==today.minusDays(1)
                vault.weekHour=null
                vault.autoHour=null
                check(first && noDouble && vault.weekHour==null && vault.autoHour==null)
                report("finished",JSONObject().put("triggered",true).put("noDouble",true).put("bothOff",true))
            }
            else->error("Invalid lab mode")
        }
        local.clear()
    }
}
