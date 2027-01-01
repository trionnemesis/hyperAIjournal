package tw.daybook.pocket

import android.content.Context
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Invoked on an IO dispatcher. The encoder closes before each Gemma call, even on retries. */
internal class PhoneRecall(context:Context) {
    private val app=context.applicationContext
    private val memo=VectorMemo()
    private val streamThreads=Runtime.getRuntime().availableProcessors().coerceIn(1,6)
    private val streamEngine=SpeechSession {LocalModel(app,false)}
    fun detachStream()=streamEngine.detach()
    suspend fun preheat(){
        try{
            ModelFile.verify(app)
            currentCoroutineContext().ensureActive()
            streamEngine.borrow { it.startWithThreads(streamThreads) }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){}catch(_:LinkageError){}
    }
    @Volatile private var model:LocalModel?=null

    suspend fun search(shelf:MemoryShelf,text:String,from:LocalDate?,through:LocalDate,
                       semantic:Boolean=true):Retrieval=withTimeout(45000) {
        HybridIndex(shelf.notes,memo){BgeEncoder(app)}.use {
            it.search(text,from,through,semantic,promptPrefix=true)
        }
    }

    suspend fun ask(shelf:MemoryShelf,text:String,today:LocalDate,prior:RecallTurn?,
                    graph:Boolean=false,spoken:Boolean=false,feed:ResponseStream?=null,
                    stage:(String)->Unit={}):RecallTurn=withTimeout(150000) {
        if(prior!=null && !prior.matches(shelf)) throw Vault.Changed()
        if(graph || GraphAgent.relatedQuestion(text)){
            stage("正在比對跨日的主題與原句…")
            return@withTimeout GraphAgent.ask(shelf,text,today,prior,{seed->
                stage("正在尋找語意相近的起點…")
                withTimeout(45000) {
                    val subset=seed.allowed.sortedByDescending {it.file}.take(MemoryShelf.MAX_FILES)
                    HybridIndex(subset,memo){BgeEncoder(app)}.use {
                        val result=it.search(seed.topic,null,today,limit=6,promptPrefix=true,scope=PassageScope.SUMMARY)
                        result.copy(limited=result.limited || seed.allowed.size>subset.size)
                    }
                }
            }){prompt->
                stage("Gemma 4 正在核對兩篇日記的共同詞…")
                if(feed==null)generate(prompt) else generateStream(prompt,feed.clock){}
            }.also {turn->
                if(feed!=null && turn.fromModel && turn.trail!=null)feed.publish(turn)
            }
        }
        if(spoken || (feed!=null && SpokenRecall.calendarFollow(text,prior))){
            SpokenRecall.direct(shelf,text,today,prior)?.let{return@withTimeout it}
        }
        val lookup:suspend (RecallQuery,Int)->Retrieval={spec,pass->
            val before=android.os.SystemClock.elapsedRealtime()
            stage(if(pass==1)"比對日期、字詞與語意…" else "正在重新核對第二次檢索…")
            withTimeout(45000) {
                HybridIndex(shelf.notes,memo){BgeEncoder(app)}.use {
                    it.search(spec.topic,spec.from,spec.through,limit=6,promptPrefix=pass==1,
                        scope=if(spec.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                        exclude=spec.exclude,restrict=spec.restrict)
                }
            }.also { result ->
                feed?.clock?.apply{
                    searchMs+=android.os.SystemClock.elapsedRealtime()-before
                    hybrid=hybrid || result.mode==IndexMode.HYBRID
                    embeddings+=result.computed
                }
            }
        }
        if(feed==null)RecallAgent.ask(text,today,prior,lookup){ prompt ->
            stage("Gemma 4 正在核對可引用的原句…")
            generate(prompt)
        }else RecallAgent.stream(text,today,prior,lookup,feed::publish,feed.prepare){prompt,push->
            stage("Gemma 4 正在逐條核對日記…")
            generateStream(prompt,feed.clock,push)
        }
    }

    /** A full digest on first open can overlap capture, never bypassed for retrieval. */
    suspend fun prepareProof(){
        try {ModelFile.verify(app)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){} // Every real call verifies again and reports failure.
    }

    private suspend fun generateStream(prompt:String,timing:StreamClock,push:suspend(String)->Unit):String =
        withTimeout(65000){
            val before=timing.elapsed()
            ModelFile.verify(app)
            timing.hashMs+=timing.elapsed()-before
            currentCoroutineContext().ensureActive()
            streamEngine.borrow {local->
                model=local
                try{
                    timing.loadMs+=local.startWithThreads(streamThreads)
                    currentCoroutineContext().ensureActive()
                    val result=local.streamText(prompt){delta->
                        currentCoroutineContext().ensureActive()
                        timing.chunks++
                        if(timing.firstTokenMs<0)timing.firstTokenMs=timing.elapsed()
                        push(delta)
                    }
                    timing.modelDoneMs=timing.elapsed()
                    result.text
                }finally{model=null}
            }
        }
    suspend fun generate(prompt:String):String = withTimeoutOrNull(65000) {
        ModelFile.verify(app)
        currentCoroutineContext().ensureActive()
        LocalModel(app,false).use { local ->
            model=local
            try {
                local.start()
                currentCoroutineContext().ensureActive()
                local.infer(prompt).text
            }finally{ model=null }
        }
    } ?: ""

    fun cancel(){model?.cancel()}
    fun clear(){cancel();memo.clear();detachStream()?.close()}
}
