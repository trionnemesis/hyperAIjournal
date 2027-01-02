package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import org.json.JSONObject
import tw.daybook.memory.*

/** Offline run of learned words with the packaged encoder. Only ordinals, flags and counters leave the lab. */
internal object VocabularyProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val sounds=Sounds.load(app)
        BgeEncoder(app).use { model->
            val cases=PersonalEvaluation(sounds){SentenceEncoder {model.encode(it)}}
            suspend fun words(set:String,rows:List<PersonalCases.Learned>)=cases.learned(rows).forEachIndexed { i,r->
                step("word190",JSONObject().put("set",set).put("i",i).put("expected",r.expected ?: -1)
                    .put("before",r.before).put("after",r.after).put("active",r.active))
            }
            suspend fun asks(set:String,rows:List<PersonalCases.Cold>)=cases.asked(rows).forEachIndexed { i,r->
                step("ask190",JSONObject().put("set",set).put("i",i).put("named",rows[i].meant!=null).put("result",r))
            }
            words("learned",PersonalCases.learned)
            words("quiet",PersonalCases.quiet)
            asks("unseen",PersonalCases.unseen)
            asks("silent",PersonalCases.silent)
            words("blind",PersonalCases.blindLearned)
            asks("blind",PersonalCases.blindCold)
        }
        cases(sounds,step)
        store(app,step)
        correction(sounds,step)
    }
    private fun cases(sounds:Sounds,step:(String,JSONObject)->Unit)=
        PersonalCases.edits.forEachIndexed { i,(label,edit)->
            step("edit190",JSONObject().put("i",i).put("label",label)
                .put("learned",sounds.lesson(edit.first,edit.second)!=null))
        }

    /** A fictional folder. Nothing here can reach the vault of another build. */
    private fun store(app:Context,step:(String,JSONObject)->Unit){
        val store=WordStore(app,"content://lab.invalid/190")
        val other=WordStore(app,"content://lab.invalid/191")
        store.clear();other.clear()
        val once=store.update {it.confirm("物語","霧嶼",true)}
        check(once.find("物語")?.state==TermState.TRIAL)
        check(store.update {it.confirm("物語","霧嶼",true)}.find("物語")?.state==TermState.ACTIVE)
        val reopened=WordStore(app,"content://lab.invalid/190").read()
        check(reopened.find("物語")?.meant=="霧嶼" && other.read()==PersonalVocabulary.EMPTY)
        val secret="霧嶼".toByteArray()
        val leaked=app.filesDir.walk().filter {it.isFile && it.name!="rag.jsonl" && it.length()<65_536}
            .any {f->f.readBytes().let {b->(0..b.size-secret.size).any {at->secret.indices.all {b[at+it]==secret[it]}}}}
        check(!leaked)
        check(store.update {it.reject("物語")}.find("物語")?.state==TermState.PAUSED)
        store.update {it.forget("物語")}
        check(store.read().terms.isEmpty())
        store.clear()
        step("store190",JSONObject().put("reopened",true).put("scoped",true).put("sealed",true)
            .put("paused",true).put("cleared",true))
    }

    /** Empty read, one word answered by the user, one more read, still nothing shared. */
    private suspend fun correction(sounds:Sounds,step:(String,JSONObject)->Unit){
        val day=IntelligenceCases.date
        val bank=Cards().save(null,Kind.PREFERENCE,"霧嶼是玻璃罐裝的茶",privacy=Privacy.NORMAL)
        val sealed=Cards().save(null,Kind.PREFERENCE,"霧嶼是玻璃罐裝的茶",privacy=Privacy.LOCAL)
        suspend fun run(data:Cards,block:suspend (WorkflowEngine<LiveSuggestion>,Turn<LiveSuggestion>,LiveMemoryAgent,WordTrace)->Unit){
            val flow=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("lab",Mode.LIVE)},
                LiveHarness.policy(LiveSkill.defaults,true))
            val agent=LiveMemoryAgent({data},{MemoryShelf(emptyList(),emptySet())},{PersonalVocabulary.EMPTY},{sounds}){
                error("unexpected model")}
            val ticket=checkNotNull(flow.begin(Utterance(1,"我的物語放在哪裡")))
            val trace=WordTrace()
            val first=agent.dispatch(flow,ticket,day,elapsedRealtime(),trace=trace)
            check(first.value==null && flow.stats.issued==0)
            block(flow,ticket,agent,trace)
            flow.close()
        }
        run(bank){flow,ticket,agent,trace->
            val pair=checkNotNull(trace.option)
            check(pair==SoundPair("物語","霧嶼"))
            val lookup=checkNotNull(flow.requestCorrection(ticket,"我的霧嶼放在哪裡"))
            check(flow.requestCorrection(ticket,"我的霧嶼放在哪裡")==null)
            val second=agent.dispatch(flow,lookup.turn,day,elapsedRealtime(),corrected=lookup,meant=pair.meant,trace=WordTrace())
            check(second.value?.card?.body=="霧嶼是玻璃罐裝的茶" && second.trace.calls==1)
            check(flow.snapshot().reads==2 && flow.stats.issued==0)
        }
        run(sealed){_,_,_,trace->check(trace.option==null)}
        run(bank){flow,ticket,_,_->
            checkNotNull(flow.begin(Utterance(2,"我們聊別的")))
            check(flow.requestCorrection(ticket,"我的霧嶼放在哪裡")==null)
        }
        step("correct190",JSONObject().put("reads",2).put("issued",0).put("once",true)
            .put("localHidden",true).put("staleRejected",true))
    }
}
