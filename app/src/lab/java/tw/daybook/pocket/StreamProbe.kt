package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt
import kotlin.math.roundToInt

/** All audio is synthetic, hash pinned, delivered at zero track gain and measured on the device. */
internal object StreamProbe {
    val hashes=listOf(
        "40d39389b69cd745a8341b67d341c2e3baf4abc3fbfcd109f8456b88bb8609b3",
        "3753871103c5335aa37ce8156a6ead4a531476786ee6f7b57e00e6318765612d",
        "2b8278e361240f0d97e1de55160c01394c5b8f3def3ddcb4bd7c949a1bc76d5b",
        "305039f0c46430b1a3b26c0bc97765907d0f4ccb804d0e05eb9901061e10d365"
    )

    private fun input(app:Context,id:Int):ByteArray {
        val file=File(requireNotNull(app.getExternalFilesDir(null)),"stream-$id.wav")
        require(file.length() in 16044L..800044L)
        return file.readBytes().also {check(EncoderAssets.sha(it)==hashes[id])}
    }
    private suspend fun baseline(engine:PhoneRecall,voice:PhoneVoice,id:Int,time:StreamClock):RecallTurn{
        val shelf=StreamCases.memory(id)
        val turn=engine.ask(shelf,StreamCases.phrase(id),StreamCases.day,null,spoken=true)
        time.textDoneMs=time.elapsed()
        check(turn.matches(StreamCases.memory(id)))
        if(turn.answers.isEmpty())return turn
        val text=SpeechText.reply(turn)
        time.firstSynthesisMs=time.elapsed()
        val pcm=voice.render(text)
        try{
            time.firstReadyMs=time.elapsed()
            check(turn.matches(StreamCases.memory(id)))
            var sent=false
            voice.playParts({
                if(sent)null else {
                    sent=true
                    VoicedPart(turn,SpokenPart(0,text),pcm)
                }
            },time,true)
        } finally {pcm.fill(0)}
        time.finishedMs=time.elapsed()
        return turn
    }

    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit)=coroutineScope {
        val saf=mode=="saf60"
        val vault=if(saf)Vault(app) else null
        val folder=vault?.let{check(it.title==RecallFixtures.FOLDER);requireNotNull(it.tree)}
        val engine=PhoneRecall(app)
        val voice=PhoneVoice(app)
        val conversation=StreamConversation(engine,voice)
        val old=mode=="classic60"
        val cold=mode=="cold60"
        val overlap=mode=="capture60"
        val run=when(mode){
            "saf60"->listOf(0,2,0,3,0)
            "classic60"->listOf(0,1,2,3)
            "cold60","capture60"->listOf(0)
            "cross60"->listOf(1,0,1,0)
            else->listOf(0,1,2,3)
        }
        var preload=0L
        val start=elapsedRealtime()
        val preparing=async(Dispatchers.IO){
            if(old){voice.prepare();engine.prepareProof()}else conversation.prepare()
            elapsedRealtime()-start
        }
        try{
            if(!cold && !overlap)preload=preparing.await()
            for((round,id) in run.withIndex()){
                val bytes=input(app,id)
                val duration=(bytes.size-44)/32L
                if(overlap)delay(duration)
                var checks=0
                suspend fun current():MemoryShelf {
                    checks++
                    val expected=StreamCases.memory(id)
                    if(vault==null)return expected
                    val actual=vault.memory(requireNotNull(folder))
                    check(actual.notes.toSet()==expected.notes.toSet() && actual.skipped==0 &&
                        actual.excluded==2 && !actual.limited)
                    return actual
                }
                val since=if(cold)start else elapsedRealtime()
                val recognized=try{voice.reading(bytes)}finally{bytes.fill(0)}
                val asrMs=elapsedRealtime()-since
                val phrase=StreamCases.phrase(id)
                val raw=VoiceEval.edits(phrase,VoiceEval.plain(recognized.original))
                val corrected=VoiceEval.edits(phrase,VoiceEval.plain(recognized.draft))
                val segments=mutableListOf<SpokenPart>()
                val copy=mutableListOf<ShortArray>()
                val preview=mutableListOf<List<Citation>>()
                var minRms=Int.MAX_VALUE
                val timing=StreamClock()
                try{
                    val turn=if(old)baseline(engine,voice,id,timing) else
                        conversation.run(phrase,StreamCases.day,emptyList(),true,false,true,timing,::current,
                            {},show={preview.add(it.answers)},muted=true,probe={part,pcm->
                                segments.add(part)
                                minRms=minOf(minRms,sqrt(pcm.sumOf {it.toDouble()*it}/pcm.size).roundToInt())
                                if(mode=="stream60" && (id==0 || id==2))copy.add(pcm.copyOf())
                            })
                    val valid=StreamCases.correct(id,turn)
                    val lined=old || (preview.isNotEmpty() && preview.last()==turn.answers &&
                        preview.withIndex().all{(i,v)->v==turn.answers.take(i+1)})
                    val ordered=old || (segments==SpokenParts.forTurn(turn) && segments.size==timing.segments)
                    val row=StreamCases.record(timing).put("case",id).put("round",round)
                        .put("ids",StreamCases.ids(turn).joinToString(",")).put("valid",valid)
                        .put("calls",turn.calls).put("passes",turn.passes).put("model",turn.fromModel)
                        .put("direct",turn.direct).put("checks",checks).put("lines",lined)
                        .put("ordered",ordered).put("rmsFloor",if(minRms==Int.MAX_VALUE)-1 else minRms)
                        .put("saf",saf).put("asrMs",asrMs).put("clipMs",duration)
                        .put("errors",raw).put("draft",corrected).put("referenceUsed",corrected!=0)
                        .put("overallMs",if(timing.onsetMs>=0)timing.onsetMs+asrMs else -1)
                    if(round==0)preload=preparing.await()
                    row.put("preloadMs",if(round==0)preload else 0L)
                        .put("leadMs",timing.leadMs).put("usedLead",timing.usedLead)
                    if(copy.isNotEmpty() && timing.frames<=Dictation.MAX_SAMPLES*441/160){
                        val signal=ShortArray(timing.frames)
                        var off=0
                        for(part in copy){part.copyInto(signal,off);off+=part.size}
                        check(off==signal.size)
                        val wav=try{VoiceProbe.wav(signal)}finally{signal.fill(0)}
                        File(app.filesDir,"answer-$id.wav").writeBytes(wav)
                        row.put("sha256",EncoderAssets.sha(wav))
                    }
                    report("latency",row)
                    check(!turn.direct && valid && ordered && lined)
                    if(!old)check(timing.queuedMs>=timing.firstVisibleMs && timing.firstVisibleMs>=timing.firstRowMs)
                    if(turn.answers.isNotEmpty()){
                        check(timing.onsetMs>=timing.headMs && timing.headMs>=timing.queuedMs &&
                            timing.queuedMs>=timing.firstReadyMs && timing.played>=timing.frames && timing.frames>0)
                        if(!old)check(timing.chunks>0 && timing.hybrid && minRms>50 && timing.segments>=2)
                    }
                }finally{copy.forEach {it.fill(0)}}
            }
        }finally{
            preparing.cancelAndJoin()
            engine.clear()
            voice.detach().forEach {it.close()}
        }
    }
}
