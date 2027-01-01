package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import org.json.JSONObject
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object RecallProbe {
    val holdout=listOf(
        0 to "難以入睡",
        2 to "動物醫院",
        3 to "搭大眾運輸遇到塞車",
        5 to "拍攝大自然的景色",
        6 to "廚房裡做麵包",
        8 to "公司裡上台報告前的練習",
        10 to "把閱讀過的書送人",
        15 to "在游泳池鍛鍊身體"
    )

    suspend fun rank(app:Context,report:(String,JSONObject)->Unit,stress:Boolean=false) {
        val day=LocalDate.now()
        val notes=RecallFixtures.synthetic(day)
        val rows=if(stress) (0 until 400).map {i->
            val e=RecallFixtures.entry(i,day.minusDays(i.toLong()))
            val draft=Draft("第${i+1}次觀察，"+notes[i%notes.size].summary,"")
            requireNotNull(MemoryNote.parse(e.filename,e.markdown(draft,false)))
        } else notes
        val shelf=MemoryShelf(rows,emptySet())
        val local=PhoneRecall(app)
        val samples=if(stress) listOf(2 to "動物醫院",5 to "風景攝影")
            else RecallFixtures.core.mapIndexed {i,s->i to s.query}+holdout
        var first=0
        var three=0
        var other=0
        samples.forEachIndexed { i,(target,phrase) ->
            currentCoroutineContext().ensureActive()
            val started=elapsedRealtime()
            val result=local.search(shelf,phrase,null,day)
            val duration=elapsedRealtime()-started
            val rank=result.hits.indexOfFirst {it.note==notes[target]}+1
            val metric=JSONObject().put("case",i).put("elapsedMs",duration).put("computed",result.computed)
                .put("docs",rows.size).put("hybrid",result.mode==IndexMode.HYBRID)
            if(stress) {
                val matches=result.hits.take(3).any {notes[target].summary in it.passage}
                report("stress",metric.put("matched",matches))
                check(matches && !result.limited && result.computed==if(i==0)400 else 0)
            }else{
                if(i<18){if(rank==1)first++;if(rank in 1..3)three++}
                else if(rank in 1..3) other++
                report("rank",metric.put("rank",rank).put("holdout",i>=18))
                if(i>0)check(result.computed==0)
            }
            check(result.mode==IndexMode.HYBRID)
        }
        if(!stress){
            val bounded=local.search(shelf,"寵物生病就診",day.minusDays(1),day)
            check(bounded.hits.none {it.note.day<day.minusDays(1)})
            val removed=local.search(shelf.copy(notes=rows-rows[2]),"寵物生病就診",null,day)
            check(removed.hits.none{it.note.id==rows[2].id})
            report("metrics",JSONObject().put("top1",first).put("top3",three).put("newTop3",other)
                .put("dateBound",true).put("removed",true))
            check(three>=14 && other>=6)
        }
        local.clear()
    }

    suspend fun talk(app:Context,report:(String,JSONObject)->Unit,stream:Boolean=false){
        val today=LocalDate.now()
        val notes=RecallFixtures.synthetic(today)
        val shelf=MemoryShelf(notes,emptySet())
        val service=PhoneRecall(app)
        var previous:RecallTurn?=null
        val cases=listOf("寵物生病就診","有什麼儲蓄與理財的記錄","失眠的困擾","下一步呢？",
            "戶外運動紓壓","後來呢？","今天做了什麼？","昨天健康檢查結果") + RecallFixtures.absent
        cases.forEachIndexed { index,q->
            val start=elapsedRealtime()
            val updates=mutableListOf<List<Citation>>()
            val feed=if(stream)ResponseStream(StreamClock()){updates.add(it.answers)} else null
            val turn=service.ask(shelf,q,today,if(index==3 || index==5)previous else null,feed=feed)
            check(updates.all {turn.answers.take(it.size)==it} && (!stream || !turn.fromModel || updates.lastOrNull()==turn.answers))
            val ids=turn.answers.map {notes.indexOf(it.hit.note)}
            val verified=turn.answers.all {c-> c.quote==c.hit.passage && c.quote in c.hit.note.text &&
                    "RawOnly" !in c.quote && turn.query.permits(c.hit)}
            report("answer",JSONObject().put("case",index).put("ids",ids.joinToString(","))
                .put("streamed",updates.size).put("follow",turn.query.follow).put("generated",turn.fromModel)
                .put("passes",turn.passes).put("calls",turn.calls).put("verified",verified)
                .put("tasks",turn.answers.count{it.hit.plan}).put("elapsedMs",elapsedRealtime()-start))
            check(turn.passes<=2 && turn.calls<=2 && verified)
            val accepted=when(index) {
                0->ids==listOf(2)
                1->ids==listOf(4)
                2->0 in ids && ids.all {it in setOf(0,13,14)}
                3->turn.query.follow && ids==listOf(0) && turn.answers.single().hit.plan
                4->ids==listOf(1)
                5->turn.query.follow && ids.isEmpty()
                6->ids==listOf(0)
                else->ids.isEmpty()
            }
            check(accepted && (ids.isEmpty() || turn.fromModel))
            previous=turn
        }
        service.clear()
    }
}
