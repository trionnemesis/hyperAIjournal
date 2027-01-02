package tw.daybook.pocket

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.*
import android.os.SystemClock.elapsedRealtime
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

class RagProbeActivity:Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val label=TextView(this).apply { gravity=Gravity.CENTER; textSize=20f }
        setContentView(label)
        val output=File(filesDir,"rag.jsonl").apply {writeText("")}
        val power=getSystemService(PowerManager::class.java)
        fun step(stage:String,fields:JSONObject=JSONObject()) {
            output.appendText(fields.put("stage",stage).put("thermal",power.currentThermalStatus)
                .put("pssKiB",Debug.getPss()).toString()+"\n")
            runOnUiThread {label.text=getString(R.string.lab_stage,stage)}
        }
        val mode=intent.getStringExtra("mode") ?: "vectors"
        scope.launch {
            try {
                check(checkSelfPermission(Manifest.permission.INTERNET)==PackageManager.PERMISSION_DENIED)
                check(checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)==PackageManager.PERMISSION_DENIED)
                val cards=setOf("save90","edit90","forget90","verify90")
                val history=setOf("graph","archive","mseed","month","mstored","mdue","mfinished")
                check(mode in cards || mode in history || mode in setOf("live190","live180","live170","bench160","live160","live150","live140","live130","live120","pocket110","adaptive100","personal80","vectors","rank","talk","stress","seed","week","stored","due","finished","tts","voice","interrupt","profile","prompt50","cold","warm","dev50","test50","extra50","preflight","saf50","wave60","rank60","talk60","cancel60","tune60","stream60","classic60","cold60","cross60","capture60","saf60","study60","compact60"))
                val uid=android.os.Process.myUid()
                val startTx=TrafficStats.getUidTxBytes(uid)
                val startRx=TrafficStats.getUidRxBytes(uid)
                step("NO_INTERNET",JSONObject().put("mode",mode))
                withTimeout(200000) {
                    when(mode) {
                        in cards -> CardProbe.run(applicationContext,mode,::step)
                        "bench160" -> IntentBenchmark.measure(applicationContext,::step)
                        "live180","live170","live160","live150","live140","live130" -> {
                            LiveAgentProbe.run(applicationContext,::step)
                            ConsentProbe.run(applicationContext,::step)
                            if(mode!="live130")SkillProbe.run(applicationContext,::step)
                            if(mode in setOf("live150","live160","live170","live180"))HarnessProbe.run(applicationContext,::step)
                            if(mode in setOf("live160","live170","live180"))RoutingProbe.run(applicationContext,::step)
                            if(mode=="live170" || mode=="live180")WorkflowProbe.run(applicationContext,::step)
                            if(mode=="live180")IntelligenceProbe.run(applicationContext,::step)
                        }
                        "live190" -> VocabularyProbe.run(applicationContext,::step)
                        "live120" -> LiveAgentProbe.run(applicationContext,::step)
                        "pocket110" -> PocketProbe.run(applicationContext,::step)
                        "adaptive100" -> AdaptiveProbe.run(applicationContext,::step)
                        "personal80" -> PersonalProbe.run(applicationContext,::step)
                        "wave60" -> StreamCases.waveform(applicationContext,::step)
                        "compact60" -> StreamStudy.run(applicationContext,::step,true)
                        "study60" -> StreamStudy.run(applicationContext,::step)
                        "stream60","classic60","cold60","cross60","capture60","saf60" -> StreamProbe.run(applicationContext,mode,::step)
                        "tune60" -> StreamTuning.run(applicationContext,::step)
                        "cancel60" -> StreamChecks.run(applicationContext,::step)
                        "talk60" -> RecallProbe.talk(applicationContext,::step,true)
                        "rank60" -> StreamCases.rank(applicationContext,::step)
                        "dev50","test50","extra50" -> FleursProbe.run(applicationContext,mode,::step)
                        "preflight" -> VoiceCases.preflight(applicationContext,::step)
                        "profile" -> VoiceProfile.run(applicationContext,::step)
                        "prompt50","cold","warm","saf50" -> LatencyProbe.run(applicationContext,mode,::step)
                        "vectors" -> vectors(::step)
                        "rank","stress" -> RecallProbe.rank(applicationContext,::step,mode=="stress")
                        "talk" -> RecallProbe.talk(applicationContext,::step)
                        "tts","voice","interrupt" -> VoiceProbe.run(applicationContext,mode,::step)
                        in history -> HistoryProbe.run(applicationContext,mode,::step)
                        else -> WeekProbe.run(applicationContext,mode,::step)
                    }
                }
                val tx=TrafficStats.getUidTxBytes(uid)
                val rx=TrafficStats.getUidRxBytes(uid)
                check(listOf(startTx,startRx,tx,rx).all{it>=0})
                step("network",JSONObject().put("tx",tx-startTx).put("rx",rx-startRx))
                check(tx==startTx && rx==startRx)
                step("PASS")
            }catch(e:Throwable) {
                if(isActive) step("FAIL",JSONObject().put("type",e.javaClass.simpleName)
                    .put("at",e.stackTrace.take(5).joinToString { it.className+"."+it.methodName+":"+it.lineNumber }))
            }
        }
    }

    private suspend fun vectors(report:(String,JSONObject)->Unit) {
        val start=elapsedRealtime()
        val day=LocalDate.now()
        val notes=RecallFixtures.synthetic(day)
        val lexical=NoteSearch(notes)
        BgeEncoder(applicationContext).use { engine ->
            report("encoder",JSONObject().put("loadMs",elapsedRealtime()-start).put("hans",engine.hasSimplifier))
            val begin=elapsedRealtime()
            val matrix=notes.map { currentCoroutineContext().ensureActive();engine.encode(it.summary) }
            check(matrix.size==18 && matrix.all { it.size==512 && Vectors.cosine(it,it)>.999f })
            report("matrix",JSONObject().put("rows",matrix.size).put("dims",matrix.first().size)
                .put("elapsedMs",elapsedRealtime()-begin))
            (RecallFixtures.core.map {it.query}+RecallFixtures.absent).forEachIndexed { index,q->
                currentCoroutineContext().ensureActive()
                val row=JSONObject().put("id",index)
                val before=elapsedRealtime()
                for((name,prefix) in listOf("raw" to "", "prefix" to "为这个句子生成表示以用于检索相关文章：")) {
                    val v=engine.encode(prefix+q)
                    val scores=matrix.map { Vectors.cosine(it,v) }
                    val top=scores.indices.sortedByDescending { scores[it] }
                    row.put(name+"Rank",top.indexOf(index)+1).put(name+"First",top.first())
                        .put(name+"Score",scores[top.first()]).put(name+"Second",scores[top[1]])
                }
                val elapsed=elapsedRealtime()-before
                val byText=lexical.find(q)
                row.put("lexRank",if(index>=notes.size)0 else byText.indexOf(notes[index])+1)
                report("sample",row.put("elapsedMs",elapsed))
            }
        }
    }
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}
