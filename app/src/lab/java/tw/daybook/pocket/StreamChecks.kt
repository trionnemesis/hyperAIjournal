package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.*
import org.json.JSONObject

internal object StreamChecks {
    suspend fun run(app:Context,report:(String,JSONObject)->Unit)=coroutineScope {
        val engine=PhoneRecall(app)
        val voice=PhoneVoice(app)
        val session=StreamConversation(engine,voice)
        val day=StreamCases.day
        val shelf=StreamCases.memory(0)
        val prompt=StreamCases.phrase(0)
        try {
            session.prepare()
            for(mode in listOf("duringModel","afterStart","beforeAudio","betweenParts","whilePreparing")){
                val clock=StreamClock()
                var checks=0
                val before=elapsedRealtime()
                val limit=mode in setOf("duringModel","afterStart","whilePreparing")
                suspend fun current():MemoryShelf{
                    checks++
                    if((mode=="beforeAudio" && clock.firstVisibleMs>=0) || (mode=="betweenParts" && clock.onsetMs>=0))
                        return MemoryShelf(emptyList(),emptySet())
                    return shelf
                }
                var changed=false
                val job=launch(Dispatchers.IO){
                    try{
                        session.run(prompt,day,emptyList(),true,false,true,clock,::current,{},muted=true)
                    }catch(_:Vault.Changed){changed=true}
                }
                var cancelled=0L
                if(limit){
                    withTimeout(15000){
                        while(when(mode){
                            "duringModel" -> clock.firstTokenMs<0
                            "whilePreparing" -> clock.firstSynthesisMs<0
                            else -> clock.onsetMs<0
                        }){
                            check(job.isActive)
                            delay(5)
                        }
                    }
                    val at=elapsedRealtime()
                    job.cancel()
                    voice.interrupt()
                    engine.cancel()
                    withTimeout(10000){job.join()}
                    cancelled=elapsedRealtime()-at
                }else job.join()
                val early=mode=="beforeAudio" || mode=="duringModel" || mode=="whilePreparing"
                report("cut",JSONObject().put("case",mode).put("cancelMs",cancelled)
                    .put("stale",changed).put("began",clock.onsetMs>=0).put("wrote",clock.queuedMs>=0)
                    .put("prepared",clock.leadMs>=0).put("completed",clock.finishedMs>=0).put("cancelled",job.isCancelled)
                    .put("segments",clock.segments).put("checks",checks).put("elapsedMs",elapsedRealtime()-before))
                check(!job.isActive && (if(limit)job.isCancelled else changed) && clock.finishedMs<0)
                check(if(early)clock.queuedMs<0 else clock.onsetMs>=0)
                check(clock.segments<6)
            }
            val negative=StreamClock()
            val no=session.run("搭飛機去北極看極光",day,emptyList(),true,false,true,negative,
                {shelf},{},show={error("unrelated")},muted=true)
            check(no.answers.isEmpty() && negative.firstReadyMs<0 && negative.queuedMs<0)
            report("refusal",JSONObject().put("calls",no.calls).put("silent",true))
            val talk=StreamClock()
            val restored=session.run(prompt,day,emptyList(),true,false,true,talk,{shelf},{},muted=true)
            check(StreamCases.correct(0,restored) && talk.played>=talk.frames && talk.onsetMs>=0)
            report("restart",StreamCases.record(talk))
            val graph=HistoryProbe.shelf(day)
            val graphTime=StreamClock()
            val path=session.run("海港攝影和小路書店有什麼關聯？",day,emptyList(),true,true,true,graphTime,
                {graph},{},muted=true)
            check(path.trail?.via=="青鳥工作室" && path.fromModel && path.answers.size==2 && path.matches(graph))
            check(graphTime.chunks>0 && graphTime.segments>=4 && graphTime.played>=graphTime.frames)
            report("link",StreamCases.record(graphTime).put("valid",true).put("calls",path.calls))
            val directTime=StreamClock()
            val literal=session.run(VoiceProbe.samples.last(),day,emptyList(),true,false,true,directTime,
                {shelf},{},muted=true)
            check(literal.direct && literal.calls==0 && literal.answers.size==2 && directTime.played>=directTime.frames)
            report("simple",StreamCases.record(directTime).put("direct",true).put("calls",literal.calls))
        }finally{engine.clear();voice.detach().forEach{it.close()}}
    }
}
