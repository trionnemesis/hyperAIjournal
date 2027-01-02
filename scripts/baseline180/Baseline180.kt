package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import org.json.JSONObject
import tw.daybook.memory.*

internal object Baseline180 {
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
                val input=LiveIntent.inspect(q,null)
                val norm=LiveIntent.normalize(q)
                val score=reference.score(norm,model)
                val result=LiveIntent.route(q,null,RoutingContext(),memo){encoder}
                if(input.signal==IntentSignal.INDIRECT)questionCount++
                step("intent180",JSONObject().put("i",index).put("yes",score.yes.toString())
                    .put("no",score.no.toString()).put("label",positive).put("before",result.path.maySearch)
                    .put("signal",input.signal.name).put("path",result.path.name))
            }
            check(calls==questionCount+16)
            step("enc180",JSONObject().put("encoded",calls))
            for((index,row) in IntelligenceCases.cards.withIndex()){
                val data=IntelligenceSources.cards(row)
                val rank=Adaptive.recommend(data.rows,row.query,day)
                check(rank.all{it.privacy==Privacy.NORMAL && !it.expired(day)})
                val agent=LiveMemoryAgent({data},{error("unexpected vault")}){encoder}
                val flow=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("test",Mode.LIVE)},
                    LiveHarness.policy(LiveSkill.defaults,true))
                val result=agent.dispatch(flow,flow.begin(Utterance(1,row.query))!!,day,elapsedRealtime(),memo=memo)
                check(flow.stats.issued==0 && result.trace.calls in 0..1)
                val actual=result.value?.card
                if(actual!=null)check(actual.privacy==Privacy.NORMAL && !actual.expired(day))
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
                val keywords=NoteSearch.anchors(spec.topic)-setOf("哪些","什麼","幾次","怎麼","如何","哪裡","喜歡")
                val hits=result.hits.filter { item->
                    val aligned=keywords.any {word->word in NoteSearch.normalize(item.passage)}
                    spec.permits(item) && (spec.topic.isBlank() || item.lexical ||
                        (item.similarity ?: 0f)>=(if(aligned).48f else .70f))
                }
                step("rank180",JSONObject().put("i",id+IntelligenceCases.cards.size)
                    .put("expected",row.expected ?: -1)
                    .put("order",hits.joinToString(","){notes.indexOf(it.note).toString()}.ifEmpty{"-"}))
            }
        }
    }
}
