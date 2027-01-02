package tw.daybook.pocket

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isEmpty
import android.text.InputFilter
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import tw.daybook.memory.LearnedTerm
import tw.daybook.memory.PersonalVocabulary
import tw.daybook.memory.TermState
import kotlinx.coroutines.*
import java.time.LocalDate

/** Volatile conversation. Only the immediately preceding grounded turn can resolve a follow-up. */
internal class RecallActivity:PrivatePage() {
    private val turns=mutableListOf<RecallTurn>()
    private lateinit var input:EditText
    private lateinit var windowHint:TextView
    private lateinit var submit:Button
    private lateinit var submitVoice:Button
    private lateinit var partial:LinearLayout
    private lateinit var composer:LinearLayout
    private var replying=false
    private var liveTurn:StreamClock?=null
    private val turnTimes=java.util.IdentityHashMap<RecallTurn,String>()
    private var stoppedAt=0L
    private lateinit var messages:LinearLayout
    private lateinit var hints:LinearLayout
    private lateinit var status:TextView
    private lateinit var cancel:Button
    private lateinit var spinner:ProgressBar
    private lateinit var clear:Button
    private var pending=""
    private var validateOnReturn=false
    private var folder:android.net.Uri?=null

    private val voiceHolder=lazy {PhoneVoice(applicationContext)}
    private val speech by voiceHolder
    private var preparing:Job?=null
    private var releaseTimer:Job?=null
    private var reading:VoiceReading?=null
    private var comparison:String?=null
    private var personalized=emptyList<LearnedTerm>()
    private lateinit var lessonBox:LinearLayout
    /** Visible draft only. The recognizer text stays available and nothing is sent. */
    private suspend fun personalize(result:VoiceReading):Pair<VoiceReading,List<LearnedTerm>> = withContext(Dispatchers.IO){
        val target=folder ?: return@withContext result to emptyList()
        val words=WordStore(applicationContext,target.toString()).readOrEmpty()
        if(words.terms.none {it.state==TermState.ACTIVE})return@withContext result to emptyList()
        // A word that really appears in the records stays as heard, the same rule as Live.
        val written=try{
            vault.memory(target).notes.map {NoteSearch.normalize(it.text)}+
                CardStore(applicationContext,target.toString()).read().rows.map {Sounds.plain(it.body)}
        }catch(e:CancellationException){throw e}catch(_:Exception){return@withContext result to emptyList()}
        val rewrite=words.rewrite(result.draft,TermState.ACTIVE){heard->written.any {heard in it}}
            ?: return@withContext result to emptyList()
        result.copy(draft=rewrite.text) to rewrite.terms
    }
    private fun changeWords(action:(PersonalVocabulary)->PersonalVocabulary,message:String){
        val target=folder ?: return
        scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {WordStore(applicationContext,target.toString()).update(action)}.isSuccess}
            status.text=if(ok)message else "詞彙沒有更新，請稍後在個人詞彙頁核對。"
        }
    }
    private fun offerLesson(heard:String,asked:String,turn:RecallTurn){
        val target=folder ?: return
        scope.launch {
            val (pair,words)=withContext(Dispatchers.IO){
                runCatching {
                    Sounds.load(applicationContext).lesson(heard,asked,turn.answers.map {Sounds.plain(it.quote)}) to
                        WordStore(applicationContext,target.toString()).read()
                }.getOrNull()
            } ?: return@launch
            if(pair==null || !resumed || folder!=vault.tree || turns.lastOrNull()!==turn)return@launch
            val known=words.find(pair.heard)?.takeIf {it.meant==pair.meant}
            if(known?.state==TermState.ACTIVE)return@launch
            fun store(){
                lessonBox.removeAllViews()
                scope.launch {
                    val message=withContext(Dispatchers.IO){
                        runCatching {WordLearning.describe(WordLearning.confirm(applicationContext,vault,target,pair))}
                            .getOrDefault("詞彙沒有更新，請稍後在個人詞彙頁核對。")
                    }
                    lessonBox.removeAllViews()
                    lessonBox.add(label(message,13,teal))
                }
            }
            if(known?.state==TermState.TRIAL || words.automatic)return@launch store()
            lessonBox.removeAllViews()
            lessonBox.add(secondary("記住「${pair.heard}」是「${pair.meant}」"){if(!working)store()})
        }
    }
    private lateinit var proof:LinearLayout
    private var decodeMillis=0L
    private var recorder:OfflineMic?=null
    private var voicing=false
    private lateinit var dictate:Button
    private lateinit var stopRecording:Button
    private val micRequest=MicRequest()
    private val requestMic=registerForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(micRequest.takeLocal()){
            if(!granted)status.text="沒有開啟麥克風，可以繼續打字提問。"
            else input.post {
                if(!isFinishing && !isDestroyed && hasWindowFocus() && resumed)record()
                else if(!isDestroyed)status.text="已取得權限，請再點一次語音提問。"
            }
        }
    }
    private var resumed=false
    private fun askVoice(){
        if(working || micRequest.waitingForLocal || !resumed)return
        if(pending.isNotBlank()){toast("請先送出或清空原有問題，避免覆寫。");return}
        dismissKeyboard()
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)record()
        else{
            micRequest.askLocal()
            requestMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    private fun bottom(){scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}}
    private fun prepareVoice(){
        releaseTimer?.cancel()
        preparing?.cancel()
        preparing=scope.launch {StreamConversation(recall,speech).prepare()}
    }
    private fun releaseVoice(){
        preparing?.cancel()
        preparing=null
        releaseTimer?.cancel()
        releaseTimer=null
        if(voiceHolder.isInitialized()){
            val retired=speech.detach()+listOfNotNull(recall.detachStream())
            if(retired.isNotEmpty())scope.launch(NonCancellable+Dispatchers.IO){
                retired.forEach {runCatching {it.close()}}
            }
        }
    }
    private fun idleVoice(){
        if(!voiceHolder.isInitialized())return
        releaseTimer?.cancel()
        releaseTimer=scope.launch {
            delay(45000)
            releaseVoice()
        }
    }
    private fun clearReading(){
        reading=null
        comparison=null
        personalized=emptyList()
        decodeMillis=0L
        showReading()
    }
    private fun putReading(result:VoiceReading){
        reading=result
        comparison=null
        input.setText(result.draft)
        input.setSelection(input.length())
        showReading()
    }
    private fun showReading(){
        if(!::proof.isInitialized)return
        proof.removeAllViews()
        val result=reading ?: return
        if(result.recovered)proof.add(label("音節不確定，請特別核對人名、日期和否定詞。",13,clay),top=6)
        if(result.changed && pending==result.draft){
            proof.add(label("原辨識　"+result.original,14,muted),top=6)
            val own=personalized
            if(own.isNotEmpty())proof.add(label("已套用個人詞彙　"+own.joinToString("、"){"${it.heard} → ${it.meant}"},13,teal),top=4)
            proof.add(link(if(own.isEmpty())"還原原辨識" else "不是這個詞，還原並停用"){
                if(!working && pending==result.draft){
                    personalized=emptyList()
                    putReading(result.copy(draft=result.original))
                    if(own.isNotEmpty())changeWords({words->own.fold(words){all,term->all.reject(term.heard)}},"已還原，並停用這個詞。")
                }
            })
        }
        if(result.options.isNotEmpty() && pending==result.original && !result.changed){
            proof.add(label("有讀音相近的字，點選可替換。",13,muted),top=4)
            for(option in result.options){
                val i=pending.indices.single {pending[it]!=option[it]}
                val part=option.substring(maxOf(i-3,0),minOf(i+4,option.length))
                proof.add(secondary("${pending[i]} → ${option[i]}　《$part》"){
                    if(!working && pending==result.original){
                        putReading(result.copy(draft=option))
                        status.text="已替換同音字，請核對後送出。"
                    }
                },top=4)
            }
        }
        val proposed=comparison
        if(proposed!=null){
            proof.add(label("日記有相近的用詞。要改成下面這句嗎？",13,muted),top=6)
            proof.add(label(proposed,16,dark,true),top=4)
            proof.add(LinearLayout(this).apply{
                add(secondary("換成這句"){
                    if(!working && comparison==proposed){
                        putReading(result.copy(draft=proposed))
                        status.text="已換成建議用詞，請核對後送出。"
                    }
                },weight=1f)
                add(link("保留原句"){
                    if(!working){comparison=null;showReading();status.text="已保留目前的問題。"}
                },weight=1f,gap=5)
            },top=4)
        }else{
            proof.add(link("比對日記同音詞"){compareWords()},top=4)
        }
    }
    private fun compareWords(){
        if(working || reading==null || pending.isBlank())return
        val raw=pending
        val day=LocalDate.now()
        val plan=RecallAgent.plan(raw,day,turns.lastOrNull())
        if(plan.error!=null || plan.planOnly){
            toast(plan.error ?: "同音詞只比對日記摘要，請直接編輯計畫問題。")
            return
        }
        val history=hasHistory()
        dismissKeyboard()
        busy(true,"停止比對")
        status.text="正在比對指定範圍的日記摘要…"
        work=scope.launch {
            try{
                val proposal=withTimeout(45000){
                    withContext(Dispatchers.IO){
                        if(folder!=vault.tree)throw Vault.Changed()
                        val shelf=vault.memory(requireNotNull(folder),history=history)
                        if(turns.any {!it.matches(shelf)})throw Vault.Changed()
                        val option=speech.suggest(raw,plan,shelf.notes){ensureActive()}
                        ensureActive()
                        if(day!=LocalDate.now() || folder!=vault.tree)throw Vault.Changed()
                        option
                    }
                }
                if(!resumed || pending!=raw)throw CancellationException()
                comparison=proposal
                showReading()
                status.text=if(proposal==null)"未找到明確的同音詞，原句已保留。" else "有一個用詞建議，請確認。"
                bottom()
            }catch(e:Exception){
                if(e is Vault.Changed || e is SecurityException)reset(problem(e)) else status.text=problem(e)
            }finally{busy(false)}
        }
    }
    private fun record(){
        if(working || !resumed || !hasWindowFocus() || pending.isNotBlank())return
        val mic=OfflineMic()
        stoppedAt=0L
        prepareVoice()
        recorder=mic
        voicing=true
        busy(true,"取消語音")
        stopRecording.visibility=View.VISIBLE
        status.text=getString(R.string.voice_listening,0)
        bottom()
        work=scope.launch {
            try{
                val (reading,time)=withContext(Dispatchers.IO){
                    val bytes=mic.capture(applicationContext){sec,_->
                        status.post {if(recorder===mic && voicing)status.text=getString(R.string.voice_listening,sec)}
                    }
                    try{
                        withContext(Dispatchers.Main){
                            recorder=null
                            stopRecording.visibility=View.GONE
                            status.setText(R.string.voice_decoding)
                        }
                        val start=SystemClock.elapsedRealtime()
                        speech.reading(bytes) to (SystemClock.elapsedRealtime()-(stoppedAt.takeIf {it>0L} ?: start))
                    }finally{bytes.fill(0)}
                }
                val (question,own)=personalize(reading)
                ensureActive()
                if(!resumed || !hasWindowFocus())throw CancellationException()
                decodeMillis=time
                personalized=own
                putReading(question)
                bottom()
                status.text=getString(R.string.voice_review,time/1000.0)
            }catch(e:Exception){
                status.text=when(e){
                    is TimeoutCancellationException->"辨識逾時，可以重新口述或打字。"
                    is CancellationException->"已停止，這段語音不會送出。"
                    is IllegalArgumentException->"這段太短、太安靜或超過 160 字，請再試一次。"
                    else->"手機無法完成辨識，請確認麥克風與本機模型。仍可打字提問。"
                }
            }catch(_:LinkageError){status.text="本機辨識元件無法載入，仍可打字提問。"}
            finally{
                recorder=null
                voicing=false
                stopRecording.visibility=View.GONE
                busy(false)
            }
        }
    }
    private fun readAloud(turn:RecallTurn){
        if(working || turns.none {it===turn})return
        confirm("朗讀日記片段？","手機會透過目前的耳機或喇叭播放日期和引文。請確認周圍環境適合，離開畫面會停止。","開始朗讀"){
            if(!working && resumed && turns.any {it===turn})speak(turn)
        }
    }
    private suspend fun verifyVoiceSource(turn:RecallTurn) {
        withTimeout(90000){withContext(Dispatchers.IO){
            if(folder!=vault.tree || !turn.matches(vault.memory(requireNotNull(folder),history=turn.trail!=null)))
                throw Vault.Changed()
        }}
    }
    private fun speak(turn:RecallTurn){
        dismissKeyboard()
        voicing=true
        busy(true,"停止朗讀")
        status.text="正在手機上核對引文與合成語音…"
        bottom()
        val time=StreamClock()
        liveTurn=time
        work=scope.launch {
            try{
                afterConfirmation()
                withTimeout(140000){
                    speech.replay(turn,time,verify={source->
                        verifyVoiceSource(source)
                        checkWindow()
                    },onAudible={
                        status.post{if(liveTurn===time && resumed)status.setText(R.string.voice_speaking)}
                    })
                }
                status.text=getString(R.string.stream_replay,time.onsetMs/1000.0,time.segments)
            }catch(e:Exception){
                when(e){
                    is Vault.Changed,is SecurityException->reset(problem(e))
                    is TimeoutCancellationException->status.text="朗讀逾時，請查看文字引文。"
                    is CancellationException->status.text="已停止朗讀。"
                    else->status.text="這段話無法在手機朗讀，請查看文字或檢查音訊裝置。"
                }
            }catch(_:LinkageError){status.text="本機朗讀元件無法載入，請查看文字。"}
            finally{liveTurn=null;voicing=false;busy(false)}
        }
    }
    override fun interruptWork(){
        if(voicing){recorder?.finish();speech.interrupt();preparing?.cancel()}
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A system overlay can take focus while the page remains resumed.
        if(!hasFocus && working && (voicing || replying)){
            work?.cancel()
            interruptWork()
            recall.cancel()
        }
    }
    override fun onResume(){super.onResume();resumed=true}
    override fun onPause(){
        resumed=false
        if(voicing || replying){work?.cancel();interruptWork();recall.cancel()}
        super.onPause()
    }

    private val graphMode by lazy {intent.getBooleanExtra("graph",false)}
    private var topics:List<Pair<String,Int>> = emptyList()
    private fun hasHistory()=graphMode || turns.any {it.trail!=null}
    private fun chooseQuestion(text:String){
        if(working)return
        fun fill(){clearReading();input.setText(text);input.setSelection(text.length);bottom()}
        if(pending.isBlank() || pending==text)fill()
        else confirm("換成這個問題？","目前尚未送出的文字會被取代。","換成新問題"){if(!working)fill()}
    }
    private fun browse(){
        if(working)return
        dismissKeyboard()
        busy(true,"停止整理")
        status.setText(R.string.graph_reading)
        bottom()
        work=scope.launch {
            try{
                val (choices,partial)=withTimeout(95000){withContext(Dispatchers.IO){
                    if(folder!=vault.tree)throw Vault.Changed()
                    val shelf=vault.memory(requireNotNull(folder),history=true)
                    val today=LocalDate.now()
                    val graph=MemoryGraph(shelf.notes.filter{it.day<=today}){ensureActive()}
                    val items=graph.topics().map{it.word to it.days}
                    ensureActive()
                    if(folder!=vault.tree || today!=LocalDate.now())throw Vault.Changed()
                    items to (shelf.limited || graph.limited || shelf.skipped>0)
                }}
                topics=choices
                status.text=when{
                    topics.isEmpty() && partial->"可讀範圍內沒有找到共同詞，有部分檔案未納入。"
                    topics.isEmpty()->"還沒有找到出現在不同日子的共同詞。"
                    partial->"只顯示可讀範圍內的主題，部分檔案未納入。"
                    else->"點選主題，再按「送出問題」查看出處。"
                }
                render()
                scroll.post{scroll.scrollTo(0,0)}
            }catch(e:Exception){
                if(e is SecurityException || e is Vault.Changed)reset(problem(e))
                else status.text=problem(e)
            } finally{busy(false)}
        }
    }
    private fun graphGuide(guide:LinearLayout){
        guide.add(label("哪些日子連在一起？",21,dark,true))
        guide.add(label("輸入一個主題，或問「攝影和旅行有什麼關聯？」。圖譜會從兩天的日記摘要找出共同詞。",15,muted),top=9)
        guide.add(label("可搭配「上個月」或「最近 30 天」。最多讀取最近 1,600 份候選檔案。",13,teal),top=8)
        guide.add(secondary(if(topics.isEmpty())"瀏覽常見主題" else "重新整理主題"){browse()},top=12)
        for((word,days) in topics){
            val row=LinearLayout(this).apply{
                gravity=Gravity.CENTER_VERTICAL
                add(link(word){chooseQuestion(word)},weight=1f)
                addView(label("$days 天",13,muted))
            }
            guide.add(row,top=2)
        }
    }
    private fun showPath(reply:LinearLayout,path:GraphTrail){
        reply.add(secondary(path.via){chooseQuestion(path.via)},top=10)
        reply.add(GraphFork(this).apply{ink=teal},28)
        val links=LinearLayout(this)
        for(n in listOf(path.first,path.second)){
            links.add(button(n.day.toString(),paper,teal){open(n.file)}.apply{
                contentDescription="在 Obsidian 開啟 ${n.day} 的日記"
                textSize=14f
            },weight=1f,gap=if(links.isEmpty())0 else 6)
        }
        reply.add(links,top=3)
    }

    override fun start() {
        folder=vault.tree
        clear=link("清除"){if(!working)confirm("清除這段對話？","只清除本頁的問題、引文和向量，日記不會更改。","清除對話"){reset("已清除對話。")}}
        val stack=layout(if(graphMode)"記憶圖譜" else "記憶對話",clear)
        stack.add(label("只在手機回答  ·  不傳給 Live",14,teal,true),top=4)
        messages=Column()
        stack.add(messages,top=12)
        partial=Column().apply{visibility=View.GONE}
        stack.add(partial,top=10)
        status=label("",14,muted)
        spinner=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true}
        cancel=link("停止回答"){if(working)back()}
        stack.add(status,top=8)
        stack.add(spinner,12,top=4)
        stopRecording=button("停止並辨識",clay){
            if(stoppedAt==0L)stoppedAt=SystemClock.elapsedRealtime()
            recorder?.finish()
        }.apply{visibility=View.GONE}
        stack.add(stopRecording,50,top=4)
        stack.add(cancel,48)
        lessonBox=Column()
        stack.add(lessonBox,top=4)
        hints=LinearLayout(this)
        stack.add(hints,top=8)
        val compose=card()
        composer=compose
        windowHint=label("",13,teal,true).apply{visibility=View.GONE}
        input=field("",if(graphMode)"輸入一個主題，或兩個主題的關聯" else "想問日記什麼？",1){
            pending=it
            comparison=null
            if(it.isBlank())clearReading() else showReading()
            windowHint.visibility=if(it.isBlank())View.GONE else View.VISIBLE
            if(it.isNotBlank()){
                val plan=RecallAgent.plan(it,LocalDate.now(),turns.lastOrNull())
                windowHint.text=plan.rangeLabel()
                windowHint.setTextColor(if(plan.error!=null)clay else teal)
            }
        }.apply {
            contentDescription="記憶問題"
            isSingleLine=true
            filters=arrayOf(InputFilter.LengthFilter(160))
            imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener {_,action,event->
                val enter=event?.keyCode==KeyEvent.KEYCODE_ENTER && event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0
                if(action==EditorInfo.IME_ACTION_SEND || enter){ask();true}else false
            }
        }
        compose.add(input,54)
        compose.add(windowHint,top=5)
        proof=Column()
        compose.add(proof)
        submit=button("送出問題"){ask()}
        dictate=iconButton("語音提問",R.drawable.ic_mic){askVoice()}
        compose.add(LinearLayout(this).apply{
            add(dictate,weight=1f)
            add(submit,weight=1f,gap=8)
        },top=8)
        submitVoice=secondary("送出並分段朗讀"){askWithVoice()}
        compose.add(submitVoice,top=8)
        compose.add(label("語音最多 25 秒。送出前可校對。一般送出只顯示文字。",12,muted),top=8)
        stack.add(compose,top=10)
        val scopeHint=if(graphMode)"共同詞只能說明兩篇都提到它。" else "一般問題查摘要，問「下一步」或「待辦」才查計畫。"
        stack.add(label(scopeHint+"點日期可看原筆記。保留最近 6 輪，離開本頁即清除。",13,muted),top=12)
        render()
        busy(false)
    }
    private fun busy(value:Boolean,stopLabel:String="停止回答") {
        if(value)releaseTimer?.cancel() else if(resumed)idleVoice()
        proof.visibility=if(value)View.GONE else View.VISIBLE
        cancel.text=stopLabel
        dictate.isEnabled=!value
        keep(value)
        spinner.visibility=if(value)View.VISIBLE else View.GONE
        cancel.visibility=spinner.visibility
        input.isEnabled=!value
        submit.isEnabled=!value
        submitVoice.isEnabled=!value
        composer.visibility=if(value && replying)View.GONE else View.VISIBLE
        clear.isEnabled=!value
        hints.visibility=if(value)View.GONE else View.VISIBLE
    }
    private fun render() {
        hints.removeAllViews()
        messages.removeAllViews()
        if(turns.isEmpty()){
            val guide=card()
            if(graphMode)graphGuide(guide)
            else {
            guide.add(label("想起哪一段日子？",22,dark,true))
            guide.add(label("用自己的話描述一件事。找到記錄後，可以再問「更早之前呢？」或「下一步呢？」。",15,muted),top=10)
            guide.add(label("也能指定「昨天」「上週」「最近 7 天」或 YYYY-MM-DD。",14,teal),top=12)
            }
            messages.add(guide,top=8)
        }
        for(turn in turns) {
            val bubble=Column().apply {
                background=box(teal,18)
                setPadding(dp(16),dp(12),dp(16),dp(12))
                add(label(turn.question,17,white,true))
            }
            messages.add(bubble,top=12,gap=32)
            val reply=card()
            val caption=when{turn.direct->"日期與原句比對";turn.fromModel->"Gemma 4  ·  原句核對";turn.answers.isEmpty()->"記憶檢索";else->"日記摘錄"}
            reply.add(label(caption,13,teal,true))
            reply.add(label(turn.message,15,dark),top=6)
            turn.trail?.let {showPath(reply,it)}
            for(answer in turn.answers) {
                val n=answer.hit.note
                val tag=if(answer.hit.plan)"下一步" else "日記"
                reply.add(View(this).apply{setBackgroundColor(border)},1,top=12)
                reply.add(label(answer.quote,17,dark),top=12)
                reply.add(link("${n.day}  ·  $tag  ↗"){open(n.file)})
            }
            if(turn.answers.isNotEmpty())reply.add(secondary("朗讀回答"){readAloud(turn)},top=8)
            turnTimes[turn]?.let{reply.add(label(it,13,teal),top=8)}
            if(turn.passes>1 && turn.trail==null)reply.add(label("已做第二次檢索",13,muted),top=6)
            if(turn.limited)reply.add(label("僅處理已載入的日記和片段，部分資料未納入。",13,clay),top=4)
            if(turn.lexicalOnly)reply.add(label("語意模型無法使用，只查字詞。",13,clay),top=4)
            messages.add(reply,top=8)
        }
        val canRefer=turns.lastOrNull()?.answers?.isNotEmpty()==true
        val ideas=if(graphMode && canRefer)listOf("更早之前呢？","其他日子呢？")
            else if(graphMode)emptyList()
            else if(canRefer)listOf("更早之前呢？","後來呢？","下一步呢？")
            else listOf("今天做了什麼？","上週的戶外活動")
        ideas.forEachIndexed {i,text->
            hints.add(secondary(text){
                chooseQuestion(text)
            },50,weight=1f,gap=if(i>0)6 else 0)
        }
    }
    private fun reset(notice:String){
        releaseVoice()
        recall.clear()
        turns.clear()
        turnTimes.clear()
        clearReading()
        if(::lessonBox.isInitialized)lessonBox.removeAllViews()
        topics=emptyList()
        input.setText("")
        dismissKeyboard()
        render()
        status.text=notice
        scroll.scrollTo(0,0)
    }
    private fun askWithVoice(){
        if(working || !resumed)return
        val request=pending
        if(request.isBlank()){input.requestFocus();toast("請先寫下問題或使用語音提問。");return}
        dismissKeyboard()
        confirm("送出並分段朗讀？","這一次會透過目前的耳機或喇叭朗讀核對過的原句，再唸日期。請確認周圍環境適合。切到背景或按停止就會中止。","這次朗讀"){
            if(!working && resumed && pending==request)ask(true)
        }
    }

    private fun showStream(turn:RecallTurn){
        partial.removeAllViews()
        val block=card()
        val title=when{
            turn.direct->"日期與原句比對"
            turn.trail!=null->"跨日主題"
            else->"Gemma 4  ·  已核對 ${turn.answers.size} 篇"
        }
        block.add(label(title,14,teal,true))
        for(c in turn.answers){
            val kind=if(c.hit.plan)"計畫" else "日記"
            block.add(label("${c.hit.note.day}   ·   $kind",13,muted),top=12)
            block.add(label(c.quote,17,dark),top=3)
        }
        partial.add(block)
        partial.visibility=View.VISIBLE
        bottom()
    }

    private suspend fun checkWindow(){
        withContext(Dispatchers.Main.immediate){
            if(!resumed || isFinishing || isDestroyed || !hasWindowFocus())throw CancellationException()
        }
    }
    private suspend fun afterConfirmation(){
        // The confirmation dialog temporarily owns focus during its positive callback.
        withTimeout(1200){while(resumed && !hasWindowFocus())delay(16)}
        checkWindow()
    }

    private fun ask(aloud:Boolean=false){
        if(working || !resumed)return
        val text=pending.trim()
        if(text.isBlank()){input.requestFocus();toast("請先寫下問題。");return}
        dismissKeyboard()
        voicing=aloud
        replying=true
        busy(true,if(aloud)"停止回答與朗讀" else "停止回答")
        status.setText(R.string.chat_lookup)
        bottom()
        val current=LocalDate.now()
        val previous=turns.toList()
        val spoken=reading!=null
        val heard=reading?.original
        lessonBox.removeAllViews()
        val useGraph=graphMode || GraphAgent.relatedQuestion(text)
        val history=useGraph || hasHistory()
        val selected=folder
        val start=SystemClock.elapsedRealtime()
        val timing=StreamClock(start)
        liveTurn=timing
        work=scope.launch {
            try {
                if(aloud){
                    afterConfirmation()
                    // Typed questions and edits after idle eviction may have no warm TTS.
                    launch(Dispatchers.IO){speech.prepareOutput()}
                }
                val result=StreamConversation(recall,speech).run(text,current,previous,spoken,useGraph,aloud,timing,
                    snapshot={
                        if(vault.tree!=selected || current!=LocalDate.now())throw Vault.Changed()
                        val latest=vault.memory(requireNotNull(selected),history=history)
                        if(vault.tree!=selected || current!=LocalDate.now())throw Vault.Changed()
                        latest
                    },foreground=::checkWindow,
                    show={turn->withContext(Dispatchers.Main.immediate){
                        checkWindow()
                        if(liveTurn!==timing)throw CancellationException()
                        showStream(turn)
                        status.text=if(aloud)"正準備分段朗讀…" else "正在核對後續引文…"
                    }},stage={caption->
                        status.post {if(liveTurn===timing && resumed)status.text=caption}
                    })
                ensureActive()
                checkWindow()
                topics=emptyList()
                turns.add(result)
                while(turns.size>6)turnTimes.remove(turns.removeAt(0))
                val duration=decodeMillis+timing.onsetMs
                val notice=when{
                    timing.onsetMs>=0 ->getString(if(spoken)R.string.stream_heard else R.string.stream_typed,duration/1000.0,timing.segments)
                    aloud && result.answers.isNotEmpty()->"僅列出字詞相符的片段，未自動朗讀。"
                    else->""
                }
                if(notice.isNotEmpty())turnTimes[result]=notice
                input.setText("")
                status.text=""
                render()
                if(heard!=null)offerLesson(heard,text,result)
                val lastQuestion=messages.getChildAt(messages.childCount-2)
                scroll.post {scroll.scrollTo(0,((messages.parent as View).top+messages.top+lastQuestion.top-dp(8)).coerceAtLeast(0))}
            }catch(e:Exception){
                if(!isDestroyed && !isFinishing){
                    when(e){
                        is Vault.Changed,is SecurityException->reset(problem(e))
                        is InvalidStream->status.text="後續引文無法核對，已停止。可保留問題再試。"
                        is CancellationException->status.text=problem(e)
                        else->status.text=if(aloud)"無法完成分段朗讀，請確認音訊輸出或改用「送出問題」。" else problem(e)
                    }
                }
            }catch(_:LinkageError){
                status.text="本機語音或推論模型無法載入，請檢查設定。"
            }finally{
                liveTurn=null
                replying=false
                voicing=false
                partial.removeAllViews()
                partial.visibility=View.GONE
                busy(false)
            }
        }
    }
    override fun onStop(){
        micRequest.clear()
        releaseVoice()
        if(comparison!=null){comparison=null;showReading()}
        if(::messages.isInitialized && topics.isNotEmpty()){
            topics=emptyList()
            render()
        }
        if(::messages.isInitialized && turns.isNotEmpty()){
            messages.visibility=View.INVISIBLE
            validateOnReturn=true
        }
        super.onStop()
    }
    override fun onRestart(){
        super.onRestart()
        if(!validateOnReturn)return
        validateOnReturn=false
        val old=work
        busy(true)
        status.text=getString(R.string.chat_lookup)
        work=scope.launch {
            try{
                old?.join()
                val history=hasHistory()
                val shelf=withTimeout(90000){withContext(Dispatchers.IO){
                    if(folder!=vault.tree)throw Vault.Changed()
                    vault.memory(requireNotNull(folder),history=history)
                }}
                if(turns.any {!it.matches(shelf)})reset("來源已變更，舊對話已清除。")
                else status.text=""
            }catch(e:Exception){if(!isDestroyed)reset(problem(e))}
            finally {messages.visibility=View.VISIBLE;busy(false)}
        }
    }
    override fun leave(){
        if(turns.isEmpty() && pending.isBlank())finish()
        else confirm("離開記憶對話？","問題和回答只保留在本頁，不會寫回日記。","離開並清除"){reset("");finish()}
    }
}
