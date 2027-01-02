package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import org.json.JSONObject
import tw.daybook.memory.*

/** Offline synthetic comparison. Only indices, labels, scores and limited counters leave the lab. */
internal object IntelligenceProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val day=IntelligenceCases.date
        val memo=IntentReferences()
        val reference=IntentReferences()
        var calls=0
        var questionCount=0
        BgeEncoder(app).use { model->
            val encoder=SentenceEncoder { calls++;model.encode(it) }
            for((index,pair) in IntelligenceCases.all.withIndex()){
                val (positive,q)=pair
                val frame=SpokenIntent.inspect(q,null)
                val input=frame.input
                val norm=LiveIntent.normalize(q)
                val score=reference.score(norm,model)
                val start=calls
                val result=SpokenIntent.route(frame,RoutingContext(),memo){encoder}
                val cost=if(input.signal!=IntentSignal.INDIRECT)0 else if(questionCount==0)17 else 1
                check(calls-start==cost && (result.request!=null)==result.path.maySearch)
                if(input.signal==IntentSignal.INDIRECT)questionCount++
                step("intent180",JSONObject().put("i",index).put("yes",score.yes.toString())
                    .put("no",score.no.toString()).put("label",positive).put("hit",result.path.maySearch)
                    .put("cue",frame.cue.name)
                    .put("signal",input.signal.name).put("path",result.path.name))
            }
            check(calls==questionCount+16)
            step("enc180",JSONObject().put("encoded",calls))
            for((index,row) in IntelligenceCases.cards.withIndex()){
                val data=IntelligenceSources.cards(row)
                val rank=Adaptive.recommend(data.rows,row.query,day)
                check(rank.all{it.privacy==Privacy.NORMAL && !it.expired(day) && it.body in row.candidates})
                val agent=LiveMemoryAgent({data},{error("unexpected vault")}){encoder}
                val flow=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("test",Mode.LIVE)},
                    LiveHarness.policy(LiveSkill.defaults,true))
                val result=agent.dispatch(flow,flow.begin(Utterance(1,row.query))!!,day,elapsedRealtime(),memo=memo)
                check(flow.stats.issued==0 && result.trace.calls in 0..1)
                val actual=result.value?.card
                if(actual!=null)check(actual.privacy==Privacy.NORMAL && !actual.expired(day) && actual==rank.firstOrNull())
                step("rank180",JSONObject().put("i",index).put("expected",row.expected ?: -1)
                    .put("order",rank.joinToString(","){row.candidates.indexOf(it.body).toString()}.ifEmpty{"-"})
                    .put("live",actual?.let{row.candidates.indexOf(it.body)} ?: -1).put("read",result.trace.calls))
                flow.close()
            }
            val notes=IntelligenceSources.notes()
            for((id,row) in IntelligenceCases.diaries.withIndex()){
                val spec=IntelligenceSources.spec(row)
                val result=HybridIndex(notes,VectorMemo()){encoder}.use { it.search(spec.topic,spec.from,spec.through,
                    semantic=true,limit=3,promptPrefix=true,scope=if(spec.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                    exclude=spec.exclude,restrict=spec.restrict,semanticBudget=12) }
                val hits=eligiblePassages(spec,result)
                step("rank180",JSONObject().put("i",id+IntelligenceCases.cards.size)
                    .put("expected",row.expected ?: -1)
                    .put("order",hits.joinToString(","){notes.indexOf(it.note).toString()}.ifEmpty{"-"}))
            }
            reminders(step)
        }
    }

    private suspend fun reminders(step:(String,JSONObject)->Unit){
        val day=IntelligenceCases.date
        val bank=Cards().save(null,Kind.HABIT,"露營要帶綠色帳篷",privacy=Privacy.NORMAL)
            .save(null,Kind.HABIT,"露營住址在西方",privacy=Privacy.NORMAL)
            .save(null,Kind.HABIT,"露營要帶紅色帳篷",privacy=Privacy.LOCAL)
            .save(null,Kind.HABIT,"露營要帶黃色帳篷",privacy=Privacy.MANUAL)
            .save(null,Kind.HABIT,"露營要帶橘色帳篷",privacy=Privacy.NORMAL,until=day)
        val selected=setOf(LiveSkill.CARDS)
        var time=0L
        var turn=0L
        var reads=0
        var prompts=0
        val window=ReminderWindow {time}
        val flow=WorkflowEngine<LiveSuggestion>({time},{day},{SessionScope("lab",Mode.LIVE)},
            LiveHarness.policy(selected,true))
        val agent=LiveMemoryAgent({reads++;bank},{error("unexpected vault")}){error("unexpected model")}
        suspend fun submit(q:String,preview:Boolean=false){
            val ticket=checkNotNull(flow.begin(Utterance(++turn,q)))
            val result=agent.dispatch(flow,ticket,day,time,selected,reminders=window,onReminder={prompts++})
            if(preview){
                check(result.trace.calls==1 && result.value?.proactive==true)
                check(flow.preview(ticket,inline=true)==null)
                val item=checkNotNull(flow.preview(ticket))
                check(item.text=="露營要帶綠色帳篷")
                flow.cancel(item)
                check(flow.preview(ticket)==null)
                check(flow.confirm(item,{error("unexpected verify")},{error("unexpected send")})==null)
            }else check(result.value==null)
        }
        val examples=IntelligenceCases.prompts
        check(examples.size==6 && examples.all {SpokenIntent.inspect(it,null).topic!=null})
        for(q in examples)submit(q)
        window.enable(true)
        for(q in IntelligenceCases.quiet)submit(q)
        check(reads==0 && prompts==0)
        submit(examples.first(),true)
        submit("還有別的嗎")
        submit(examples[1])
        window.enable(false)
        window.enable(true)
        time+=30_000
        submit(examples.first())
        check(reads==1 && prompts==1)
        submit(examples[1])
        time+=30_000
        submit(examples[2])
        check(prompts==2 && window.attempts==2 && reads==2)
        check(flow.snapshot().reads==2 && flow.snapshot().offers==1 && flow.stats.issued==0)
        flow.close()
        window.close()
        step("reminder180",JSONObject().put("positive",examples.size).put("quiet",IntelligenceCases.quiet.size)
            .put("attempts",prompts).put("offers",flow.snapshot().offers).put("reads",reads)
            .put("issued",flow.stats.issued).put("hidden",true).put("declined",true))
    }
}
