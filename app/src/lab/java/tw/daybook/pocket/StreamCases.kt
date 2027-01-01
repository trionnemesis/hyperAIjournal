package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** Fixed synthetic questions. The speaker replays only if a person explicitly asks in the lab. */
internal object StreamCases {
    val day:LocalDate=LocalDate.of(2027,1,1)
    val questions=listOf("上週兩次跑步的距離有什麼不同？","最近的睡眠和精神有什麼變化？",
        "上週我怎麼照顧生病的寵物？","上週拍了哪些風景？")
    fun memory(id:Int)=if(id==1)MemoryShelf(RecallFixtures.synthetic(day),emptySet())
        else VoiceProfile.memory(day)
    fun phrase(id:Int)=VoiceEval.plain(questions[id])
    fun ids(turn:RecallTurn)=turn.answers.map {it.hit.note.id.toString().take(8).takeLast(4).toInt(16)}
    fun correct(id:Int,turn:RecallTurn):Boolean {
        if(!turn.fromModel || turn.direct || turn.trail!=null || turn.calls !in 1..2 ||
            !turn.matches(memory(id)) || turn.answers.any { it.quote!=it.hit.note.summary ||
                it.hit.plan || !turn.query.permits(it.hit) || "RawOnly" in it.quote })return false
        val keys=ids(turn)
        if(keys.isEmpty() || keys.size!=keys.toSet().size)return false
        if(id!=1 && (turn.query.from!=day.minusDays(11) || turn.query.through!=day.minusDays(5)))return false
        return when(id){
            0->keys.sorted()==listOf(0,5)
            1->keys.all {it in listOf(0,13,14)} && 14 in keys && keys.size>=2
            2->keys==listOf(1)
            3->keys==listOf(2)
            else->false
        }
    }
    suspend fun waveform(app:Context,report:(String,JSONObject)->Unit){
        MeloSynth(app).use {voice->
            for((id,text) in questions.withIndex()){
                val pcm=voice.synthesize(text)
                val bytes=try{VoiceProbe.wav(pcm)}finally{pcm.fill(0)}
                File(app.filesDir,"stream-$id.wav").writeBytes(bytes)
                report("fixture",JSONObject().put("case",id).put("bytes",bytes.size)
                    .put("sha256",EncoderAssets.sha(bytes)))
            }
        }
    }
    suspend fun rank(app:Context,report:(String,JSONObject)->Unit){
        val recall=PhoneRecall(app)
        val voice=PhoneVoice(app)
        try{
            val before=elapsedRealtime()
            recall.prepareProof()
            report("proof",JSONObject().put("elapsedMs",elapsedRealtime()-before))
            val extra=listOf("兩次通勤的時間有什麼不同","我出國滑雪的距離有什麼變化")
            for((id,q) in (questions+RecallFixtures.absent+extra).withIndex()){
                val graph=false
                val shelf=memory(if(id>=questions.size+RecallFixtures.absent.size)1 else id)
                val clock=StreamClock()
                var shown=0
                val result=StreamConversation(recall,voice).run(VoiceEval.plain(q),day,emptyList(),true,
                    graph,false,clock,{shelf},{},{shown=it.answers.size})
                val valid=if(id in questions.indices)correct(id,result) else result.answers.isEmpty()
                report("choice",record(clock).put("case",id).put("ids",ids(result).joinToString(","))
                    .put("shown",shown).put("calls",result.calls).put("direct",result.direct)
                    .put("model",result.fromModel).put("passes",result.passes)
                    .put("valid",valid))
                check(valid && !result.direct && shown==result.answers.size && clock.queuedMs<0)
            }
        }finally{recall.clear();voice.detach().forEach{it.close()}}
    }
    fun record(t:StreamClock)=JSONObject().put("lookupMs",t.searchMs).put("hybrid",t.hybrid)
        .put("computed",t.embeddings).put("hashMs",t.hashMs).put("loadMs",t.loadMs)
        .put("tokenMs",t.firstTokenMs).put("chunks",t.chunks)
        .put("rowMs",t.firstRowMs).put("rowChunk",t.firstRowChunk)
        .put("visibleMs",t.firstVisibleMs).put("modelDoneMs",t.modelDoneMs).put("textDoneMs",t.textDoneMs)
        .put("synthStartMs",t.firstSynthesisMs).put("readyMs",t.firstReadyMs).put("queuedMs",t.queuedMs)
        .put("headMs",t.headMs).put("onsetMs",t.onsetMs).put("onsetFrame",t.onsetFrame)
        .put("segments",t.segments).put("frames",t.frames).put("played",t.played)
        .put("starvation",t.starvation).put("lastWriteMs",t.finalWriteMs)
        .put("underruns",t.underruns).put("finishedMs",t.finishedMs)
}
