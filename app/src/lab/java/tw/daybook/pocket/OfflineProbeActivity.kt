package tw.daybook.pocket

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.net.TrafficStats
import android.os.Process
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** This DUMP-only lab component has no network permission. It only accepts pinned synthetic fixtures. */
class OfflineProbeActivity: Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val fixtures=mapOf(
        "river" to "b7ae02b8dc9264275565f0eab6dbf8dedb6e7bffaf0a7bfc7c734c0b4625285f",
        "plan" to "92c0b3ce86918b0e33941c3d463676276150684a0e59996ba7f606f0f75b204c",
        "change" to "a3520d0867adef8efd951a5491abfd35f5745eb95e517da5d11de6d207a2e3ea",
        "park" to "9b415dee40902836820e8cf4232bbe8cd1eed63c59e0354facc97a8e146898b8",
        "rain" to "73225c8ce991ac2d184ae40a7c100703e7242660a25e357d1a311b305eaa3acb",
        "weekend" to "d93b382d868ff7e3ab2a38ee5a804e6de5e30d02448d9c197990e609bbd1c3b4"
    )
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val label=TextView(this).apply { gravity=android.view.Gravity.CENTER; textSize=20f }
        setContentView(label)
        val log=File(filesDir,"offline.jsonl").apply { writeText("") }
        val power=getSystemService(PowerManager::class.java)
        fun progress(stage:String, fields:JSONObject=JSONObject()) {
            log.appendText(fields.put("stage",stage).put("thermal",power.currentThermalStatus)
                .put("pssKiB", Debug.getPss()).toString()+"\n")
            runOnUiThread { label.text=getString(R.string.lab_stage,stage) }
        }
        val dir=requireNotNull(getExternalFilesDir(null))
        if(intent.getBooleanExtra("prepare",false)) { progress("READY"); return }
        scope.launch {
            try {
                check(checkSelfPermission(Manifest.permission.INTERNET)==PackageManager.PERMISSION_DENIED)
                progress("NO_INTERNET")
                val mode=intent.getStringExtra("vaultMode")
                if(mode!=null) {
                    MemoryProbe.verify(applicationContext,mode,::progress)
                    progress("PASS")
                    return@launch
                }
                ModelFile.verify(applicationContext)
                val outputs=mutableMapOf<String,String>()
                val uid=Process.myUid()
                val tx=TrafficStats.getUidTxBytes(uid)
                val rx=TrafficStats.getUidRxBytes(uid)
                suspend fun clips(block:suspend(String,ByteArray,Int)->Unit){
                    for((id,hash) in fixtures){
                        ensureActive()
                        check(power.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE)
                        val file=File(dir,"$id.pcm")
                        require(file.length() in 32000..800000L)
                        val bytes=file.readBytes()
                        val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                        check(digest==hash)
                        val samples=ShortArray(bytes.size/2)
                        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                        val wav=Dictation.wave(samples,samples.size)
                        try{block(id,wav,samples.size/16)}
                        finally{wav.fill(0);samples.fill(0);bytes.fill(0)}
                    }
                }
                // Compare the same fixed signals, one reusable recognition session.
                val voice=PhoneVoice(applicationContext)
                clips {id,wav,ms->
                    val before=elapsedRealtime()
                    val result=voice.reading(wav)
                    progress("questionAsr",JSONObject().put("case",id).put("clipMs",ms)
                        .put("asrMs",elapsedRealtime()-before).put("transcript",result.draft)
                        .put("original",result.original).put("recovered",result.recovered))
                }
                voice.detach().forEach {it.close()}
                LocalModel(applicationContext,false,true).use { model ->
                    progress("audioEngine",JSONObject().put("loadMs",model.start()))
                    clips {id,wav,ms->
                        val before=elapsedRealtime()
                        val transcript=Dictation.append("",model.transcribe(wav))
                        outputs[id]=transcript
                        progress(id,JSONObject().put("clipMs",ms)
                            .put("asrMs",elapsedRealtime()-before).put("transcript",transcript))
                    }
                }
                LocalModel(applicationContext,false).use { model ->
                    val before=elapsedRealtime()
                    val edited=outputs.getValue("change")
                    val draft=model.summarize(edited){}
                    progress("fromAudio",JSONObject().put("summary",draft.summary).put("plan",draft.plan).put("elapsedMs",elapsedRealtime()-before))
                }
                val out=TrafficStats.getUidTxBytes(uid)
                val incoming=TrafficStats.getUidRxBytes(uid)
                val measured=listOf(tx,rx,out,incoming).all {it>=0}
                progress("network",JSONObject().put("measured",measured)
                    .put("tx",if(measured) out-tx else -1).put("rx",if(measured) incoming-rx else -1))
                if(measured) check(out==tx && incoming==rx)
                progress("PASS")
            } catch(e:Exception) {
                if (isActive) progress("FAIL",JSONObject().put("error",e.javaClass.simpleName)
                    .put("at",e.stackTrace.take(4).joinToString { it.className+"."+it.methodName+":"+it.lineNumber }))
            }
        }
    }
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}
