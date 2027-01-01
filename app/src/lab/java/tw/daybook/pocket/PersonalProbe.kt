package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import org.json.JSONObject

internal object PersonalProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val today=LocalDate.of(2027,1,2)
        val notes=listOf("開始練習跑步，目標是五公里。","跑步前先暖身。","週日跑步兩公里。","下雨取消跑步。","原訂週末跑步五公里。","更正，決定暫停跑步，沒有完成五公里。").mapIndexed{i,s->
            val e=Entry(today.minusDays((5-i)*30L).atTime(10,0),Origin.TEXT,"NOT_INPUT")
            MemoryNote.parse(e.filename,e.markdown(Draft(s,""),true))!!
        }
        val shelf=MemoryShelf(notes,emptySet())
        val plan=PersonalAgent.plan(today,365,"跑步",shelf)!!
        val start=elapsedRealtime()
        var count=0
        val r=PersonalRunner(app).execute(plan){
            step("skill"+(++count),JSONObject().put("elapsed",elapsedRealtime()-start))
        }
        val md=r.markdown("![[test]]")
        check(count==3 && "沒有完成五公里" in md && "![[test]]" !in md && "NOT_INPUT" !in md)
        check(!plan.matches(today,shelf.copy(notes=notes.dropLast(1))))
        check(r.pair.first.day<r.pair.second.day && r.memories.all{it in notes})
        check(!MemoryNote.filename.matches(r.filename))
        step("review",JSONObject().put("elapsed",elapsedRealtime()-start).put("accepted",r.accepted)
            .put("extract",r.decisions[0]).put("compare",r.decisions[1]).put("reflect",r.decisions[2])
            .put("days",r.memories.size).put("span",r.pair.second.day.toEpochDay()-r.pair.first.day.toEpochDay()))
    }
}
