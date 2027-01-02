package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import tw.daybook.memory.*

/** Re-run the original scorer and production path on the same synthetic utterances, offline. */
internal object RoutingProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val corpus=IntentBenchmark.corpus
        check(corpus.size==40 && corpus.map{it.third}.distinct().size==40)
        var originalEncodes=0
        var newEncodes=0
        val observations=mutableListOf<LabeledIntent>()
        val memo=IntentReferences()
        BgeEncoder(app).use { model->
            val reference=SentenceEncoder { originalEncodes++;model.encode(it) }
            val live=SentenceEncoder { newEncodes++;model.encode(it) }
            val start=elapsedRealtime()
            for((i,sample) in corpus.withIndex()){
                val (validation,recall,phrase)=sample
                check(validation==(i>=24) && phrase !in LiveIntent.positive && phrase !in LiveIntent.negative)
                val words=LiveIntent.normalize(phrase)
                val context=currentCoroutineContext()
                context.ensureActive()
                val q=reference.encode(words)
                fun best(text:List<String>)=text.maxOf {
                    context.ensureActive()
                    Vectors.cosine(q,reference.encode(it))
                }
                val yes=best(LiveIntent.positive)
                // Legacy short-circuit skips eight comparisons below the absolute floor.
                val no=if(yes>=IntentThreshold.BASELINE.minimum)best(LiveIntent.negative) else 0f
                observations.add(LabeledIntent(recall,IntentScore(yes,no),LiveIntent.outsideScope(words)))
            }
            val halfway=elapsedRealtime()
            for((i,row) in observations.withIndex()){
                // Preserve the 1.6 comparator. WorkflowProbe exercises the 1.7 production route.
                val input=LiveIntent.inspect(corpus[i].third,null)
                val candidate=AdaptiveRouter().choose(input.signal,RoutingContext()){
                    memo.score(input.normalized,live)
                }
                val expected=LiveIntent.threshold.accepts(row.score) && !row.outsideScope
                check(candidate.maySearch==expected)
                if(row.outsideScope)check(candidate==RecallPath.SKIP)
            }
            val end=elapsedRealtime()
            val training=observations.take(24)
            val validation=observations.drop(24)
            val frozen=RoutingEvaluation.select(training)
            check(frozen==LiveIntent.threshold && RoutingEvaluation.acceptsCheck(frozen,validation,true))
            check(newEncodes==16+observations.count{!it.outsideScope} && newEncodes*2<originalEncodes)
            fun compare(split:List<LabeledIntent>):JSONObject {
                val baseline=RoutingEvaluation.measure(IntentThreshold.BASELINE,split)
                val next=RoutingEvaluation.measure(frozen,split,true)
                check(next.missed<=baseline.missed && next.falseReads<=baseline.falseReads)
                return JSONObject().put("count",split.size).put("beforeFalse",baseline.falseReads)
                    .put("afterFalse",next.falseReads).put("hits",next.correctReads).put("missed",next.missed)
            }
            step("adaptive_eval",JSONObject().put("legacyEncodes",originalEncodes).put("candidateEncodes",newEncodes)
                .put("legacyMs",halfway-start).put("candidateMs",end-halfway)
                .put("train",compare(training)).put("check",compare(validation)))
        }
        memo.clear()
        val day=LocalDate.of(2027,1,2)
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡黃色風箏",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我也喜歡藍色風箏",privacy=Privacy.NORMAL)
        val e=Entry(day.atTime(9,0),Origin.TEXT,"private")
        val n=MemoryNote.parse(e.filename,e.markdown(Draft("公園散步",""),true))!!
        var reads=0
        var loads=0
        var counter=0L
        val flow=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("demo",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        val agent=LiveMemoryAgent({reads++;cards},{MemoryShelf(listOf(n),emptySet())}){loads++;BgeEncoder(app)}
        suspend fun ask(q:String,route:RecallPath,constrained:Boolean=false){
            val ticket=checkNotNull(flow.begin(Utterance(++counter,q)))
            var path:RecallPath?=null
            val result=agent.dispatch(flow,ticket,day,elapsedRealtime(),
                routing=RoutingContext(!constrained,true),memo=memo,onRoute={path=it})
            check(path==route && (result.value!=null)==route.maySearch)
        }
        ask("我喜歡什麼顏色的風箏",RecallPath.RULE)
        ask("還有別的嗎",RecallPath.FOLLOW)
        ask("我想不起來風箏的顏色",RecallPath.SEMANTIC)
        ask("我想不起來風箏的顏色",RecallPath.CLARIFY,true)
        ask("幫我找今天的公園散步日記",RecallPath.RULE,true)
        ask("幫我想想那件事",RecallPath.REVIEW_DECISION)
        ask("我想知道我的密碼",RecallPath.SKIP)
        ask("我好奇別人喜歡的顏色",RecallPath.SKIP)
        check(loads==1 && reads==4 && flow.stats.issued==0)
        flow.close()
        var now=1L
        val gate=DecisionApproval({now})
        var fakeCalls=0
        repeat(5){ i->
            val token=checkNotNull(gate.review("demo",i))
            when(i){0->gate.cancel();1->now+=90_000}
            if(gate.take(token,if(i==2)"different" else "demo",i,i!=3))fakeCalls++
            check(!gate.take(token,"demo",i,true))
        }
        check(fakeCalls==1 && gate.calls==1)
        var choice=HomeChoice.learn()
        repeat(2){choice=HomeChoice.restore(choice.open(LocalShortcut.GRAPH).encode())}
        check(choice.shown==LocalShortcut.GRAPH && HomeChoice.restore(null).shown==LocalShortcut.SEARCH)
        step("adaptive_flow",JSONObject().put("routes",8).put("reads",reads).put("models",loads)
            .put("fakeClassifications",fakeCalls).put("autoShares",flow.stats.issued).put("shortcut",true))
    }
}
