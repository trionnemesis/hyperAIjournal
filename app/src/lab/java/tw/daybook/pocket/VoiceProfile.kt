package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import ai.onnxruntime.OrtSession.SessionOptions.OptLevel
import java.time.LocalDate
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object VoiceProfile {
    fun memory(today:LocalDate):MemoryShelf {
        val rows=RecallFixtures.vault(today).associate {(n,d)->n.filename to n.markdown(d,true).toByteArray()}
        return MemoryShelf.read(rows.keys){rows[it]}
    }
    suspend fun run(app:Context,report:(String,JSONObject)->Unit){
        val today=LocalDate.of(2027,1,1)
        val both=requireNotNull(SpokenRecall.direct(memory(today),VoiceProbe.samples.last(),today,null))
        check(both.answers.size==2 && both.direct)
        val text=SpeechText.reply(both)
        check("四公里" in text && "三公里" in text)
        val trials=listOf(2 to OptLevel.NO_OPT, 3 to OptLevel.NO_OPT, 4 to OptLevel.NO_OPT,
            2 to OptLevel.ALL_OPT, 3 to OptLevel.ALL_OPT, 4 to OptLevel.ALL_OPT)
        for((threads,optimization) in trials){
            val before=elapsedRealtime()
            MeloSynth(app,threads,optimization).use {engine->
                val load=elapsedRealtime()-before
                for(parallel in listOf(false,true,true,false)){
                    currentCoroutineContext().ensureActive()
                    val start=elapsedRealtime()
                    val data=engine.synthesize(text,parallel)
                    try{
                        val elapsed=elapsedRealtime()-start
                        check(data.size in 441000..882000 && data.any{it>1000})
                        report("timing",JSONObject().put("threads",threads).put("level",optimization.name)
                            .put("parallel",parallel).put("loadMs",load).put("elapsedMs",elapsed)
                            .put("durationMs",data.size*1000L/MeloSynth.RATE))
                    }finally{data.fill(0)}
                }
            }
        }
    }
}
