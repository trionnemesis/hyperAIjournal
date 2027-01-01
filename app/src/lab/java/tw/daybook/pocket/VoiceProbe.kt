package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.*

/** Only generated, hardcoded sentences. No microphone, vault files or external utterances. */
internal object VoiceProbe {
    val samples=listOf("今天去公園散步。","上週的河堤慢跑。","傍晚沿著河堤慢跑四公里，回家前買了牛奶。","上個星期，我有去慢跑嗎？")
    // 44.1 kHz -> 16 kHz for synthetic loopback only. Use 160 phases of a low-pass filter.
    private val filter by lazy {
        Array(160){phase->
            val c=2*7350.0/MeloSynth.RATE
            val table=DoubleArray(65){i->
                val d=i-32-phase/160.0
                val sinc=if(d==0.0)c else sin(PI*c*d)/(PI*d)
                sinc*(.5-.5*cos(2*PI*i/64))
            }
            val gain=table.sum()
            DoubleArray(table.size){table[it]/gain}
        }
    }
    fun wav(samples:ShortArray):ByteArray {
        val count=samples.size*Dictation.RATE.toLong()/MeloSynth.RATE
        require(count in (Dictation.RATE/2).toLong()..Dictation.MAX_SAMPLES.toLong())
        val pcm=ShortArray(count.toInt()){i->
            val start=i*441/160-32
            val kernel=filter[i*441%160]
            var sum=0.0
            for(k in kernel.indices)if(start+k in samples.indices)sum+=samples[start+k]*kernel[k]
            sum.roundToInt().coerceIn(-32768,32767).toShort()
        }
        return try {Dictation.wave(pcm,pcm.size)}finally{pcm.fill(0)}
    }
    private suspend fun synth(app:Context,voice:PhoneVoice,text:String,id:Int,play:Boolean,
                              report:(String,JSONObject)->Unit):ByteArray {
        val before=elapsedRealtime()
        val tts=MeloSynth(app)
        val start=elapsedRealtime()
        val pcm=tts.use {it.synthesize(text)}
        try{
            val took=elapsedRealtime()-start
            val rms=sqrt(pcm.sumOf {it.toDouble()*it}/pcm.size)
            val frames=if(play)voice.play(pcm,muted=true) else 0
            report("synthesis",JSONObject().put("case",id).put("loadMs",start-before).put("synthesisMs",took)
                .put("frames",pcm.size).put("clipMs",pcm.size*1000L/MeloSynth.RATE)
                .put("rms",rms.roundToInt()).put("mutedFrames",frames))
            check(rms>50 && (if(play)frames>=pcm.size else frames==0))
            return wav(pcm)
        }finally{pcm.fill(0)}
    }
    private suspend fun recognize(voice:PhoneVoice,wav:ByteArray,i:Int,report:(String,JSONObject)->Unit):String {
        val started=elapsedRealtime()
        val text=try{voice.recognize(wav)}finally{wav.fill(0)}
        report("asr",JSONObject().put("case",i).put("elapsedMs",elapsedRealtime()-started).put("recognized",text))
        return text
    }
    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit){
        val voice=PhoneVoice(app)
        if(mode=="interrupt"){
            val audio=ShortArray(MeloSynth.RATE*3)
            try{
                val start=elapsedRealtime()
                val stopped=withTimeoutOrNull(450){voice.play(audio,muted=true)}==null
                voice.interrupt()
                val duration=elapsedRealtime()-start
                val restarted=voice.play(ShortArray(MeloSynth.RATE/2),muted=true)
                val gate=RecallFixtures.synthetic(LocalDate.now()).first()
                val hit=RecallHit(gate,gate.summary,false,null,true,true,1f)
                val turn=RecallTurn("測試",RecallQuery("",null,gate.day),listOf(Citation(hit,gate.summary)),true,1,1,"")
                var blocked=false
                try{voice.speak(turn,muted=true){throw Vault.Changed()}}catch(_:Vault.Changed){blocked=true}
                report("interrupt",JSONObject().put("stopped",stopped).put("cancelMs",duration)
                    .put("reopenedFrames",restarted).put("preflightBlocked",blocked))
                check(stopped && duration<2500 && restarted>=MeloSynth.RATE/2 && blocked)
            }finally{audio.fill(0)}
            return
        }
        if(mode=="tts"){
            val expected=listOf(listOf("公園","散步"),listOf("河堤","慢跑"),
                listOf("慢跑","四公里","牛奶"),listOf("星期","慢跑"))
            var matches=0
            for((i,s) in samples.withIndex()){
                val wave=synth(app,voice,s,i,i==0,report)
                val decoded=recognize(voice,wave,i,report)
                matches+=expected[i].count {it in decoded}
            }
            val total=expected.sumOf {it.size}
            report("keywords",JSONObject().put("matches",matches).put("total",total))
            check(matches>=8)
            return
        }
        val today=LocalDate.now()
        val fixture=RecallFixtures.vault(today)
        val shelf=MemoryShelf.read(fixture.map {it.first.filename}){name->
            val (entry,draft)=fixture.single{it.first.filename==name}
            entry.markdown(draft,true).toByteArray()
        }
        val spoken=recognize(voice,synth(app,voice,samples[3],0,false,report),0,report)
        val complete=Regex("上個星期|上星期|上週|上周").containsMatchIn(spoken) && "慢跑" in spoken
        val reviewed=if(complete)spoken else samples[3]
        report("review",JSONObject().put("neededCorrection",!complete).put("submitted",reviewed))
        val start=elapsedRealtime()
        val recall=PhoneRecall(app)
        val turn=try{recall.ask(shelf,reviewed,today,null)}finally{recall.clear()}
        val ids=turn.answers.map {a->fixture.indexOfFirst {it.first.id==a.hit.note.id}}
        report("grounded",JSONObject().put("ids",ids.joinToString(",")).put("elapsedMs",elapsedRealtime()-start)
            .put("generated",turn.fromModel).put("passes",turn.passes).put("calls",turn.calls))
        check(turn.fromModel && turn.answers.isNotEmpty() && ids.all{it in listOf(0,5)})
        val answer=SpeechText.reply(turn)
        check("RawOnly" !in answer && "週末" !in answer && "慢跑" in answer)
        val playback=synth(app,voice,answer,1,true,report)
        // This activity only accepts a probe name. This PCM comes exclusively from the
        // hardcoded synthetic shelf above, never a microphone or a linked vault.
        File(app.filesDir,"synthetic-reply.wav").writeBytes(playback)
        report("signal",JSONObject().put("reference",SpeechText.normalize(answer))
            .put("sha256",EncoderAssets.sha(playback)))
        val readback=recognize(voice,playback,1,report)
        // Keep exact keyword errors measurable separately from the required date +
        // distance and complete playback. The host also checks CER on these same bytes.
        val exact="慢跑" in readback && "公里" in readback
        report("echo",JSONObject().put("keywordMatch",exact))
        val date=SpeechText.normalize(turn.answers.first().hit.note.day.toString())
        check("日記" in readback && "公里" in readback && date in readback)
    }
}
