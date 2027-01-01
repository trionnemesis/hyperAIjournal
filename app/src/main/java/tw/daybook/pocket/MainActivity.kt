package tw.daybook.pocket

import android.Manifest
import androidx.core.view.isGone
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.os.*
import android.text.*
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Row
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

class MainActivity : BookActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private var live: LiveLink? = null
    private var transcript = Transcript()
    private val micRequest = MicRequest()
    private var timerJob: Job? = null
    private var inference: Job? = null
    private var adaptiveJob:Job?=null
    @Volatile private var adaptiveModel:LocalModel?=null
    private fun stopAgent(){
        adaptiveJob?.cancel()
        adaptiveModel?.cancel()
    }
    private var checking: Deferred<Boolean>? = null
    @Volatile private var model: LocalModel? = null
    private var entry: Entry? = null
    private var draft: Draft? = null
    private var originalIncluded = false
    private var text = ""
    private var notice = ""
    private var elapsed = 0L
    private var liveTab = false
    private var errorNote = ""
    private var saving = false
    private var started = false
    private var screen = Screen.HOME
    private enum class Screen { HOME, SETTINGS, CALL, RECORD, BUSY, PREVIEW, SAVED }
    private var spoken=false
    private var recorder:OfflineMic?=null
    private var speechJob:Job?=null
    private var autoCheck:Job?=null
    private var returningFromReview=false
    private val requestLocalMic=registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(micRequest.takeLocal()) {
            if(granted && started && screen==Screen.HOME && !liveTab) record()
            else toast("沒有啟用口述，仍可用文字寫日記。")
        }
    }

    private val vaultCode = 71
    private val modelCode = 73
    private val requestMic=registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) startLive()
        else if(micRequest.takeLive()!=null) toast("未啟動麥克風，仍可用文字寫日記。")
    }
    private val chooseVault=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        completePicker(vaultCode,it.resultCode,it.data)
    }
    private val chooseModel=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        completePicker(modelCode,it.resultCode,it.data)
    }
    private fun begin(next:Screen, secure:Boolean=false) {
        stopAgent()
        micRequest.clear()
        autoCheck?.cancel()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(root.windowToken,0)
        screen=next
        if(secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if(next==Screen.CALL || next==Screen.RECORD || next==Screen.BUSY) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page.removeAllViews()
        scroll.scrollTo(0,0)
        val bar=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(22),dp(4),dp(13),dp(4))
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_daybook)
                clipToOutline=true; background=box(teal,10) },Row(dp(33),dp(33)))
            add(label(getString(R.string.book_title),21,dark,true).apply { letterSpacing=.10f },weight=1f,gap=10)
            if (next==Screen.HOME) addView(link("設定") { settings() },Row(dp(68),dp(48)))
            else if (next==Screen.SETTINGS) addView(link("返回") { home() },Row(dp(68),dp(48)))
            else addView(label(when(next) {
                Screen.CALL -> "GPT-Live 1.2"
                Screen.SAVED -> "Markdown"
                else -> "Gemma 4 E2B"
            },13,teal).apply{setPadding(0,0,dp(10),0)})
        }
        page.add(bar,60)
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this,object: OnBackPressedCallback(true){
            override fun handleOnBackPressed() = goBack()
        })
        vault=Vault(this)
        verifyModel()
        home()
    }
    private fun verifyModel() {
        checking=scope.async(Dispatchers.IO) {
            runCatching { ModelFile.verify(applicationContext) }.isSuccess
        }
    }
    private fun home() {
        begin(Screen.HOME, text.isNotBlank() || liveTab)
        val date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("M 月 d 日    EEEE",Locale.TAIWAN))
        banner(if(liveTab) "今天，想聊些什麼？" else "今天，想記住什麼？",date)
        val stack=body()
        val tabs=LinearLayout(this).apply {
            background=box(Color.rgb(232,235,225),18); setPadding(dp(4),dp(4),dp(4),dp(4))
            fun tab(title:String,selected:Boolean,action:()->Unit) =
                button(title,if(selected) white else Color.TRANSPARENT,if(selected) teal else muted,action)
            add(tab("本機日記",!liveTab){ if(liveTab) {liveTab=false; home()} },48,weight=1f)
            add(tab("Live 對話",liveTab){ if(!liveTab) {liveTab=true; home()} },48,weight=1f)
        }
        stack.add(tabs,top=18)
        if(notice.isNotBlank()) stack.add(label(notice,14,clay),top=12)
        val ready=LocalModel.path(this).length()==LocalModel.SIZE
        if (!ready) {
            stack.add(secondary("先匯入 Gemma 4 E2B") { selectModel() }, top=14)
            stack.add(label("整理功能需要本機模型。請在設定查看版本。",13,muted),top=6)
        }
        if (liveTab) {
            val pairCard=card()
            pairCard.add(label("連上你的電腦",17,dark,true))
            pairCard.add(label("接上 USB，開啟電腦的 Live-Input.cmd。金鑰只在電腦輸入，這裡填配對碼。",14,muted),top=7)
            val pair=field("","8 位數配對碼",1){}.apply {
                inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                isSingleLine=true; filters=arrayOf(InputFilter.LengthFilter(8)); textSize=20f
                background=box(paper,12); setPadding(dp(14),dp(10),dp(14),dp(10))
                contentDescription="一次性配對碼"
            }
            pairCard.add(pair,top=12)
            stack.add(pairCard,top=16)
            stack.add(button("開始語音對話") {
                val code=pair.text.toString()
                if (!ready) toast("請先設定地端模型。")
                else if(!code.matches(Regex("[0-9]{8}"))) toast("請輸入電腦顯示的 8 位配對碼。")
                else askLive(code)
            },56,top=14)
            stack.add(label("本模式會將原音送到 OpenAI，依實際用量計費。每次最多 5 分鐘。結束後由手機整理。",14,muted),top=12)
            stack.add(card().apply{
                add(label("你決定要說多少",16,teal,true))
                add(label("聊到熟悉的主題，手機會提示相關記憶的數量。暫停送音後可查看內容，只有你選的那一筆會分享。",14,muted),top=8)
            },top=18)
            stack.add(link("管理可分享的記憶"){openMemory(false,cards=true)},top=8)
            return
        } else {
            val note=card()
            val count=label("${text.length} / 6000",12,muted)
            val edit=field(text,"寫下今天的一幕，或用口述留下來…",3) { value ->
                text=value; count.text=getString(R.string.input_count,value.length)
                if(value.isBlank()) spoken=false
                if (value.isNotBlank()) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            edit.contentDescription="日記原文"
            note.add(edit)
            val bottom=LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(iconButton("離線口述", R.drawable.ic_mic) { askDictation() },Row(dp(132),dp(48)))
                add(count.apply { gravity=Gravity.END },weight=1f,gap=6)
            }
            note.add(bottom,top=10)
            stack.add(note,top=14)
            stack.add(button("整理成日記  →") {
                if (text.isBlank()) { edit.requestFocus(); toast("先寫下一句話，或試用下方範例。") }
                else if(text.length>6000) toast("這一版每篇最多 6000 字，請先分段。")
                else summarize(Entry(LocalDateTime.now(),if(spoken) Origin.DICTATION else Origin.TEXT,text))
            },56,top=14)
            stack.add(label("口述每段 25 秒，可接續。聲音留在手機，不存錄音。",12,muted).apply { gravity=Gravity.CENTER },top=8)
        }
        fun tile(title:String,icon:Int,action:()->Unit)=secondary(title,action).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(0,icon,0,0)
            setPadding(dp(2),dp(9),dp(2),dp(9))
            compoundDrawablePadding=dp(6)
            minHeight=dp(68)
            textSize=14f
        }
        if(vault.tree==null)stack.add(secondary("連接 Obsidian 日記資料夾"){chooseTree()},top=14)
        stack.add(LinearLayout(this).apply {
            add(tile("問日記",R.drawable.ic_chat){openMemory(false,chat=true)},weight=1f)
            add(tile("長期記憶",R.drawable.ic_find){openMemory(false,cards=true)},weight=1f,gap=8)
            add(tile("跨日回顧",R.drawable.ic_reflect){openMemory(false,personal=true)},weight=1f,gap=8)
        },top=14)
        val more=Column().apply{isGone=true}
        val toggle=link("更多探索與反思  ＋"){}
        toggle.setOnClickListener{
            more.isGone=!more.isGone
            toggle.text=if(more.isGone)"更多探索與反思  ＋" else "收起探索與反思  －"
            if(!more.isGone)scroll.post{scroll.smoothScrollBy(0,dp(170))}
        }
        stack.add(toggle,top=8)
        stack.add(more)
        more.add(LinearLayout(this).apply{
            add(secondary("搜尋日記"){openMemory(false)},weight=1f)
            add(secondary("記憶圖譜"){openMemory(false,graph=true)},weight=1f,gap=8)
        })
        more.add(LinearLayout(this).apply {
            add(tile("每日反思",R.drawable.ic_reflect){openMemory(true)},weight=1f)
            add(tile("每週反思",R.drawable.ic_week){openMemory(false,weekly=true)},weight=1f,gap=8)
            add(tile("每月反思",R.drawable.ic_month){openMemory(false,monthly=true)},weight=1f,gap=8)
        },top=8)
        more.add(link("用虛構對話試一次 · 全程離線") { demo() },top=6)
        scheduleForegroundCheck()
    }
    private fun settings() {
        begin(Screen.SETTINGS, true)
        val stack=body()
        stack.add(label("日記設定",26,dark,true),top=12)
        val files=card()
        files.add(label("Obsidian 資料夾",18,dark,true))
        files.add(label(vault.title ?: "尚未指定",15,teal),top=8)
        files.add(label("只在指定資料夾新增 Markdown。檢索與反思只取拾日格式的日記摘要和下一步，不讀子資料夾。共用資料夾可能被其他 App 同步。",14,muted),top=10)
        files.add(secondary("選擇資料夾") { chooseTree() },top=10)
        if (vault.tree!=null) files.add(link("解除資料夾授權") {
            runCatching { vault.forget() }.onFailure { toast("無法解除資料夾授權。") }
            settings()
        })
        stack.add(files,top=18)
        val local=card()
        local.add(label("Gemma 4 E2B  ·  CPU",17,dark,true))
        val check=label("正在核對本機模型…",14,teal)
        local.add(check,top=8)
        scope.launch {
            check.text=if (checking?.await()==true) "模型已驗證  ·  2.41 GiB" else "尚未找到相符的模型"
        }
        local.add(label("本版使用 Edge Gallery 的 6e5c4f1e 版權重。匯入時會核對完整 SHA-256，保留原檔。",14,muted),top=8)
        local.add(secondary("從裝置匯入 .litertlm") { selectModel() },top=12)
        stack.add(local,top=14)
        stack.add(label("本機記憶",18,dark,true),top=21)
        stack.add(label("Zipformer 在手機辨識中文提問，MeloTTS 依你的指示朗讀。BGE 找近義片段，Gemma 4 協助挑選引文與圖譜關聯。對話、向量和圖譜不另存。各項反思預設手動。",14,muted),top=7)
        stack.add(secondary("每日反思設定") { openMemory(true) },top=10)
        stack.add(secondary("每週反思設定") { openMemory(false,weekly=true) },top=10)
        stack.add(secondary("每月反思設定") { openMemory(false,monthly=true) },top=10)
        stack.add(label("Live 1.2 連線",18,dark,true),top=21)
        stack.add(label("連接電腦後執行 Live-Input.cmd。API Key 留在電腦。Live 原音經 WebRTC 送至 OpenAI，只分享你確認的摘錄。",14,muted),top=7)
        stack.add(label("拾日  0.9.0  ·  Android 實機測試版",12,muted),top=19)
    }

    private fun openMemory(reflect:Boolean,automatic:Boolean=false,chat:Boolean=false,weekly:Boolean=false,
                           monthly:Boolean=false,graph:Boolean=false,personal:Boolean=false,cards:Boolean=false) {
        if (vault.tree==null) {
            confirm("先連接日記資料夾","請選擇手機中存放拾日日記的資料夾，再開啟檢索或反思。","選擇資料夾"){chooseTree()}
            return
        }
        autoCheck?.cancel()
        micRequest.clear()
        returningFromReview=automatic
        val target=when {
            cards->CardsActivity::class.java
            personal->PersonalActivity::class.java
            monthly->MonthActivity::class.java
            weekly->WeekActivity::class.java
            chat || graph->RecallActivity::class.java
            else->MemoryActivity::class.java
        }
        startActivity(Intent(this,target)
            .putExtra("graph",graph).putExtra("reflect",reflect).putExtra("automatic",automatic))
    }

    // Open one due review per visit. A second due item must never immediately cover the home screen.
    private fun scheduleForegroundCheck() {
        autoCheck?.cancel()
        if(!started || screen!=Screen.HOME || liveTab || (vault.autoHour==null && vault.weekHour==null && vault.monthHour==null)) return
        autoCheck=scope.launch {
            delay(700)
            while(isActive && started && screen==Screen.HOME && !liveTab) {
                val now=LocalDateTime.now()
                val due=ReflectionGate.due(now,vault.autoHour,vault.lastRun,vault.weekHour,vault.weekRun,vault.monthHour,vault.monthRun)
                if (hasWindowFocus() && !micRequest.waitingForLocal && text.isBlank() && currentFocus !is EditText && due!=null) {
                    openMemory(due==ScheduledReview.DAY,automatic=true,weekly=due==ScheduledReview.WEEK,
                        monthly=due==ScheduledReview.MONTH)
                    break
                }
                delay(60_000)
            }
        }
    }

    private fun askDictation() {
        if(speechJob?.isActive==true || micRequest.waitingForLocal || live!=null || liveTab) return
        if(text.length>=6000) {toast("請先整理現有文字，或縮短原文。");return}
        if(LocalModel.path(this).length()!=LocalModel.SIZE) {toast("請先在設定匯入本機模型。");return}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) record()
        else {
            micRequest.askLocal()
            requestLocalMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun cancelDictation() {
        recorder?.finish()
        model?.cancel()
        speechJob?.cancel()
    }

    private fun record() {
        if (screen!=Screen.HOME || !started || liveTab || live!=null || speechJob?.isActive==true) return
        begin(Screen.RECORD,true)
        banner("說說今天的事","離線口述  /  聲音只留在手機")
        val stack=body()
        val panel=card()
        val timer=label(getString(R.string.mic_timer,0),29,teal,true).apply {gravity=Gravity.CENTER}
        val level=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=100 }
        panel.add(timer,top=10)
        panel.add(level,18,top=18)
        panel.add(label("25 秒後自動停止，辨識完成可再錄下一段。離開此畫面會取消本段。",15,muted),top=15)
        stack.add(panel,top=16)
        val mic=OfflineMic()
        recorder=mic
        stack.add(button("停止並辨識",clay){mic.finish()},56,top=18)
        stack.add(link("取消口述"){cancelDictation()},top=8)
        speechJob=scope.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    val bytes=mic.capture(applicationContext) { seconds,peak ->
                        timer.post {
                            if(recorder===mic && screen==Screen.RECORD) {
                                timer.text=getString(R.string.mic_timer,seconds)
                                level.progress=peak
                            }
                        }
                    }
                    try {
                        val start=SystemClock.elapsedRealtime()
                        withContext(Dispatchers.Main) {
                            busy("聽寫這段話","錄音已停止。Gemma 4 正在手機辨識。") { cancelDictation() }
                        }
                        check(checking?.await()==true)
                        val local=LocalModel(applicationContext,false,true)
                        model=local
                        val words=local.use { it.transcribe(bytes) }
                        words to (SystemClock.elapsedRealtime()-start)
                    } finally { bytes.fill(0) }
                }
                ensureActive()
                text=Dictation.append(text,result.first)
                spoken=true
                notice=getString(R.string.mic_result,result.second/1000.0)
            } catch (_:CancellationException) {
                notice="已取消這段口述，原有文字已保留。"
            } catch (_:IllegalArgumentException) {
                notice="這段太短、太安靜，或文字超出上限。請分段再試，原有文字已保留。"
            } catch (_:Exception) {
                notice="手機無法完成辨識。請檢查麥克風和模型，原有文字已保留。"
            } finally {
                model=null
                recorder=null
                if(!isDestroyed && !isFinishing) home()
            }
        }
    }

    private fun chooseTree() {
        runCatching { chooseVault.launch(vault.picker()) }
            .onFailure { toast("無法開啟系統資料夾選擇器。") }
    }
    private fun selectModel() {
        chooseModel.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type="*/*"; putExtra(Intent.EXTRA_LOCAL_ONLY,true)
        })
    }
    private fun completePicker(request:Int,result:Int,data:Intent?) {
        if (result!=RESULT_OK || data==null) return
        if(request==vaultCode) {
            runCatching { vault.select(data) }.onFailure { toast("請選擇手機儲存空間內可讀寫的子資料夾。") }
            when(screen) {
                Screen.PREVIEW -> preview()
                Screen.SETTINGS -> settings()
                else -> home()
            }
        }
        if(request==modelCode) {
            val uri=data.data ?: return
            scope.launch {
                busy("驗證並匯入模型", "請保持此頁開啟，不會刪除來源檔。")
                try {
                    withContext(Dispatchers.IO) { ModelFile.import(applicationContext,uri) }
                    toast("模型驗證完成。")
                } catch (_:Exception) { toast("無法匯入。請核對來源版本及剩餘空間。") }
                if (isActive) { verifyModel(); settings() }
            }
        }
    }
    private fun demo() {
        val sample=Transcript()
        sample.add(Fragment("1",true,0,1400,"下班時在路燈下看到一隻貓，我突然想每天早起去河堤拍日出。"))
        sample.add(Fragment("2",false,1500,2600,"是想記住日出，還是每天讓你停下腳步的片刻？"))
        sample.add(Fragment("3",true,2800,4800,"後來改變主意了，決定先試七天，每天挑一張照片，寫一句讓我停下腳步的原因，不限地點和時間。今天還沒開始。"))
        transcript=sample
        closed(Origin.DEMO,true)
    }
    private fun askLive(code:String) {
        confirm("啟用原生 Live 語音？","原音將傳送給 OpenAI。請勿說出私密資訊。將使用電腦的 API 額度，每次限 5 分鐘，轉到背景會中止通話。日記草稿留在手機，確認後才寫入。","同意並連線") {
            val ticket=micRequest.checkLive()
            scope.launch {
                val verified=checking?.await()==true
                if(!started || screen!=Screen.HOME || !liveTab || !micRequest.ready(ticket,code)) return@launch
                if(!verified) { micRequest.clear(); toast("請先在設定確認模型。"); return@launch }
                if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) startLive()
                else requestMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private inner class LivePanel {
        val holder=Column()
        val hint=label("",14,clay,true)
        val results=Column()
        private val suggestions=Column()
        val lookup=secondary("暫停送音 · 查本機記憶"){live?.command("pause")}.apply{isEnabled=false}
        private var revision=0
        private var job:Job?=null
        private var pending=false
        private var prior:RecallTurn?=null
        private var ranking:Job?=null
        private var lateCaption:((String)->Unit)?=null
        fun topic(words:String){
            if(lookup.visibility==View.GONE){
                lateCaption?.invoke(words)
                return
            }
            ranking?.cancel()
            ranking=scope.launch{
                delay(550)
                val folder=vault.tree ?: return@launch
                val matches=try{withContext(Dispatchers.IO){
                    Adaptive.recommend(CardStore(applicationContext,folder.toString()).read().rows,words)
                }}catch(_:Exception){return@launch}
                if(isActive && live!=null && screen==Screen.CALL && vault.tree==folder){
                    lookup.text=if(matches.isEmpty())"暫停送音 · 查本機記憶" else "有 ${matches.size} 筆相關記憶 · 暫停送音查看"
                }
            }
        }
        private fun invalidate(){
            revision++
            job?.cancel()
            results.removeAllViews()
            suggestions.removeAllViews()
        }
        fun clear(){lateCaption=null;ranking?.cancel();invalidate();holder.removeAllViews()}
        fun state(value:String){
            when(value){
                "paused"->{
                    lookup.visibility=View.GONE
                    review()
                    holder.post{scroll.smoothScrollTo(0,(holder.top-dp(76)).coerceAtLeast(0))}
                }
                "resumed"->{lookup.visibility=View.VISIBLE;hint.text="已恢復送音。";scroll.smoothScrollTo(0,0)}
                "pending"->hint.text="已送出，等待 Live 確認。"
                "shared"->{pending=false;hint.text="Live 已收到摘錄。"}
                "unconfirmed"->{pending=false;hint.text="未確認是否收到，請勿重複分享。"}
            }
        }
        private fun review(){
            clear()
            val call=live ?: return
            hint.text="已暫停送音，通話仍計費。請校對問題。"
            var updating=false
            var refresh:(()->Unit)?=null
            val query=field(transcript.mine().trim().substringAfterLast('\n').takeLast(160),"例如上週跑步、那這週呢？",2){
                invalidate()
                if(!updating)lateCaption=null
                refresh?.invoke()
            }.apply{filters=arrayOf(InputFilter.LengthFilter(160))}
            holder.add(secondary("恢復送音並繼續 Live"){clear();call.command("resume")})
            holder.add(suggestions,top=8)
            fun showCards(automatic:Boolean){
                if(pending){toast("請先等候上次分享結果。");return}
                val folder=vault.tree ?: return
                invalidate()
                suggestions.removeAllViews()
                val id=revision
                fun current()=started && screen==Screen.CALL && live===call && id==revision && vault.tree==folder
                val store=CardStore(applicationContext,folder.toString())
                if(!automatic)lateCaption=null
                hint.text=if(automatic)"已暫停送音，通話仍計費。正在比對一般記憶…" else "只在手機選取一筆，尚未分享。"
                job=scope.launch{
                    try{
                        if(automatic)delay(280)
                        val topic=query.text.toString()
                        val cards=withContext(Dispatchers.IO){
                            val all=store.read().rows
                            if(automatic && all.none{it.privacy==Privacy.NORMAL && it.shareable()})null
                            else if(automatic)Adaptive.recommend(all,topic) else all.filter{it.shareable()}
                        }
                        if(!current())return@launch
                        if(cards.isNullOrEmpty()){
                            hint.text=when{
                                !automatic->"沒有可分享的記憶。"
                                cards==null->"沒有未到期的一般卡。私人卡請手動選取。"
                                topic.isBlank()->"字幕尚未到達，可直接輸入主題。"
                                else->"沒有符合的一般卡。可校對關鍵字或手動選取。"
                            }
                            return@launch
                        }
                        if(automatic)hint.text="手機推薦 ${cards.size} 筆，尚未分享。通話仍計費。"
                        val list=Column()
                        fun draw(keyword:String,limit:Int=8){
                            list.removeAllViews()
                            val found=cards.filter{it.body.contains(keyword,true)||it.kind.title.contains(keyword)}
                            if(found.isEmpty())list.add(label("沒有符合的長期記憶。",14,muted))
                            found.take(limit).forEach { item->
                                list.add(label("${item.kind.title} · ${item.privacy.title} · 第 ${item.version} 版",14,teal,true),top=12)
                                list.add(label(item.body,16,dark),top=6)
                                list.add(secondary("預覽這筆記憶") selectCard@{
                                    if(!current() || pending)return@selectCard
                                    lateCaption=null
                                    confirm("只授權 Live 讀取這一筆？","只傳下方文字給 OpenAI，可能朗讀，送出後無法收回。\n\n${item.body}","同意分享一次"){
                                        if(!current() || pending || isFinishing || isDestroyed)return@confirm
                                        invalidate()
                                        suggestions.removeAllViews()
                                        val grant=revision
                                        job=scope.launch grantJob@{
                                            val body=try{withContext(Dispatchers.IO){store.read().current(item)}}
                                                catch(_:Exception){null}
                                            if(!isActive || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) || revision!=grant || !started || live!==call || screen!=Screen.CALL)return@grantJob
                                            if(body==null || folder!=vault.tree || pending){
                                                hint.text="記憶已變動或無法核對，未分享。"
                                            }else{
                                                pending=true
                                                call.command("share",body)
                                            }
                                        }
                                    }
                                },top=8)
                            }
                            if(found.size>limit)list.add(link("顯示更多"){draw(keyword,limit+8)})
                        }
                        if(automatic)suggestions.add(label("和剛才的話有關 · 尚未分享",15,teal,true))
                        else suggestions.add(card().apply{add(field("","搜尋可分享記憶",1){draw(it.trim())})},top=8)
                        suggestions.add(list)
                        draw("")
                    }catch(_:Exception){if(current())hint.text="無法開啟已確認記憶，未分享。"}
                }
            }
            holder.add(secondary("選取已確認的長期記憶"){showCards(false)},top=8)
            refresh={if(!pending)showCards(true)}
            lateCaption={words->
                val latest=words.trim().substringAfterLast('\n').takeLast(160)
                if(!pending && latest.isNotBlank() && latest!=query.text.toString()){
                    updating=true
                    try{query.setText(latest)}finally{updating=false}
                }
            }
            showCards(true)
            val contextLabel=label("",14,teal,true)
            fun contextText(){
                contextLabel.text=prior?.let { "可追問「更早之前呢？」或「下一步呢？」 · "+it.query.rangeLabel() } ?: "可問上週、昨天或最近 7 天。"
            }
            contextText()
            holder.add(contextLabel,top=8)
            holder.add(link("清除本次查詢脈絡"){invalidate();prior=null;query.setText("");contextText()})
            holder.add(query,top=8)
            holder.add(link("用這個問題重新推薦 · 只在手機比對"){showCards(true)})
            fun ask(decide:Boolean){
                lateCaption=null
                val q=query.text.toString().trim()
                if(q.isBlank() || q.any{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()}){
                    toast("請輸入單行問題。");return
                }
                invalidate()
                val id=revision
                fun current()=started && live===call && revision==id && screen==Screen.CALL
                fun execute(){
                    if(!current())return
                    hint.text=if(decide)"正在分類問題…" else "正在本機搜尋…"
                    job=scope.launch {
                        try{
                            val intent=if(decide)call.decision(q) else "recall"
                            if(!current())return@launch
                            hint.text=when(intent){
                                "listen"->"建議恢復送音，繼續聊。"
                                "draft"->"可按結束並整理日記，先看草稿。"
                                "clarify"->"意圖不明或服務未回覆，可補充主題或直接搜尋。"
                                "recall"->"正在本機搜尋，尚未分享。"
                                else->"沒有執行操作。"
                            }
                            if(intent!="recall")return@launch
                            val anchor=prior
                            val (spec,turn)=withContext(Dispatchers.IO){
                                val folder=requireNotNull(vault.tree)
                                val data=vault.memory(folder)
                                val protected=CardStore(applicationContext,folder.toString()).read().rows
                                    .filter{it.privacy!=Privacy.NORMAL || it.expired()}.mapNotNull{it.source}.toSet()
                                val shelf=data.copy(notes=data.notes.filterNot{it.id in protected})
                                val spec=LiveRecall.plan(q,java.time.LocalDate.now(),anchor,shelf)
                                if(spec.error!=null)return@withContext spec to null
                                HybridIndex(shelf.notes,VectorMemo()){BgeEncoder(applicationContext)}.use {
                                    val found=it.search(spec.topic,spec.from,spec.through,limit=3,promptPrefix=true,
                                        scope=if(spec.planOnly)PassageScope.PLAN else PassageScope.SUMMARY,
                                        exclude=spec.exclude,restrict=spec.restrict)
                                    spec to LiveRecall.turn(spec,found.hits)
                                }
                            }
                            if(!current())return@launch
                            prior=turn ?: anchor?.takeIf{spec.follow && spec.error==null}
                            contextText()
                            hint.text=spec.error ?: (spec.rangeLabel()+" · "+if(turn==null)"找不到相關日記。" else "只在手機顯示，請核對後再分享。")
                            turn?.answers?.forEach { citation->
                                val hit=citation.hit
                                val clip=field(("${hit.note.day}  "+hit.passage).take(120).trimEnd { it.isHighSurrogate() },"分享內容",2){}.apply {
                                    filters=arrayOf(InputFilter.LengthFilter(120))
                                }
                                results.add(clip,top=12)
                                results.add(secondary("預覽分享給 Live"){
                                    val value=clip.text.toString().trim()
                                    if(pending)toast("請等待上次送出結果。")
                                    else if(value.isBlank() || value.any{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()})toast("請使用單行純文字。")
                                    else confirm("將傳給 OpenAI，可能朗讀","只分享以下內容，送出後無法收回。\n\n$value","分享這一段"){
                                        if(current() && clip.text.toString().trim()==value){
                                            invalidate()
                                            pending=true
                                            call.command("share",value)
                                        }
                                    }
                                })
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){if(current())hint.text="無法完成，請檢查電腦服務或日記資料夾。"}
                    }
                }
                if(decide)confirm("付費分類並視需要查本機","只將以下問題經電腦傳給 OpenAI Decisions。日記另行確認。\n\n$q","同意分類"){execute()}
                else execute()
            }
            holder.add(button("用這句話找日記 · 只在手機"){ask(false)},top=8)
            holder.add(secondary("請 Decisions 判斷意圖 · 付費"){ask(true)},top=6)
            holder.add(results)
        }
    }

    private fun startLive() {
        val code=micRequest.takeLive() ?: return
        if(!started || !liveTab || screen!=Screen.HOME || live!=null || speechJob?.isActive==true) return
        notice=""
        transcript=Transcript()
        begin(Screen.CALL,true)
        val stack=body()
        val status=label("連線中…",25,dark,true)
        stack.add(status,top=20)
        stack.add(label("原生 Live  ·  麥克風音訊會送到 OpenAI",14,clay,true),top=8)
        val mine=label("連線完成後就可以說話。",17,dark).apply{maxLines=4;ellipsize=TextUtils.TruncateAt.START}
        val theirs=label("等待回覆…",16,muted).apply{maxLines=4;ellipsize=TextUtils.TruncateAt.START}
        stack.add(card().apply { add(label("我的話",13,teal,true)); add(mine,top=10) },top=24)
        stack.add(card().apply { add(label("拾日",13,teal,true)); add(theirs,top=10) },top=12)
        val end=button("取消連線",clay) { stopLive() }
        val panel=LivePanel()
        stack.add(panel.lookup,top=16)
        stack.add(end,52,top=10)
        stack.add(panel.hint,top=8)
        stack.add(panel.holder,top=8)
        stack.add(label("結束後只根據你的發言整理，可在儲存前校對。",14,muted),top=10)
        try {
            live=LiveLink(root,code,{
                end.text="結束並整理日記"
                panel.lookup.isEnabled=true
                mine.text="今天有什麼想記下來？"
                val startTime=SystemClock.elapsedRealtime()
                timerJob=scope.launch {
                    while(isActive) {
                        val secs=(SystemClock.elapsedRealtime()-startTime)/1000
                        status.text=String.format(Locale.US,"對話中  %02d:%02d  /  05:00",secs/60,secs%60)
                        if(secs>=300) { stopLive(); break }
                        delay(500)
                    }
                }
            },{ part ->
                transcript.add(part)
                if(part.user)panel.topic(transcript.mine().takeLast(160))
                if (part.user) mine.text=transcript.mine().takeLast(170) else theirs.text=transcript.theirs().takeLast(130)
            },{ reason,confirmed ->
                panel.clear()
                live=null; timerJob?.cancel()
                if(!isDestroyed && !isFinishing) {
                    val success=confirmed && (reason=="close_requested" || reason=="remote_hangup" || reason=="closed")
                    notice=if (success) "" else when(reason) {
                        "gateway" -> "找不到 USB 服務，請先在電腦開啟拾日連線服務。"
                        "pair" -> "配對碼不正確或已失效，請重新配對。"
                        "cancelled" -> "已取消連線。"
                        "permission" -> "未取得麥克風權限。"
                        "service" -> "Live 服務未接受請求，請確認金鑰、模型權限及額度。"
                        else -> "對話中斷，字幕可能不完整。請核對內容及 API 用量。"
                    }
                    closed(if(success) Origin.LIVE else Origin.PARTIAL,success)
                }
            },onState=panel::state)
            live?.connect()
        } catch (_:Exception) {
            live?.abort("webrtc")
            if(screen==Screen.CALL) {notice="無法啟動 WebRTC，請確認 Android System WebView 可用。"; home()}
        }
    }
    private fun stopLive() {
        timerJob?.cancel()
        busy("正在結束對話", "麥克風即將關閉，正在接收最後一段字幕。")
        live?.stop()
    }
    private fun closed(origin:Origin, complete:Boolean) {
        val user=transcript.mine()
        if(user.isBlank()) {
            if(notice.isBlank()) notice="沒有收到你的發言，不會產生空白日記。"
            home()
            return
        }
        val note=Entry(LocalDateTime.now(),origin,user)
        if (complete && user.length<=6000) summarize(note)
        else {
            entry=note; draft=Draft("",""); elapsed=0
            errorNote=if(complete) "這段超過 6000 字。原文已保留，請自行填寫摘要。" else notice
            preview()
        }
    }
    private fun busy(title:String,message:String,cancel:(()->Unit)?=null):TextView {
        begin(Screen.BUSY,entry?.source!=Origin.DEMO)
        banner(title,"拾日  /  DAYBOOK")
        val stack=body()
        stack.add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true },10,top=28)
        val status=label(message,16,muted)
        stack.add(status,top=16)
        if(cancel!=null) stack.add(link("取消辨識",cancel),top=14)
        return status
    }
    private fun summarize(note:Entry) {
        if (inference?.isCompleted==false) return
        notice=""; errorNote=""; draft=null; entry=note; elapsed=0
        val status=busy("把片刻整理成日記","正在核對手機裡的 Gemma 4 E2B…")
        val stack=body()
        stack.add(secondary("停止整理，改用手寫") {
            model?.cancel(); inference?.cancel()
        },top=8)
        inference=scope.launch {
            val startedAt=SystemClock.elapsedRealtime()
            var loaded=false
            try {
                check(checking?.await()==true)
                loaded=true
                status.setText(R.string.loading_model)
                val local=LocalModel(applicationContext,false)
                model=local
                draft=withContext(Dispatchers.IO) {
                    local.use { it.summarize(note.original) { msg ->
                        status.post { status.text=getString(R.string.local_progress,msg) }
                    } }
                }
                elapsed=SystemClock.elapsedRealtime()-startedAt
            } catch (e:Exception) {
                errorNote=when {
                    !loaded -> "模型尚未通過驗證。可以手寫摘要，或回到設定匯入模型。"
                    e is CancellationException -> "整理已停止，請手動填寫摘要。"
                    else -> "手機無法完成整理，請手動填寫摘要。沒有改用雲端。"
                }
                draft=Draft("","")
            } finally {
                model=null
                if(!isDestroyed && !isFinishing) preview()
            }
        }
    }
    private fun preview() {
        val note=entry ?: return home()
        val result=draft ?: return
        begin(Screen.PREVIEW,note.source!=Origin.DEMO)
        val stack=body()
        stack.add(label("確認日記",25,dark,true),top=10)
        val time=if(elapsed>0) "  ·  手機整理 %.1f 秒".format(elapsed/1000.0) else "  ·  手動編輯"
        stack.add(label(note.source.label+time,14,teal),top=6)
        if(errorNote.isNotBlank()) stack.add(label(errorNote,15,clay),top=12)
        val card=card()
        card.add(label("今天想留下的事",14,teal,true))
        card.add(field(result.summary,"請填寫摘要",2) { value -> draft=draft?.copy(summary=value) }
            .apply{contentDescription="日記摘要"},top=6)
        card.add(View(this).apply { setBackgroundColor(border) },1,top=10)
        card.add(label("下一步",14,teal,true),top=14)
        card.add(field(result.plan,"沒有計畫可留白",1) { value -> draft=draft?.copy(plan=value) }
            .apply {contentDescription="日記下一步"},top=4)
        stack.add(card,top=15)
        val source=card()
        source.add(label("我的原文",14,teal,true))
        source.add(label(note.original,15,dark).apply {setTextIsSelectable(true)},top=6)
        if(note.source!=Origin.TEXT && note.source!=Origin.DICTATION && transcript.theirs().isNotBlank()) {
            source.add(label("AI 回覆  ·  不寫入日記",14,muted,true),top=15)
            source.add(label(transcript.theirs(),15,muted),top=5)
        }
        source.visibility=View.GONE
        val expand=link("核對原文  ﹀") {}
        expand.setOnClickListener {
            val show=source.isGone
            source.visibility=if(show) View.VISIBLE else View.GONE
            expand.text=if(show) "收起原文  ︿" else "核對原文  ﹀"
        }
        stack.add(expand,top=6)
        stack.add(source,top=2)
        stack.add(CheckBox(this).apply {
            text="附上我的原文"; textSize=15f; setTextColor(dark)
            isChecked=originalIncluded; setOnCheckedChangeListener { _,v-> originalIncluded=v }
        },48)
        val path=vault.title
        stack.add(label("儲存位置",13,muted,true),top=8)
        stack.add(secondary(path ?: "選擇 Obsidian 日記資料夾") { chooseTree() },top=8)
        stack.add(label("請核對 AI 整理的內容。確認後只會新增一篇 Markdown，不會改寫既有日記。",14,muted),top=12)
        stack.add(button("確認並儲存") {
            if(draft?.summary.isNullOrBlank()) toast("請先填寫摘要。")
            else if(vault.tree==null) chooseTree()
            else if(!saving) confirm("新增一篇日記？","將在 ${vault.title} 建立\n${note.filename}\n\n此為明文 Markdown，資料夾若啟用同步，其他裝置也可能讀取。","新增日記") { save() }
        },56,top=14)
        stack.add(link("改用 Obsidian 接收文字") { sendToObsidian() },top=6)
        stack.add(link("放棄草稿") { discard() })
    }

    private fun sendToObsidian() {
        val note=entry ?: return
        val result=draft ?: return
        if (result.summary.isBlank()) { toast("請先填寫摘要。"); return }
        confirm("交給 Obsidian？","將分享這份 Markdown 文字給手機上的 Obsidian。請在 Obsidian 選擇儲存庫和儲存方式。拾日不會另外寫檔，無法代為確認匯入結果。","分享文字") {
            val share=Intent(Intent.ACTION_SEND).apply {
                setPackage("md.obsidian")
                type="text/plain"
                putExtra(Intent.EXTRA_SUBJECT,note.filename.removeSuffix(".md"))
                putExtra(Intent.EXTRA_TEXT,note.markdown(result,originalIncluded))
            }
            runCatching { startActivity(share) }.onFailure { toast("請安裝支援分享的 Obsidian，或改用資料夾。") }
        }
    }

    private fun suggestMemory(stack:LinearLayout,note:Entry,draft:Draft){
        val folder=vault.tree ?: return
        val block=card()
        val status=label("正在手機上找值得記住的事…",15,teal,true)
        block.add(status)
        stack.add(block,top=12)
        val store=CardStore(applicationContext,folder.toString())
        adaptiveJob=scope.launch{
            try{
                val (before,idea)=withTimeout(90000){withContext(Dispatchers.IO){
                    val state=store.read()
                    check(note.id !in state.hidden && state.rows.none{it.source==note.id})
                    ModelFile.verify(applicationContext)
                    LocalModel(applicationContext,false).use{engine->
                        adaptiveModel=engine
                        try{
                            ensureActive()
                            engine.start()
                            state to Adaptive.propose(draft.summary,state.rows){engine.infer(it).text}
                        }finally{if(adaptiveModel===engine)adaptiveModel=null}
                    }
                }}
                ensureActive()
                if(!started || screen!=Screen.SAVED || vault.tree!=folder)return@launch
                if(idea==null){block.isGone=true;return@launch}
                val prior=idea.related
                status.text=when{
                    idea.outdated->"這件事可能已結束，先不記住。"
                    prior!=null->"這和以前記下的內容可能不同"
                    else->"要我記住這件事嗎？"
                }
                block.add(label(idea.text,17,dark),top=8)
                if(prior!=null)block.add(label("先前記憶　"+prior.body,15,clay),top=8)
                if(idea.outdated || prior!=null){
                    block.add(secondary("查看與更正原有記憶"){openMemory(false,cards=true)},top=8)
                }
                if(!idea.outdated){
                    val days=if(idea.short || idea.kind==Kind.PLAN)7 else 90
                    val until=java.time.LocalDate.now().plusDays(days.toLong())
                    val level=prior?.privacy?.takeIf{it==Privacy.LOCAL} ?: Privacy.MANUAL
                    val action=if(prior==null)"記住這一句" else "用新內容取代舊記憶"
                    block.add(button(action){
                        confirm(action,idea.text+"\n\n"+idea.kind.title+" · "+level.title+" · $until 起失效。"+
                            (if(prior!=null)"舊記憶不保留，舊來源將排除。" else ""),"確認"){
                            if(saving || !started || screen!=Screen.SAVED || vault.tree!=folder)return@confirm
                            saving=true
                            scope.launch{
                                try{
                                    withContext(Dispatchers.IO){
                                        check(vault.memory(folder,true).notes.any{it.id==note.id && idea.text in it.summary})
                                        store.update{current->
                                            check(before==current && folder==vault.tree)
                                            val base=if(prior!=null)current.forget(prior) else current
                                            base.save(null,idea.kind,idea.text,note.id,privacy=level,until=until)
                                        }
                                    }
                                    block.removeAllViews()
                                    block.add(label("已記住，可在長期記憶調整期限。",16,teal,true))
                                }catch(_:Exception){toast("未確認寫入，請到長期記憶核對。")}
                                finally{saving=false}
                            }
                        }
                    },top=12)
                }
                block.add(link("略過"){block.isGone=true})
            }catch(_:Exception){block.isGone=true}
            catch(_:LinkageError){block.isGone=true}
        }
    }

    private fun save() {
        val note=entry ?: return
        val result=draft ?: return
        if(saving || result.summary.isBlank()) return
        saving=true
        busy("儲存日記","正在回讀並核對 Markdown。")
        scope.launch {
            try {
                val (file,link)=withContext(Dispatchers.IO) {
                    val name=vault.create(note,result,originalIncluded)
                    // Opening is optional. A failed link must not invite a duplicate write.
                    name to runCatching { vault.linkForObsidian(name) }.getOrNull()
                }
                clearDraft()
                begin(Screen.SAVED,true)
                banner("這一刻，留下來了。","已儲存  /  MARKDOWN")
                val stack=body()
                stack.add(label("已回讀確認",16,teal,true),top=20)
                if(note.source in listOf(Origin.TEXT,Origin.DICTATION,Origin.LIVE))suggestMemory(stack,note,result)
                stack.add(label("${vault.title}\n$file",16,dark),top=8)
                stack.add(label("用 Obsidian 開啟這個資料夾所在的筆記庫，就可以查看新日記。",15,muted),top=13)
                link?.let {
                    stack.add(secondary("在 Obsidian 開啟") { openNote(it) },top=16)
                }
                stack.add(secondary("從日記整理跨日記憶"){openMemory(false,personal=true)},top=12)
                stack.add(button("回到首頁"){ home() },top=24)
            } catch (_:Exception) {
                if(isActive) {
                    errorNote="寫入或回讀未確認。請先在資料夾檢查是否有部分檔案，草稿仍保留。"
                    preview()
                }
            } finally { saving=false }
        }
    }
    private fun clearDraft() {
        if(entry?.source in listOf(Origin.TEXT, Origin.DICTATION) && screen==Screen.BUSY) { text="";spoken=false }
        entry=null; draft=null; notice=""; errorNote=""; transcript=Transcript()
        originalIncluded=false; liveTab=false
    }
    private fun discard() = confirm("放棄這份草稿？","尚未儲存的對話與摘要會從畫面移除。","放棄"){
        clearDraft(); home()
    }
    private fun goBack() {
        when (screen) {
            Screen.HOME -> if(liveTab) {liveTab=false;home()} else moveTaskToBack(true)
            Screen.PREVIEW -> discard()
            Screen.CALL -> stopLive()
            Screen.RECORD -> cancelDictation()
            Screen.BUSY -> if(speechJob?.isActive==true) cancelDictation() else toast("請稍候，工作正在進行。")
            else -> home()
        }
    }

    override fun onStart() {
        super.onStart()
        started=true
        if(returningFromReview) returningFromReview=false else scheduleForegroundCheck()
    }
    override fun onPause() {
        micRequest.interruptCheck()
        if (speechJob?.isActive==true) cancelDictation()
        super.onPause()
    }
    override fun onStop() {
        stopAgent()
        micRequest.clear()
        started=false; autoCheck?.cancel()
        live?.abort()
        super.onStop()
    }
    override fun onDestroy() {
        timerJob?.cancel(); model?.cancel(); scope.cancel(); live?.abort()
        super.onDestroy()
    }
}
