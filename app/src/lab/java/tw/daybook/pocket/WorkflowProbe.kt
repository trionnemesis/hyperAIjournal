package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import org.json.JSONObject
import tw.daybook.memory.*

/** Independently score the same frozen fixtures, then execute the live Android resolver.
 * Only fixed sample ordinals, numeric scores, gates and counts leave the lab. */
internal object WorkflowProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val all=IntentBenchmark.corpus.map { it.second to it.third } + Challenge170.cases
        check(all.size==72 && all.map{it.second}.distinct().size==all.size)
        val actual=mutableListOf<Boolean>()
        val baseline=mutableListOf<Boolean>()
        val reference=IntentReferences()
        val current=IntentReferences()
        var calls=0
        BgeEncoder(app).use { model->
            val count=SentenceEncoder { calls++;model.encode(it) }
            for((id,row) in all.withIndex()) {
                val (recall,question)=row
                val normalized=LiveIntent.normalize(question)
                val observed=LiveIntent.inspect(question,null)
                val signal=observed.signal
                check(signal in setOf(IntentSignal.EXPLICIT,IntentSignal.INDIRECT,IntentSignal.BLOCKED))
                if(id<40)check(signal==if(LiveIntent.outsideScope(normalized))IntentSignal.BLOCKED else IntentSignal.INDIRECT)
                check(question !in LiveIntent.positive && question !in LiveIntent.negative)
                val score=reference.score(normalized,model)
                val personal=LiveIntent.personalCue(normalized)
                val before=AdaptiveRouter().choose(signal,RoutingContext()){score}.maySearch
                val picked=LiveIntent.route(question,null,RoutingContext(),current){count}
                val after=picked.path.maySearch
                check(after==(before || (signal==IntentSignal.INDIRECT && MemoryRecovery.accepts(score,personal))))
                check((picked.request!=null)==after)
                baseline+=before
                actual+=after
                step("score170",JSONObject().put("index",id).put("positive",recall).put("signal",signal.name)
                    .put("cue",personal).put("yes",score.yes.toString()).put("no",score.no.toString())
                    .put("baseline",before).put("candidate",after))
            }
        }
        reference.clear()
        current.clear()
        val expected=16+all.count{LiveIntent.inspect(it.second,null).signal==IntentSignal.INDIRECT}
        check(calls==expected)
        fun report(start:Int,end:Int): Int {
            val result=ContinuousEvaluation.compare(all.subList(start,end).map{it.first},
                baseline.subList(start,end),actual.subList(start,end))
            step("delta170",JSONObject().put("start",start).put("size",end-start)
                .put("before",result.baseline.correctReads).put("after",result.candidate.correctReads)
                .put("missed",result.candidate.missed).put("falseReads",result.candidate.falseReads)
                .put("lost",result.lost).put("newFalse",result.newFalseReads).put("safe",result.safe))
            check(result.safe && (start!=24 || result.recovered>=2))
            return result.recovered
        }
        step("gate170",JSONObject().put("train",report(0,24)).put("history",report(24,40))
            .put("challenge",report(40,72)).put("encodes",calls))
        val day=LocalDate.of(2027,1,2)
        fun note(age:Long,summary:String,next:String):MemoryNote {
            val e=Entry(day.minusDays(age).atTime(9,0),Origin.TEXT,"synthetic")
            return MemoryNote.parse(e.filename,e.markdown(Draft(summary,next),true))!!
        }
        val target=note(1,"公園散步","整理步數")
        val shelf=MemoryShelf(listOf(note(0,"海邊拍照","沖洗照片"),target),emptySet())
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡的早餐是蛋餅",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我喜歡的樂器是吉他",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我喜歡的樂器是鋼琴",privacy=Privacy.LOCAL)
        val agent=LiveMemoryAgent({cards},{shelf}){BgeEncoder(app)}
        var time=0L
        val f=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("synthetic",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        suspend fun ask(words:String,task:WorkflowTask,skill:LiveSkill?=null):LiveSuggestion?{
            var selected:WorkflowTask?=null
            val t=f.begin(Utterance(++time,words))!!
            val r=agent.dispatch(f,t,day,elapsedRealtime(),memo=current,onTask={selected=it})
            check(selected==task && r.trace.skill==skill?.id && (r.value!=null)==task.reads)
            check(r.trace.calls==if(task.reads)1 else 0)
            return r.value
        }
        check(ask("我想不起來我最愛吃的早餐",WorkflowTask.FACT,LiveSkill.CARDS)!!.text.contains("蛋餅"))
        check(ask("我記不清自己愛聽的樂器",WorkflowTask.FACT,LiveSkill.CARDS)!!.text.contains("吉他"))
        ask("下一步呢",WorkflowTask.STOP)
        check(ask("改查昨天的散步日記",WorkflowTask.SUMMARY,LiveSkill.SUMMARY)!!.text.contains("散步"))
        val plan=ask("那下一步呢",WorkflowTask.PLAN,LiveSkill.PLAN)!!
        check(plan.text.contains("步數") && plan.diary!!.query.restrict==setOf(target.file))
        ask("請幫我整理成今天的日記草稿",WorkflowTask.DRAFT)
        ask("先聽我說就好",WorkflowTask.LISTEN)
        ask("還有別的嗎",WorkflowTask.STOP)
        ask("幫我查日記再整理成草稿",WorkflowTask.CLARIFY)
        ask("幫我找我的密碼",WorkflowTask.STOP)
        check(f.stats.issued==0 && f.snapshot().reads==4)
        step("tasks170",JSONObject().put("turns",time).put("reads",f.snapshot().reads)
            .put("autoShares",f.stats.issued).put("retrievedFacts",2).put("planSource",true))
        current.clear()
        f.close()

        // A separate low-score probe. This user gesture is simulated, not an automatic hit.
        val assisted=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("other",Mode.LIVE)},
            LiveHarness.policy(setOf(LiveSkill.CARDS),true))
        var lookups=0
        var opens=0
        val probe=LiveMemoryAgent({lookups++;cards},{error("wrong tool")}){
            opens++
            SentenceEncoder { if(it in LiveIntent.positive)floatArrayOf(1f,0f) else floatArrayOf(0f,1f) }
        }
        val example="我想不起來我最喜歡的早餐"
        val miss=assisted.begin(Utterance(1L,example))!!
        val none=probe.dispatch(assisted,miss,day,elapsedRealtime())
        check(none.trace.outcome==Outcome.NO_MATCH && none.trace.calls==0 && lookups==0)
        check(LiveIntent.localOption(example)==LiveSkill.CARDS)
        val grant=checkNotNull(assisted.requestLocal(miss))
        check(assisted.requestLocal(miss)==null)
        val hit=probe.dispatch(assisted,grant.turn,day,elapsedRealtime(),manual=grant)
        check(hit.value?.text?.contains("蛋餅")==true && hit.trace.tool==LiveSkill.CARDS.tool)
        check(lookups==1 && opens==1 && assisted.stats.issued==0)
        val replay=probe.dispatch(assisted,grant.turn,day,elapsedRealtime(),manual=grant)
        check(replay.trace.calls==0)
        assisted.close()
        val reasons=listOf("low_confidence","low_probability","bad_model","bad_schema",
            "bad_distribution","refusal","transport","bad_json","http_429")
        check(reasons.all { DecisionAnswer.parse("clarify",it).intent==null })
        check(DecisionAnswer.parse("recall","accepted").intent=="recall")
        check(DecisionAnswer.parse("recall","http_429").reason==DecisionReason.INVALID)
        step("manual170",JSONObject().put("reads",lookups).put("opens",opens).put("duplicateBlocked",true)
            .put("reasonChecks",reasons.size+2).put("autoShares",assisted.stats.issued))
    }
}
