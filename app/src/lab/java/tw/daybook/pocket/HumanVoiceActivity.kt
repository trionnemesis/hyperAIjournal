package tw.daybook.pocket

import android.Manifest
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Bundle
import android.os.SystemClock.elapsedRealtime
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import kotlinx.coroutines.*

/** Lab only. USB can open the page, never record, accept, speak or mark it heard. */
class HumanVoiceActivity:BookActivity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val engine by lazy {PhoneRecall(applicationContext)}
    private val voice by lazy {PhoneVoice(applicationContext)}
    private var running:Job?=null
    private var preparing:Job?=null
    private var recorder:OfflineMic?=null
    private var started=false
    private var id=0
    private var attempts=0
    private var active=false
    private var rawErrors=0
    private var draftErrors=0
    private var recovered=false
    private var manuallyEdited=false
    private var clipMs=0L
    private var captureTail=0L
    private var asrMs=0L
    private var timing:StreamClock?=null
    private var citations=0
    private var calls=0
    private var proof:Job?=null
    private var tx=0L
    private var rx=0L
    private val uid get()=android.os.Process.myUid()
    private val prompt get()=StreamCases.questions[id]
    private val target get()=VoiceEval.plain(prompt)
    private val report get()=File(filesDir,"human60.jsonl")
    private lateinit var pane:LinearLayout
    private lateinit var title:TextView
    private lateinit var query:TextView
    private lateinit var notice:TextView
    private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        ready(if(ok)"已取得權限。準備好再按「開始口述」。" else "沒有開啟麥克風，尚未收音。")
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        check(checkSelfPermission(Manifest.permission.INTERNET)!=PackageManager.PERMISSION_GRANTED)
        check(checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)!=PackageManager.PERMISSION_GRANTED)
        tx=TrafficStats.getUidTxBytes(uid)
        rx=TrafficStats.getUidRxBytes(uid)
        check(tx>=0 && rx>=0)
        proof=scope.launch(Dispatchers.IO){engine.prepareProof()}
        val stack=body()
        stack.add(label("拾日   /   0.6.0    ·    串流首音",14,teal,true),top=25)
        title=label("",24,dark,true)
        stack.add(title,top=6)
        val top=card()
        top.add(label("請照著這一句說",14,teal))
        query=label("",22,dark,true)
        top.add(query,top=10)
        stack.add(top,top=18)
        notice=label("",15,dark)
        stack.add(notice,top=14)
        pane=Column()
        stack.add(pane,top=10)
        stack.add(label("虛構日記　·　不連網　·　不寫入 Obsidian",13,teal,true),top=18)
        stack.add(label("錄音最多 25 秒。錄音與文字只在記憶體處理。確認聽感後，只留下耗時、字數差異和操作結果供 USB 讀取。",13,muted),top=7)
        stack.add(link("離開測試"){finish()},top=8)
        ready()
        scope.launch {
            delay(300000)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    private fun canRecord()=checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
    private fun ready(message:String=""){
        timing=null
        title.text=getString(R.string.trial_heading,id+1)
        query.text=prompt
        notice.text=message.ifEmpty {if(canRecord())"按下開始，再唸出上方問句。" else "先允許這次使用麥克風。授權後仍需手動開始。"}
        pane.removeAllViews()
        pane.add(button(if(canRecord())"開始口述" else "允許使用麥克風"){
            if(!active && started && hasWindowFocus()){
                if(canRecord())capture() else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        })
        scroll.scrollTo(0,0)
    }
    private fun task(block:suspend ()->Unit){
        if(active || !started || !hasWindowFocus())return
        active=true
        running=scope.launch {
            try{block()}
            catch(_:CancellationException){if(!isFinishing)ready("已停止。沒有送出或儲存錄音。")}
            catch(_:Exception){if(!isFinishing)ready("未完成辨識或播放。請確認音訊裝置後再試一次。")}
            catch(_:LinkageError){ready("無法載入離線語音模型。")}
            finally{recorder=null;active=false}
        }
    }
    private fun capture()=task {
        attempts++
        val mic=OfflineMic()
        recorder=mic
        preparing?.cancel()
        preparing=scope.launch {StreamConversation(engine,voice).prepare()}
        pane.removeAllViews()
        notice.text=getString(R.string.voice_listening,0)
        var stopped=0L
        pane.add(button("停止並辨識",clay){
            if(stopped==0L){stopped=elapsedRealtime();mic.finish()}
        })
        val read=withContext(Dispatchers.IO){
            val bytes=mic.capture(applicationContext){s,_->
                notice.post{if(recorder===mic)notice.text=getString(R.string.voice_listening,s)}
            }
            try{
                val begin=elapsedRealtime()
                withContext(Dispatchers.Main){
                    recorder=null
                    captureTail=if(stopped in 1..begin)begin-stopped else 0L
                    pane.removeAllViews()
                    notice.text=getString(R.string.voice_decoding)
                }
                clipMs=(bytes.size-44)/32L
                voice.reading(bytes).also {asrMs=elapsedRealtime()-begin}
            }finally{bytes.fill(0)}
        }
        rawErrors=VoiceEval.edits(target,VoiceEval.plain(read.original))
        draftErrors=VoiceEval.edits(target,VoiceEval.plain(read.draft))
        recovered=read.recovered
        notice.text=when{
            recovered->"有音節不確定，請核對後再送出。"
            draftErrors==0->"與題目相符。請確認後送出。"
            else->"和題目有差異。請修正下方文字或重新口述。"
        }
        val review=card()
        if(read.changed)review.add(label("原辨識　"+read.original,14,muted),top=2)
        val entry=field(read.draft,"請核對",1){}.apply {
            filters=arrayOf(android.text.InputFilter.LengthFilter(160))
        }
        review.add(entry,top=5)
        pane.add(review)
        pane.add(label("確認後將從耳機或喇叭播放虛構日記。請確認目前的輸出裝置與環境。",13,muted),top=7)
        pane.add(button("確認並分段朗讀"){
            val text=entry.text.toString().trim()
            if(VoiceEval.plain(text)!=target){
                notice.text="僅測試上方固定問句，請校對後再送出。"
            }else{
                manuallyEdited=text!=read.draft
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(root.windowToken,0)
                answer()
            }
        },top=8)
        pane.add(link("重新口述"){ready()})
    }
    private fun answer()=task {
        val c=StreamClock()
        timing=c
        pane.removeAllViews()
        notice.text=getString(R.string.chat_lookup)
        val preview=Column()
        pane.add(secondary("停止回答與朗讀"){interrupt()})
        pane.add(preview,top=6)
        scroll.scrollTo(0,0)
        val trial=id
        val voiceTurn=StreamConversation(engine,voice)
        val result=voiceTurn.run(target,StreamCases.day,emptyList(),true,false,true,c,
            snapshot={StreamCases.memory(trial)},
            foreground={
                withContext(Dispatchers.Main.immediate){
                    if(isFinishing || !started || !hasWindowFocus() || trial!=id)throw CancellationException()
                }
            },
            show={turn->
                check(turn.fromModel && !turn.direct)
                val allowed=if(trial==0)setOf(0,5) else setOf(0,13,14)
                check(StreamCases.ids(turn).all {it in allowed})
                withContext(Dispatchers.Main.immediate){
                    preview.removeAllViews()
                    val box=card()
                    box.add(label("Gemma 4  ·  核對原句",13,teal,true))
                    for(item in turn.answers){
                        box.add(label(item.hit.note.day.toString(),13,teal),top=8)
                        box.add(label(item.quote,15,dark),top=3)
                    }
                    preview.add(box)
                    if(c.onsetMs<0)notice.text="第一段已確認，正在合成語音…"
                }
            },stage={message->notice.post{if(active && timing===c && started)notice.text=message}})
        check(StreamCases.correct(trial,result) && c.hybrid && c.firstRowChunk in 1 until c.chunks)
        check(c.onsetMs>0 && c.played>=c.frames && c.frames>0 && c.segments>=2 && c.firstVisibleMs>=0)
        citations=result.answers.size
        calls=result.calls
        val time=captureTail+asrMs+c.onsetMs
        notice.text=getString(R.string.trial_result,time/1000.0,rawErrors,draftErrors)
        pane.removeAllViews()
        pane.add(button("清楚且連貫"){complete(true,true)})
        pane.add(secondary("聽得清楚，但有停頓"){complete(true,false)},top=7)
        pane.add(secondary("沒聽到或不清楚"){complete(false,false)},top=7)
        pane.add(link("重新口述"){ready()})
        scroll.scrollTo(0,0)
    }
    private fun complete(heard:Boolean,smooth:Boolean){
        if(active || !started || !hasWindowFocus())return
        val c=timing ?: return
        val sent=TrafficStats.getUidTxBytes(uid)-tx
        val received=TrafficStats.getUidRxBytes(uid)-rx
        if(sent!=0L || received!=0L){ready("無法核對離線狀態，測試已停止。");return}
        val record=StreamCases.record(c).put("case",id+1).put("attempts",attempts).put("chars",target.length)
            .put("rawErrors",rawErrors).put("draftErrors",draftErrors).put("manual",manuallyEdited)
            .put("recovered",recovered).put("grounded",true).put("heard",heard).put("smooth",smooth)
            .put("clipMs",clipMs).put("tailMs",captureTail).put("asrMs",asrMs)
            .put("citations",citations).put("calls",calls).put("totalMs",captureTail+asrMs+c.onsetMs)
            .put("leadMs",maxOf(0L,c.leadMs)).put("usedLead",c.usedLead)
            .put("tx",sent).put("rx",received)
        try{report.appendText(record.toString()+"\n")}catch(_:java.io.IOException){toast("無法記錄測試數字。");return}
        if(id==0){
            id=1
            attempts=0
            ready("第一題已完成。第二題請唸出上方問句。")
        }else{
            release()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            title.text="兩題都完成了"
            query.text="可以回到電腦。"
            notice.text="已記錄你的聽感和處理時間。"
            pane.removeAllViews()
            pane.add(button("完成並離開"){finish()})
        }
    }
    private fun interrupt(){
        recorder?.finish()
        preparing?.cancel()
        running?.cancel()
        voice.interrupt()
        engine.cancel()
    }
    private fun release(){
        interrupt()
        proof?.cancel()
        val list=voice.detach()+listOfNotNull(engine.detachStream())
        scope.launch(NonCancellable+Dispatchers.IO){list.forEach {runCatching{it.close()}}}
        engine.clear()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus && active)interrupt()
    }
    override fun onResume(){super.onResume();started=true}
    override fun onPause(){started=false;interrupt();super.onPause()}
    override fun onStop(){release();super.onStop()}
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}
