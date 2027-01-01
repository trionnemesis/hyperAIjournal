package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.sqrt
import kotlin.math.roundToInt

/** Data comes from the fixed lab question and the two 0.4 reference notes only. */
internal object LatencyProbe {
    private val today=LocalDate.of(2027,1,1)
    private const val expected="2026-12-21的日記，傍晚沿著河堤慢跑四公里，流汗後心情輕鬆多了。2026-12-26的日記，我在河堤慢跑三公里，回到家比昨天早。"
    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit){
        val source=File(app.filesDir,"synthetic-question.wav")
        if(mode=="prompt50"){
            val pcm=MeloSynth(app).use{it.synthesize(VoiceProbe.samples.last())}
            val bytes=try{VoiceProbe.wav(pcm)}finally{pcm.fill(0)}
            source.writeBytes(bytes)
            report("prompt",JSONObject().put("sha256",EncoderAssets.sha(bytes))
                .put("bytes",bytes.size).put("question",VoiceProbe.samples.last()))
            return
        }
        val pinned=File(requireNotNull(app.getExternalFilesDir(null)),"benchmark-question.wav")
        check(pinned.length()==82148L)
        val wav=pinned.readBytes()
        check(EncoderAssets.sha(wav)=="f5ffe270f8d10d56ba4882737e8fd71c80b449a6a927d6c8e2e971008e47de8d")
        val saf=mode=="saf50"
        val vault=if(saf)Vault(app) else null
        val folder=vault?.let {
            check(it.title==RecallFixtures.FOLDER)
            requireNotNull(it.tree)
        }
        val seed=VoiceProfile.memory(today)
        suspend fun snapshot():MemoryShelf{
            if(vault==null)return VoiceProfile.memory(today)
            val current=vault.memory(requireNotNull(folder))
            check(current.notes.toSet()==seed.notes.toSet() && current.excluded==2 &&
                current.skipped==0 && !current.limited)
            return current
        }
        val hot=mode=="warm" || saf
        val rounds=when{ saf->5;hot->8;else->1 }
        val voice=PhoneVoice(app)
        val engine=PhoneRecall(app)
        val setup=elapsedRealtime()
        try{
            if(hot)voice.prepare()
            report("setup",JSONObject().put("preloadMs",elapsedRealtime()-setup).put("warm",hot)
                .put("sha256",EncoderAssets.sha(wav)))
            repeat(rounds){i->
                val before=elapsedRealtime()
                val transcript=coroutineScope {
                    if(!hot)launch(Dispatchers.IO){voice.prepareOutput()}
                    voice.recognize(wav)
                }
                val decoded=elapsedRealtime()
                val shelf=snapshot()
                val turn=engine.ask(shelf,transcript,today,null,spoken=true)
                check(turn.matches(snapshot()))
                val chosen=elapsedRealtime()
                report("heard",JSONObject().put("case",i).put("question",transcript)
                    .put("direct",turn.direct).put("calls",turn.calls).put("passages",turn.answers.size))
                check(turn.direct && turn.calls==0 && turn.answers.size==2)
                check(turn.query.from==today.minusDays(11) && turn.query.through==today.minusDays(5))
                check(turn.matches(snapshot()))
                val text=SpeechText.reply(turn)
                check(text==expected)
                val pcm=voice.render(text)
                try{
                    val ready=elapsedRealtime()
                    val valid=turn.matches(snapshot())
                    val gated=elapsedRealtime()
                    val rms=sqrt(pcm.sumOf {it.toDouble()*it}/pcm.size).roundToInt()
                    check(valid && rms>50 && pcm.size in 441000..882000)
                    val play=hot && i==rounds-1
                    var queued=0L
                    val advances=if(play)voice.play(pcm,muted=true){queued=elapsedRealtime()-before} else 0
                    if(play)check(advances>=pcm.size)
                    val receipt=JSONObject().put("case",i).put("asrMs",decoded-before)
                        .put("recallMs",chosen-decoded).put("synthesisMs",ready-chosen)
                        .put("elapsedMs",ready-before).put("gatedMs",gated-before)
                        .put("saf",saf).put("queuedMs",queued).put("reference",text).put("rms",rms).put("frames",pcm.size).put("played",advances)
                    if(play || !hot){
                        val proof=VoiceProbe.wav(pcm)
                        File(app.filesDir,"benchmark-reply.wav").writeBytes(proof)
                        receipt.put("sha256",EncoderAssets.sha(proof))
                    }
                    report("ready",receipt)
                }finally{pcm.fill(0)}
            }
        }finally{
            engine.clear()
            voice.detach().forEach {it.close()}
            wav.fill(0)
        }
    }
}
