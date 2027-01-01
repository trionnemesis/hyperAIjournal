package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/** Synthetic records only. No content or filenames are collected from a personal vault. */
internal object HistoryProbe {
    private const val FOLDER="Documents/Daybook-Lab-040"
    private const val QUERY="海港攝影和小路書店有什麼關聯？"
    private const val PIVOT="青鳥工作室"

    private fun fixtures(today:LocalDate):List<Pair<Entry,Draft>>{
        val prev=YearMonth.from(today).minusMonths(1)
        val rows=listOf(
            1 to "海港攝影的作品交給了 #青鳥工作室。",
            4 to "深夜翻來覆去，快天亮才睡著，隔天精神很差。記在 [[星空手帳]]。",
            10 to "騎自行車經過河堤，看見白鷺鷥。",
            16 to "下午修理陽台的水龍頭，換掉老舊墊圈。",
            24 to "沿著河堤慢跑四公里，回家前買了牛奶。",
            minOf(30,prev.lengthOfMonth()) to "小路書店展出了 #青鳥工作室 的海報。",
            1 to "開始練習吹口琴，每天十分鐘。",
            1 to "送給阿姨的生日卡片，畫在 [[星空手帳]]。",
            8 to "示範故事，出現 #虛構地點。",
            12 to "未完整的對話，提到 #虛構地點。"
        )
        return rows.mapIndexed{i,(day,summary)->
            val date=when(i){6->today;7->prev.minusMonths(1).atDay(5);else->prev.atDay(day)}
            val source=when(i){0->Origin.DICTATION;1->Origin.LIVE;8->Origin.DEMO;9->Origin.PARTIAL;else->Origin.TEXT}
            RecallFixtures.entry(i+64,date,source) to Draft(summary,if(i in 2..3)"去買 #檸檬蛋糕。" else "")
        }
    }
    internal fun shelf(today:LocalDate):MemoryShelf {
        val rows=fixtures(today).associate {(e,d)->e.filename to e.markdown(d,true).toByteArray()}
        return MemoryShelf.read(rows.keys,history=true){rows[it]}
    }
    private suspend fun archive(today:LocalDate,report:(String,JSONObject)->Unit){
        val job=currentCoroutineContext()
        val files=(0..1600).associate {ago->
            job.ensureActive()
            val n=RecallFixtures.entry(ago+120,today.minusDays(ago.toLong()))
            val summary=when(ago){
                2->"小路書店展出了 #青鳥工作室 的海報。"
                1500->"海港攝影的作品交給了 #青鳥工作室。"
                else->"編號 $ago 的紀錄。"
            }
            n.filename to n.markdown(Draft(summary,""),true).toByteArray()
        }
        val start=elapsedRealtime()
        val small=MemoryShelf.read(files.keys){files[it]}
        val large=MemoryShelf.read(files.keys,history=true){files[it]}
        val read=elapsedRealtime()-start
        val short=MemoryGraph(small.notes){job.ensureActive()}.trails("海港攝影","小路書店")
        val then=elapsedRealtime()
        val path=MemoryGraph(large.notes){job.ensureActive()}.trails("海港攝影","小路書店").single()
        val graph=elapsedRealtime()-then
        check(path.grounded() && path.via==PIVOT && path.first.day==today.minusDays(1500))
        check(short.isEmpty() && small.notes.size==400 && large.notes.size==1600 && large.limited && small.limited)
        report("archive",JSONObject().put("files",files.size).put("small",small.notes.size)
            .put("history",large.notes.size).put("limited",large.limited).put("oldDays",1500)
            .put("readBothMs",read).put("graphMs",graph).put("grounded",true))
    }

    private suspend fun graph(app:Context,today:LocalDate,live:MemoryShelf,report:(String,JSONObject)->Unit){
        val pivots=MemoryGraph(live.notes).topics()
        check(pivots.any {it.word==PIVOT && it.days==2 && it.marked})
        check(pivots.none {it.word in listOf("虛構地點","檸檬蛋糕","RawOnly")})
        val lookup=NoteSearch(live.notes).find("海港攝影")
        check(lookup.isNotEmpty() && lookup.none {"小路書店" in it.summary})
        val local=PhoneRecall(app)
        try{
            val cases=listOf(QUERY to PIVOT,"自行車和慢跑有什麼關聯？" to "河堤",
                "睡著和生日卡片的共同點" to "星空手帳","失眠的困擾" to "星空手帳")
            for((i,pair) in cases.withIndex()){
                val start=elapsedRealtime()
                val turn=local.ask(live,pair.first,today,null,graph=i!=0)
                val trail=turn.trail
                val cited=turn.answers.all {it.quote in it.hit.note.summary && turn.query.permits(it.hit)}
                val removeOk=trail!=null && !turn.matches(live.copy(notes=live.notes-trail.second))
                report("path",JSONObject().put("case",i).put("grounded",trail?.grounded()==true && cited)
                    .put("calls",turn.calls).put("passes",turn.passes).put("used",turn.fromModel)
                    .put("matches",trail?.via==pair.second).put("semantic",trail?.semantic==true)
                    .put("citations",turn.answers.size).put("removalBlocked",removeOk)
                    .put("elapsedMs",elapsedRealtime()-start))
                check(turn.calls==1 && trail!=null && trail.via==pair.second && trail.grounded() && cited && removeOk)
                check(trail.semantic==(i==3) && turn.fromModel)
                check("RawOnly" !in SpeechText.reply(turn) && pair.second in SpeechText.reply(turn))
            }
            for(q in listOf("本月"+QUERY,"海港攝影與吹口琴的關聯","海港攝影與檸檬蛋糕的關聯","小路書店和虛構地點的關聯")){
                val none=local.ask(live,q,today,null,graph=true)
                check(none.answers.isEmpty() && none.calls==0)
            }
            report("negatives",JSONObject().put("rejected",4).put("secondMissedByLiteral",true))
        }finally{local.clear()}
    }

    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit){
        val today=LocalDate.now()
        if(mode=="archive")return archive(today,report)
        if(mode=="graph")return graph(app,today,shelf(today),report)
        val vault=Vault(app)
        check(vault.title==FOLDER)
        val folder=requireNotNull(vault.tree)
        val prev=YearMonth.from(today).minusMonths(1)
        val fixtures=fixtures(today)
        if(mode=="mseed"){
            val input=vault.memory(folder,history=true)
            check(input.notes.isEmpty() && input.weeks.isEmpty() && input.months.isEmpty() &&
                input.reflected.isEmpty() && input.skipped==0 && input.excluded==0 && !input.limited)
            for((e,d) in fixtures)check(vault.create(e,d,true)==e.filename)
            report("created",JSONObject().put("rows",fixtures.size))
        }
        val live=vault.memory(folder,history=true)
        check(live.notes==shelf(today).notes && live.notes.size==8 && live.excluded==2 && live.skipped==0 && !live.limited)
        val plan=requireNotNull(MonthAgent.plan(today,prev,live.copy(months=emptySet())))
        val current=requireNotNull(MonthAgent.plan(today,YearMonth.from(today),live))
        check(plan.complete && plan.total==6 && plan.days==6 && plan.items.size in 5..6 && plan.topic==PIVOT)
        check(!current.complete && current.total==1 && current.days==1)
        report("sources",JSONObject().put("eligible",live.notes.size).put("excluded",live.excluded)
            .put("previousDays",plan.days).put("currentCount",current.total).put("samples",plan.items.size)
            .put("pivot",plan.topic).put("crossYear",prev.year!=today.year))
        when(mode){
            "mseed"->check(live.months.isEmpty())
            "month"->{
                check(prev !in live.months)
                val local=PhoneRecall(app)
                val begin=elapsedRealtime()
                var calls=0
                val result=try{MonthAgent.reflect(plan){prompt->
                    check(listOf("RawOnly","吹口琴","生日卡片","檸檬蛋糕","虛構地點").none {it in prompt})
                    calls++
                    local.generate(prompt)
                }}finally{local.clear()}
                val elapsed=elapsedRealtime()-begin
                check(vault.title==FOLDER && folder==vault.tree)
                val stale=plan.copy(items=plan.items.drop(1))
                val blocked=try{
                    vault.createMonth(folder,stale,"這個預覽已經過期嗎？","","")
                    false
                }catch(_:Vault.Changed){true}
                report("month",JSONObject().put("used",result.modelUsed).put("calls",calls)
                    .put("question",result.question).put("elapsedMs",elapsed).put("staleBlocked",blocked))
                check(calls==1 && result.modelUsed && blocked)
                check(plan.items.any{it.day.toString() in result.question})
                check(prev !in vault.memory(folder,history=true).months)
            }
            "mstored"->{
                check(prev in live.months && MonthAgent.plan(today,prev,live)==null)
                val blocked=try{vault.createMonth(folder,plan,"第二次儲存？","","");false}
                    catch(_:Vault.Changed){true}
                check(blocked && vault.memory(folder).months==setOf(prev))
                report("duplicate",JSONObject().put("blocked",true).put("notIndexed",true))
            }
            "mdue"->{
                check(prev in live.months)
                vault.autoHour=0
                vault.markRun(today.minusDays(1))
                vault.weekHour=0
                vault.markWeek(BookWeek.of(today).previous().previous())
                vault.monthHour=0
                vault.markMonth(prev.minusMonths(1))
                val first=ReflectionGate.due(LocalDateTime.now(),vault.autoHour,vault.lastRun,vault.weekHour,
                    vault.weekRun,vault.monthHour,vault.monthRun)
                check(first==ScheduledReview.MONTH)
                report("due",JSONObject().put("monthlyFirst",true))
            }
            "mfinished"->{
                val triggered=vault.monthRun==prev
                val once=vault.lastRun==today.minusDays(1) && vault.weekRun==BookWeek.of(today).previous().previous().start
                vault.weekHour=null
                vault.monthHour=null
                vault.autoHour=null
                check(triggered && once && vault.weekHour==null && vault.monthHour==null && vault.autoHour==null)
                report("finished",JSONObject().put("triggered",true).put("noDouble",true).put("allOff",true))
            }
            else->error("Invalid lab mode")
        }
    }
}
