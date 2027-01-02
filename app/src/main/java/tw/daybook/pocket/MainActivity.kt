package tw.daybook.pocket

import android.Manifest
import android.net.Uri
import tw.daybook.memory.LearnedTerm
import tw.daybook.memory.TermState
import tw.daybook.memory.Turn
import tw.daybook.memory.WorkflowEngine
import tw.daybook.memory.WorkflowReport
import tw.daybook.memory.StopReason
import tw.daybook.memory.Mode
import tw.daybook.memory.Outcome
import tw.daybook.memory.RoutingContext
import tw.daybook.memory.RecallPath
import tw.daybook.memory.ReminderWindow
import tw.daybook.memory.DecisionApproval
import tw.daybook.memory.WorkflowTask
import tw.daybook.memory.UserLookup
import tw.daybook.memory.Preview as MemoryPreview
import tw.daybook.memory.SessionScope
import androidx.core.view.isGone
import androidx.core.content.edit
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
import kotlinx.coroutines.sync.withLock

class MainActivity : BookActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private var live: LiveLink? = null
    private var shownShortcut:LocalShortcut?=null
    private var lastRoutes=""
    private var lastLiveReport:WorkflowReport?=null
    private var closeLivePreview:(()->Unit)?=null
    private var transcript = Transcript()
    private val micRequest = MicRequest()
    private var timerJob: Job? = null
    private var inference: Job? = null
    private var adaptiveJob:Job?=null
    @Volatile private var adaptiveModel:LocalModel?=null
    private fun stopAgent(){
        stopReview()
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
    /** Offered after dictation, never applied to a diary without a tap. */
    private var replacements=emptyList<LearnedTerm>()
    private var elapsed = 0L
    private var space=Space.WRITE
    private val liveTab get()=space==Space.CHAT
    private var enrolling:Job?=null
    private var reviewJob:Job?=null
    private var reviewRunner:PersonalRunner?=null
    private fun stopReview(){
        reviewJob?.cancel()
        reviewRunner?.cancel()
        reviewRunner=null
    }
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
            if(granted && started && screen==Screen.HOME && PocketAgent.canRecord(space)) record()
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
        lastLiveReport=null
        lastRoutes=""
        shownShortcut=null
        begin(Screen.HOME, text.isNotBlank() || space!=Space.WRITE)
        val date=LocalDateTime.now().format(DateTimeFormatter.ofPattern("M 月 d 日    EEEE",Locale.TAIWAN))
        banner(space.headline,date,compact=space==Space.WRITE && vault.tree!=null)
        val stack=body()
        stack.add(LinearLayout(this).apply {
            background=box(Color.rgb(232,235,225),20)
            setPadding(dp(4),dp(4),dp(4),dp(4))
            for(item in Space.entries){
                val active=item==space
                val tab=button(item.title,if(active)teal else Color.TRANSPARENT,if(active)white else muted){
                    if(item!=space){
                        notice=""
                        space=item
                        home()
                    }
                }.apply {
                    isSelected=active
                    setPadding(dp(2),dp(6),dp(2),dp(6))
                    minHeight=dp(48)
                }
                add(tab,weight=1f)
            }
        },top=15)
        if(notice.isNotBlank())stack.add(label(notice,14,clay),top=12)
        val ready=LocalModel.path(this).length()==LocalModel.SIZE
        if(!ready && space!=Space.REVIEW){
            stack.add(secondary("設定手機上的整理助手"){selectModel()},top=14)
            stack.add(label("匯入 Gemma 4 後，就能離線整理。也可以先寫字。",13,muted),top=6)
        }
        when(space){
            Space.WRITE->{
                val shortcuts=Column().apply{isGone=text.isNotEmpty()}
                val note=card()
                val count=label(getString(R.string.input_count,text.length),12,muted)
                val edit=field(text,"今天有哪個片刻，讓你想多停一下？",4){ value->
                    text=value
                    shortcuts.isGone=value.isNotEmpty()
                    count.text=getString(R.string.input_count,value.length)
                    if(value.isBlank())spoken=false
                    if(value.isNotBlank())window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                edit.contentDescription="日記原文"
                note.add(edit)
                note.add(View(this).apply{setBackgroundColor(border)},1,top=8)
                note.add(LinearLayout(this).apply{
                    gravity=Gravity.CENTER_VERTICAL
                    addView(iconButton("用說的",R.drawable.ic_mic){askDictation()},Row(dp(126),dp(48)))
                    add(count.apply{gravity=Gravity.END},weight=1f,gap=6)
                },top=12)
                stack.add(note,top=16)
                for(word in replacements.filter {it.heard in text})stack.add(
                    secondary("把「${word.heard}」改成「${word.meant}」"){text=text.replace(word.heard,word.meant);home()},top=8)
                stack.add(button("幫我整理成日記"){
                    when{
                        text.isBlank()->{edit.requestFocus();toast("先寫下一句話，或按「用說的」。")}
                        text.length>6000->toast("每篇最多 6000 字，請先分段。")
                        else->summarize(Entry(LocalDateTime.now(),if(spoken)Origin.DICTATION else Origin.TEXT,text))
                    }
                },top=14)
                stack.add(label("口述每段 25 秒，聲音留在手機。整理後由你確認。",13,muted).apply{gravity=Gravity.CENTER},top=10)
                if(vault.tree==null)stack.add(link("選擇日記資料夾"){chooseTree()},top=8)
                else {
                    val third=vault.homeChoice.shown
                    shownShortcut=third
                    shortcuts.add(LinearLayout(this).apply{
                        fun entry(name:String,go:()->Unit)=secondary(name,go).apply{
                            setPadding(dp(3),dp(5),dp(3),dp(5))
                            textSize=14f
                        }
                        add(entry("問我的日記"){openMemory(false,chat=true)},weight=1f)
                        add(entry("我的長期記憶"){openMemory(false,cards=true)},weight=1.12f,gap=6)
                        add(entry(third.title){openShortcut(third)},weight=.96f,gap=6)
                    })
                    if(ready && DeviceIdentity.registered(this))shortcuts.add(quickLiveCard(),top=12)
                    stack.add(shortcuts,top=12)
                }
                scheduleForegroundCheck()
            }
            Space.CHAT->chatPanel(stack,ready)
            Space.REVIEW->reviewPanel(stack)
        }
    }

    private fun quickLiveCard():View {
        val shown=selectedSkills()
        return card().apply{
            add(label("快速 Live　·　雲端語音",16,dark,true))
            add(label(LiveHarness.disclosure(shown),14,clay),top=6)
            add(secondary(LiveHarness.QUICK_BUTTON){
                if(hasWindowFocus() && quickEligible() && selectedSkills()==shown)
                    approveLive(DeviceIdentity.PRIVATE,true,shown)
            }.apply{filterTouchesWhenObscured=true},top=10)
        }
    }

    private fun quickEligible()=vault.tree!=null && LiveHarness.quickAllowed(space,text,
        DeviceIdentity.registered(this),LocalModel.path(this).length()==LocalModel.SIZE)

    private fun selectedSkills():Set<LiveSkill> {
        val prefs=getSharedPreferences("live-skills",MODE_PRIVATE)
        return try {LiveSkill.fromIds(prefs.getStringSet("enabled",null))}
        catch(_:ClassCastException){emptySet()}
    }

    private fun skillPicker():Button {
        fun title()=when(val count=selectedSkills().size){
            0->"自動搜尋範圍 · 已關閉"
            else->"自動搜尋範圍 · $count 項"
        }
        return link(title()){
            val current=selectedSkills()
            val kinds=LiveSkill.entries
            val checked=BooleanArray(kinds.size){kinds[it] in current}
            android.app.AlertDialog.Builder(this).setTitle("提問時，手機可以自動找什麼？")
                .setMultiChoiceItems(kinds.map{it.title}.toTypedArray(),checked){_,i,selected->
                    checked[i]=selected
                }
                .setNegativeButton("取消",null)
                .setPositiveButton("套用範圍"){_,_->
                    val ids=kinds.filterIndexed{i,_->checked[i]}.map{it.id}.toSet()
                    getSharedPreferences("live-skills",MODE_PRIVATE).edit { putStringSet("enabled",ids) }
                    if(screen==Screen.HOME && liveTab && live==null)home()
                }.show()
        }
    }

    private fun chatPanel(stack:LinearLayout,ready:Boolean){
        fun start(code:String){
            if(!ready)toast("請先匯入手機模型。") else askLive(code)
        }
        val paired=DeviceIdentity.registered(this)
        stack.add(card().apply{
            add(label("即時語音",19,dark,true))
            add(label("問起過去，手機會幫你找記憶。可以接著問，結束後只用你的話整理草稿。",15,muted),top=8)
            if(paired){
                add(button("開始聊一聊"){start(DeviceIdentity.PRIVATE)},top=14)
            }else if(DeviceIdentity.available){
                add(secondary("第一次使用 · 連結這支手機"){pairDevice()},top=14)
            }
            add(label("Live 1.2 會把聲音傳給 OpenAI，按時間計費，每通最多 5 分鐘。分享記憶前會請你確認。",13,clay),top=10)
            add(skillPicker(),top=6)
            add(label("每通最多自動讀取 ${LiveHarness.READ_LIMIT} 次、分享 ${LiveHarness.SHARE_LIMIT} 筆。暫停送音後也能手動選取。",13,muted))
        },top=16)
        stack.add(card().apply{
            add(label("只在手機聊",18,dark,true))
            add(label("用語音或文字問過去的事，從日記裡找答案。",14,muted),top=6)
            add(iconButton("問我的日記",R.drawable.ic_chat){openMemory(false,chat=true)},top=12)
        },top=12)
        val usb=card().apply{
            add(label("接上 USB，在電腦開啟 Live-Input.cmd，再輸入配對碼。",14,muted))
            val pair=passcode("8 位配對碼",8)
            add(pair,top=10)
            add(secondary("透過電腦開始對話"){
                val code=pair.text.toString()
                if(!code.matches(Regex("[0-9]{8}")))toast("請輸入 8 位配對碼。")
                else{pair.text.clear();start(code)}
            },top=10)
        }
        usb.isGone=DeviceIdentity.available
        if(DeviceIdentity.available)stack.add(link("改用電腦配對"){usb.isGone=!usb.isGone},top=6)
        stack.add(usb,top=8)
    }
    private fun passcode(title:String,length:Int)=field("",title,1){}.apply{
        inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        isSingleLine=true
        filters=arrayOf(InputFilter.LengthFilter(length))
        background=box(paper,12)
        setPadding(dp(14),dp(12),dp(14),dp(12))
        contentDescription=title
    }
    private fun pairDevice(){
        if(!DeviceIdentity.available || enrolling?.isActive==true)return
        val panel=Column().apply{setPadding(dp(22),dp(6),dp(22),0)}
        panel.add(label("只在首次設定時，輸入你在電腦上產生的 12 位登記碼。請勿輸入 API 金鑰。",15,muted))
        val pin=passcode("12 位登記碼",12)
        panel.add(pin,top=12)
        val result=label("完成後，日常通話不需要連接電腦。",14,teal)
        panel.add(result,top=12)
        val dialog=android.app.AlertDialog.Builder(this).setTitle("連結私人語音服務")
            .setView(panel).setNegativeButton("取消",null).setPositiveButton("連結",null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        val ok=dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        val cancel=dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
        ok.setOnClickListener{
            val code=pin.text.toString()
            if(!code.matches(Regex("[0-9]{12}"))){result.setText(R.string.pair_digits);return@setOnClickListener}
            pin.text.clear()
            ok.isEnabled=false;cancel.isEnabled=false;pin.isEnabled=false
            dialog.setCancelable(false)
            result.text="正在驗證這支手機…"
            enrolling=scope.launch{
                try{
                    withContext(Dispatchers.IO){
                        Gateway.register(code)
                        check(DeviceIdentity.mark(applicationContext,true))
                    }
                    dialog.dismiss()
                    if(!isDestroyed && !isFinishing){
                        notice="手機已連結。可以拔掉 USB，直接開始對話。"
                        if(screen==Screen.SETTINGS)settings() else home()
                    }
                }catch(e:Exception){
                    if(!isActive)return@launch
                    result.text=if(e is GatewayFailure && e.status==403)
                        "登記碼錯誤、過期或已使用。請核對電腦端設定。"
                        else "沒有完成連結，請確認網路、手機解鎖與私人服務設定。"
                    ok.isEnabled=true;cancel.isEnabled=true;pin.isEnabled=true
                    dialog.setCancelable(true)
                }
            }
        }
    }

    private fun reviewPanel(stack:LinearLayout){
        val panel=card()
        stack.add(panel,top=16)
        val folder=vault.tree
        if(folder==null){
            panel.add(label("從你的第一篇日記開始",18,dark,true))
            panel.add(label("選好資料夾後，拾日會在手機上找出不同日子裡的共同主題。",15,muted),top=8)
            panel.add(secondary("選擇日記資料夾"){chooseTree()},top=12)
            return
        }
        val today=java.time.LocalDate.now()
        val status=label("正在找最近反覆出現的事…",16,teal,true)
        panel.add(status)
        panel.add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true},8,top=18)
        fun idle(message:String){
            panel.removeAllViews()
            panel.add(label(message,15,muted))
            panel.add(link("重新回顧"){home()},top=8)
        }
        panel.add(link("停止整理"){stopReview();idle("已停止，沒有寫入日記。")},top=8)
        fun cite(note:MemoryNote){
            panel.add(label(note.day.toString(),13,teal,true),top=14)
            panel.add(label(note.summary,16,dark),top=4)
            panel.add(link("看這篇日記"){
                scope.launch {
                    val uri=withContext(Dispatchers.IO){runCatching{vault.linkForObsidian(note.file)}.getOrNull()}
                    if(started && screen==Screen.HOME && space==Space.REVIEW && vault.tree==folder && hasWindowFocus()){
                        if(uri==null)toast("找不到日記連結。") else openNote(uri)
                    }
                }
            })
        }
        val predecessor=reviewJob
        val runner=PersonalRunner(applicationContext)
        reviewRunner=runner
        reviewJob=scope.launch {
            try {
                predecessor?.join()
                val choice=withTimeout(90000){withContext(Dispatchers.IO){
                    PocketAgent.review(today,vault.memory(folder,true))
                }}
                val plan=choice.plan
                val review=if(plan==null || checking?.await()!=true)null else withContext(Dispatchers.IO){
                    runner.execute(plan){stage->status.post{
                        if(reviewRunner===runner)status.text=when{
                            stage.startsWith("1")->"在不同日子裡找線索…"
                            stage.startsWith("2")->"正在對照前後的變化…"
                            else->"挑一句值得想想的問題…"
                        }
                    }}
                }
                ensureActive()
                if(review!=null && !withTimeout(90000){withContext(Dispatchers.IO){
                    review.plan.matches(java.time.LocalDate.now(),vault.memory(folder,true))
                }})throw Vault.Changed()
                if(!started || screen!=Screen.HOME || space!=Space.REVIEW || reviewRunner!==runner)return@launch
                if(vault.tree!=folder || today!=java.time.LocalDate.now())throw Vault.Changed()
                panel.removeAllViews()
                if(review!=null){
                    panel.add(label("近 ${review.plan.days} 天  /  ${review.plan.topic}",14,teal,true))
                    panel.add(label(review.question,21,dark,true),top=10)
                    cite(review.pair.first)
                    cite(review.pair.second)
                    if(review.accepted<3)panel.add(label("部分內容由手機依原句與日期選出。",13,muted),top=6)
                }else{
                    panel.add(label(if(choice.recent.isEmpty())"這一年還沒有可回顧的日記" else "最近留下的片刻",18,dark,true))
                    panel.add(label(if(plan!=null)"請先匯入模型，這裡先顯示日記原句。"
                        else "累積不同日期、相近主題的日記後，這裡會自動整理變化。",14,muted),top=8)
                    choice.recent.forEach(::cite)
                }
                if(choice.partial)panel.add(label("部分日記未納入。",13,clay),top=8)
            }catch(e:Exception){
                if(isActive && reviewRunner===runner)idle(if(e is Vault.Changed)"日記內容已變動。" else "這次未能完成回顧，請檢查資料夾或手機模型。")
            }catch(_:LinkageError){if(isActive)idle("手機模型暫時無法載入。")}
        }
        stack.add(secondary("我的長期記憶"){openMemory(false,cards=true)},top=14)
        val more=Column().apply{isGone=true}
        stack.add(link("找一篇日記或選擇回顧期間"){more.isGone=!more.isGone},top=6)
        stack.add(more)
        more.add(iconButton("搜尋日記",R.drawable.ic_find){openShortcut(LocalShortcut.SEARCH)})
        more.add(iconButton("看看主題之間的關聯",R.drawable.ic_graph){openShortcut(LocalShortcut.GRAPH)},top=8)
        more.add(secondary("自選主題與另存跨日回顧"){openShortcut(LocalShortcut.PERSONAL)},top=8)
        fun period(title:String,icon:Int,action:()->Unit)=secondary(title,action).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(0,icon,0,0)
            compoundDrawablePadding=dp(4)
            setPadding(dp(4),dp(10),dp(4),dp(10))
        }
        more.add(LinearLayout(this).apply{
            add(period("每日",R.drawable.ic_reflect){openShortcut(LocalShortcut.DAY)},weight=1f)
            add(period("每週",R.drawable.ic_week){openShortcut(LocalShortcut.WEEK)},weight=1f,gap=8)
            add(period("每月",R.drawable.ic_month){openShortcut(LocalShortcut.MONTH)},weight=1f,gap=8)
        },top=8)
    }
    private fun openShortcut(item:LocalShortcut){
        val before=vault.homeChoice
        when(item){
            LocalShortcut.SEARCH->openMemory(false)
            LocalShortcut.GRAPH->openMemory(false,graph=true)
            LocalShortcut.PERSONAL->openMemory(false,personal=true)
            LocalShortcut.DAY->openMemory(true)
            LocalShortcut.WEEK->openMemory(false,weekly=true)
            LocalShortcut.MONTH->openMemory(false,monthly=true)
        }
        // Visits from schedules, configuration, capture, Live and other tasks never enter this path.
        if(before.learning && vault.tree!=null)vault.homeChoice=before.open(item)
    }

    private fun shortcutSettings(stack:LinearLayout){
        if(vault.tree==null)return
        val current=vault.homeChoice
        val mode=if(current.learning)"依使用習慣調整" else "固定"
        val block=card()
        block.add(label("首頁捷徑　·　"+current.shown.title,17,dark,true))
        block.add(label("目前$mode。開啟學習後，只在手機累計六個本機入口的使用次數，不記內容或時間。改為固定或還原預設會清除計數。",14,muted),top=6)
        block.add(secondary("選擇首頁捷徑"){
            val choices=LocalShortcut.entries
            val names=(choices.map{it.title}+"依使用習慣調整").toTypedArray()
            var selected=if(current.learning)choices.size else current.shown.ordinal
            val folder=vault.tree
            fun saveChoice(value:HomeChoice){
                if(!started || screen!=Screen.SETTINGS || folder==null || folder!=vault.tree)return
                vault.homeChoice=value
                settings()
            }
            android.app.AlertDialog.Builder(this).setTitle("第三個首頁捷徑")
                .setSingleChoiceItems(names,selected){_,position->selected=position}
                .setPositiveButton("套用捷徑"){_,_->
                    saveChoice(when{
                        selected<choices.size->HomeChoice.pin(choices[selected])
                        current.learning->current
                        else->HomeChoice.learn()
                    })
                }
                .setNeutralButton("還原預設"){_,_->saveChoice(HomeChoice.pin(LocalShortcut.SEARCH))}
                .setNegativeButton("取消",null).create().also{
                    it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    it.show()
                }
        },top=10)
        stack.add(block,top=12)
    }

    private fun settings() {
        begin(Screen.SETTINGS, true)
        val stack=body()
        stack.add(label("日記設定",26,dark,true),top=12)
        shortcutSettings(stack)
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
        val paired=DeviceIdentity.registered(this)
        stack.add(label(when{
            paired->"這支手機已連結私人服務。每通取得一次性授權，不需電腦。"
            DeviceIdentity.available->"首次連結後，手機就能獨立通話。"
            else->"此版本未配置私人服務，可用電腦的 Live-Input.cmd 配對。"
        },14,muted),top=7)
        if(DeviceIdentity.available)stack.add(secondary(if(paired)"重新登記手機" else "連結私人語音服務"){pairDevice()},top=8)
        stack.add(label("Live 原音透過 WebRTC 送至 OpenAI。只有你確認的摘錄會分享。請在私人服務端撤銷遺失裝置。",14,muted),top=8)
        stack.add(link("用虛構對話試一次 · 全程離線"){demo()},top=8)
        stack.add(label("拾日  ${BuildConfig.VERSION_NAME}  ·  個人測試版",12,muted),top=19)
    }

    private fun openMemory(reflect:Boolean,automatic:Boolean=false,chat:Boolean=false,weekly:Boolean=false,
                           monthly:Boolean=false,graph:Boolean=false,personal:Boolean=false,cards:Boolean=false) {
        if (vault.tree==null) {
            confirm("先連接日記資料夾","請選擇手機中存放拾日日記的資料夾，再開啟檢索或反思。","選擇資料夾"){chooseTree()}
            return
        }
        stopReview()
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
        if(!started || screen!=Screen.HOME || !PocketAgent.canRecord(space) || (vault.autoHour==null && vault.weekHour==null && vault.monthHour==null)) return
        autoCheck=scope.launch {
            delay(700)
            while(isActive && started && screen==Screen.HOME && PocketAgent.canRecord(space)) {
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
        if(speechJob?.isActive==true || micRequest.waitingForLocal || live!=null || !PocketAgent.canRecord(space)) return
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
        if (screen!=Screen.HOME || !started || !PocketAgent.canRecord(space) || live!=null || speechJob?.isActive==true) return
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
                replacements=withContext(Dispatchers.IO){
                    val folder=vault.tree ?: return@withContext emptyList()
                    WordStore(applicationContext,folder.toString()).readOrEmpty().terms
                        .filter {it.state==TermState.ACTIVE && it.heard in result.first}.take(2)
                }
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
        val via=if(code==DeviceIdentity.PRIVATE)"私人服務" else "電腦配對"
        val shown=selectedSkills()
        confirm("開始即時語音？","透過$via 建立連線，原音會傳給 OpenAI 並計費。請勿說出私密資訊。每通最多 5 分鐘，離開畫面會中止。${LiveSkill.notice(shown)}逐筆同意才分享，草稿確認後才寫入。","同意並連線") {
            approveLive(code,false,shown)
        }
    }

    private fun approveLive(code:String,quick:Boolean,shown:Set<LiveSkill>) {
        val ticket=micRequest.checkLive()
        autoCheck?.cancel()
        scope.launch {
            val verified=checking?.await()==true
            val samePage=if(quick)quickEligible() && code==DeviceIdentity.PRIVATE else liveTab
            if(!started || screen!=Screen.HOME || !samePage || selectedSkills()!=shown ||
                !micRequest.ready(ticket,code,quick,shown))return@launch
            if(!verified){micRequest.clear();toast("請先在設定確認模型。");return@launch}
            if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) startLive()
            else requestMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private inner class LivePanel(private val skills:Set<LiveSkill>,private val quick:Boolean) {
        val holder=Column()
        val hint=label("",14,clay,true)
        val results=Column()
        private val suggestions=Column()
        val lookup=secondary("暫停送音 · 手動查詢"){pauseLive()}.apply{isEnabled=false}
        private val references=IntentReferences()
        private val paths=CallPaths()
        private val reminders=ReminderWindow(SystemClock::elapsedRealtime)
        private var notices=0
        private val approvals=DecisionApproval(SystemClock::elapsedRealtime)
        private var decisionDialog:android.app.AlertDialog?=null
        private var reviewRequested=false
        private var requestedPreview:PausePreview?=null
        private fun decisionsReady(call:LiveLink)=call.decisionAvailable && approvals.available && !pending
        private fun routing(call:LiveLink):RoutingContext {
            val power=getSystemService(PowerManager::class.java)
            val local=power!=null && !power.isPowerSaveMode &&
                power.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE
            return RoutingContext(semantic=local,allowDecisionReview=decisionsReady(call))
        }
        private fun pauseLive(edit:Boolean=false,preview:LiveUtterance?=null){
            if(!foreground() || lookup.isGone || !lookup.isEnabled)return
            resetAgent()
            reviewRequested=edit
            requestedPreview=preview?.let { PausePreview(it,SystemClock.elapsedRealtime()) }
            lookup.isEnabled=false
            live?.microphone(true)
        }
        private var revision=0
        private var job:Job?=null
        private val session=WorkflowEngine<LiveSuggestion>(SystemClock::elapsedRealtime,
            {java.time.LocalDate.now()},{
                if(!foreground() || live==null)null else vault.tree?.let {
                    SessionScope(it.toString(),if(lookup.isGone)Mode.PAUSED else Mode.LIVE)
                }
            },LiveHarness.policy(skills,quick),LiveSuggestion.limits)
        val counts=label(session.stats.summary(),13,teal,true)
        private val pending get()=session.waiting
        private var verification:Job?=null
        private var watchdog:Job?=null
        private var prior:RecallTurn?=null
        val inline=Column().apply{isGone=true}
        /** Statements about a word, kept apart from sharing controls. Cleared by the next question. */
        val wordRow=Column().apply{isGone=true}
        private val sounds by lazy { runCatching {Sounds.load(applicationContext)}.getOrNull() }
        private val declined=mutableSetOf<String>()
        private var correctedFrom:LiveUtterance?=null
        private fun clearWords(){wordRow.removeAllViews();wordRow.isGone=true}
        private fun guarded(title:String,primary:Boolean=false,action:()->Unit)=
            (if(primary)button(title,action=action) else secondary(title,action)).apply {
                filterTouchesWhenObscured=true
                isEnabled=false
                postDelayed({if(isAttachedToWindow)isEnabled=true},450)
            }
        private fun wordStore(folder:Uri,job:suspend ()->String){
            val call=live ?: return
            scope.launch {
                val message=try{withContext(Dispatchers.IO){job()}}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){"詞彙沒有更新，請稍後在個人詞彙頁核對。"}
                if(live===call && vault.tree==folder && wordRow.isAttachedToWindow){
                    wordRow.removeAllViews()
                    wordRow.isGone=false
                    wordRow.add(label(message,13,teal))
                }
            }
        }
        private fun remember(folder:Uri,pair:SoundPair)=wordStore(folder){
            WordLearning.describe(WordLearning.confirm(applicationContext,vault,folder,pair))
        }
        /** One question, only after an empty read. Both answers are about the word, not about sharing. */
        private fun askWord(folder:Uri,input:LiveUtterance,ticket:Turn<LiveSuggestion>,pair:SoundPair,current:()->Boolean){
            paths.asked()
            inline.isGone=false
            inline.add(label("沒找到「${pair.heard}」。你是說「${pair.meant}」嗎？",15,dark,true))
            inline.add(LinearLayout(this@MainActivity).apply {
                add(guarded("不是"){
                    if(current()){
                        declined.add(pair.heard)
                        resetAgent()
                        hint.text="好，照原字查。"
                        wordStore(folder){
                            val store=WordStore(applicationContext,folder.toString())
                            val known=store.update {
                                if(it.find(pair.heard)?.meant==pair.meant)it.reject(pair.heard) else it
                            }.find(pair.heard)
                            if(known?.meant==pair.meant && known.state==TermState.PAUSED)"已停用這個詞。" else "這次不使用這個詞。"
                        }
                    }
                },weight=1f)
                add(guarded("是，找「${pair.meant}」",true){
                    if(current() && !pending){
                        val fixed=Sounds.plain(input.words).replace(pair.heard,pair.meant)
                        val lookup=session.requestCorrection(ticket,fixed)
                        if(lookup==null)resetAgent() else {
                            correctedFrom=input
                            paths.corrected()
                            topic(input.copy(words=fixed),corrected=lookup,pair=pair)
                        }
                    }
                },weight=1.7f,gap=8)
            },top=8)
        }
        /** The same tap confirms a word already in trial. A new word needs its own explicit tap. */
        private fun offerMemory(folder:Uri,pair:SoundPair){
            val call=live ?: return
            scope.launch {
                val words=withContext(Dispatchers.IO){runCatching {WordStore(applicationContext,folder.toString()).read()}.getOrNull()}
                if(words==null || live!==call || vault.tree!=folder || !wordRow.isAttachedToWindow)return@launch
                val known=words.find(pair.heard)?.let {it.meant==pair.meant && it.state==TermState.TRIAL}==true
                if(known || words.automatic)return@launch remember(folder,pair)
                wordRow.removeAllViews()
                wordRow.isGone=false
                wordRow.add(guarded("記住「${pair.heard}」是「${pair.meant}」"){
                    if(foreground() && live===call && vault.tree==folder)remember(folder,pair)
                })
                wordRow.add(label("只存這兩個詞在手機。不影響是否分享。",13,muted),top=4)
            }
        }
        private val serial=kotlinx.coroutines.sync.Mutex()
        private var enabled=skills.isNotEmpty()
        private val suggestCards get()=LiveSkill.allowCardSuggestions(skills,enabled)
        private var ranking:Job?=null
        private var expiry:Job?=null
        private var dialog:android.app.AlertDialog?=null
        private var lateCaption:((String)->Unit)?=null
        val toggle=secondary(if(enabled)"自動找記憶 · 開" else "自動搜尋已關閉"){toggleAgent()}
            .apply {isEnabled=skills.isNotEmpty()}
        private val reminderSwitch=secondary("開啟這通的情境提醒"){toggleReminders()}.apply {
            filterTouchesWhenObscured=true
            isEnabled=false
        }
        val reminderBox=Column().apply {
            isGone=LiveSkill.CARDS !in skills
            add(reminderSwitch)
            add(label("說到想再做的事時，手機只查一般卡。最多提醒兩次，點預覽才顯示內容。",13,muted),top=4)
        }
        fun connected(){
            lookup.isEnabled=true
            reminderSwitch.isEnabled=suggestCards
        }
        private fun setReminders(value:Boolean){
            reminders.enable(value && suggestCards)
            reminderSwitch.text=if(reminders.enabled)"關閉這通的情境提醒" else "開啟這通的情境提醒"
            reminderSwitch.isEnabled=suggestCards && lookup.isEnabled
        }
        private fun toggleReminders(){
            if(!foreground() || live==null || lookup.isGone || !lookup.isEnabled || !suggestCards)return
            if(pending){toast("請等上次分享確認。");return}
            // New consent applies only to utterances received after this gesture.
            resetAgent()
            setReminders(!reminders.enabled)
            hint.text=if(reminders.enabled)"這通已開啟情境提醒。記憶仍需逐筆同意才分享。" else "這通已關閉情境提醒。"
        }
        private fun toggleAgent(){
            enabled=!enabled
            resetAgent()
            setReminders(false)
            toggle.text=if(enabled)"自動找記憶 · 開" else "自動找記憶 · 關"
            if(!pending)hint.text=if(enabled)"下次提問時，手機會幫你找。" else "本通已關閉自動搜尋。仍可暫停後手選。"
        }
        private fun dismissInline(){
            verification?.cancel()
            ranking?.cancel()
            expiry?.cancel()
            dialog?.dismiss()
            dialog=null
            inline.removeAllViews()
            inline.isGone=true
        }
        fun resetAgent(){
            reviewRequested=false
            requestedPreview=null
            approvals.cancel()
            decisionDialog?.dismiss()
            decisionDialog=null
            dismissInline()
            session.clear()
        }
        fun finish():WorkflowReport {
            clear()
            watchdog?.cancel()
            session.close()
            references.clear()
            lastRoutes=paths.summary(approvals.calls,reminders.attempts,notices)
            reminders.close()
            return session.snapshot().copy(recent=emptyList())
        }
        private fun foreground()=started && !isFinishing && !isDestroyed && screen==Screen.CALL &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        fun topic(input:LiveUtterance,manual:UserLookup<LiveSuggestion>?=null,
                  corrected:UserLookup<LiveSuggestion>?=null,pair:SoundPair?=null){
            val tapped=manual ?: corrected
            // A repeated caption fragment must not cancel the correction the user just made.
            if(tapped==null && input==correctedFrom)return
            if(lookup.isGone){
                lateCaption?.invoke(input.words)
                return
            }
            if(!enabled || !foreground() || !lookup.isEnabled)return
            val call=live ?: return
            val folder=vault.tree ?: return resetAgent()
            val ticket=tapped?.turn ?: session.begin(input)
            if(ticket==null){
                if(!session.hasTurn)dismissInline()
                return
            }
            dismissInline()
            clearWords()
            if(tapped==null)correctedFrom=null
            val store by lazy {CardStore(applicationContext,folder.toString())}
            val heard=WordTrace()
            val agent=LiveMemoryAgent({store.read()},{vault.memory(folder)},
                {WordStore(applicationContext,folder.toString()).readOrEmpty()},{sounds}){BgeEncoder(applicationContext)}
            fun current()=foreground() && enabled && !lookup.isGone && lookup.isEnabled && live===call &&
                folder==vault.tree && session.current(ticket)
            expiry=scope.launch{
                delay(session.limits.ttlMs)
                if(session.current(ticket))resetAgent()
            }
            ranking=scope.launch {
                if(tapped==null)delay(650)
                if(!current())return@launch
                var lookedUp=false
                var proactive=false
                var path=RecallPath.SKIP
                var task=WorkflowTask.STOP
                val execution=try{
                    withTimeoutOrNull(session.limits.workMs){
                        serial.withLock {
                            if(!current())throw CancellationException()
                            agent.dispatch(session,ticket,java.time.LocalDate.now(),SystemClock.elapsedRealtime(),skills,
                                routing(call),references,{choice->path=choice;paths.visit(choice)},
                                {chosen->task=chosen;paths.visit(chosen)},manual,reminders,{proactive=true},
                                corrected,pair?.meant,heard){
                                if(!current())throw CancellationException()
                                if(manual!=null)paths.assisted()
                                lookedUp=true
                                if(!proactive){
                                    if(!pending)hint.text=""
                                    inline.isGone=false
                                    inline.add(label("正在手機找記憶…",14,teal))
                                }
                            }
                        }
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){null}
                if(!isActive)return@launch
                if(proactive && execution?.value==null)return@launch
                if(execution==null && !session.hasTurn && foreground() && enabled && !lookup.isGone &&
                    live===call && folder==vault.tree){
                    inline.removeAllViews()
                    inline.isGone=false
                    inline.add(label("手機查詢逾時或已中斷，這次沒有分享。",14,muted))
                    return@launch
                }
                if(!current())return@launch
                inline.removeAllViews()
                val result=execution?.value
                if(tapped==null || manual!=null)paths.words(heard)
                if(corrected!=null && pair!=null)offerMemory(folder,pair)
                if(result==null){
                    val option=heard.option
                    if(corrected==null && option!=null && execution?.trace?.outcome==Outcome.EMPTY &&
                        !pending && option.heard !in declined && manual==null){
                        askWord(folder,input,ticket,option,::current)
                        return@launch
                    }
                    if(manual==null && !lookedUp && !pending && execution?.trace?.outcome==Outcome.NO_MATCH &&
                        !path.maySearch){
                        val option=SpokenIntent.localOption(input.words)
                        if(option!=null && option in skills){
                            inline.isGone=false
                            inline.add(label("要找自己的記錄嗎？只查${option.title}，不會自動分享。",14,teal))
                            inline.add(secondary("只在手機找這句"){
                                if(current() && !pending && transcript.latestUser()==input && option in skills){
                                    val confirmed=session.requestLocal(ticket)
                                    if(confirmed!=null)topic(input,confirmed)
                                    else resetAgent()
                                }
                            }.apply{
                                filterTouchesWhenObscured=true
                                isEnabled=false
                                postDelayed({if(isAttachedToWindow && current())isEnabled=true},450)
                            },top=6)
                            return@launch
                        }
                    }
                    if(execution?.trace?.outcome==Outcome.NO_MATCH &&
                        (task==WorkflowTask.DRAFT || task==WorkflowTask.LISTEN)){
                        inline.isGone=false
                        inline.add(label(if(task==WorkflowTask.DRAFT)
                            "按「結束並整理日記」就能看草稿。確認後才會儲存。"
                        else "這一輪只聽你說，沒有查記憶。",14,teal))
                        return@launch
                    }
                    if(execution?.trace?.outcome==Outcome.NO_MATCH &&
                        (path==RecallPath.CLARIFY || path==RecallPath.REVIEW_DECISION)){
                        val canReview=path==RecallPath.REVIEW_DECISION && decisionsReady(call)
                        inline.isGone=false
                        inline.add(label(if(canReview)"還不確定要找什麼。可再說具體一點，或核對後另選付費分類。"
                            else "還不確定要找什麼。請再說具體一點，或暫停後手動查詢。",14,muted))
                        if(canReview)inline.add(secondary("暫停並預覽付費分類"){
                            if(current() && decisionsReady(call) && transcript.latestUser()==input)
                                pauseLive(edit=true,preview=input)
                        }.apply{filterTouchesWhenObscured=true},top=6)
                        inline.add(secondary("暫停並校對問題"){
                            if(current() && !pending)pauseLive(edit=true)
                        },top=6)
                        return@launch
                    }
                    val message=when(execution?.trace?.outcome){
                        null,Outcome.TIMEOUT->"手機查詢逾時或已中斷，這次沒有分享。"
                        Outcome.DENIED->LiveHarness.explain(session.snapshot().lastStop)
                        Outcome.AMBIGUOUS,Outcome.FAILED,Outcome.INVALID->
                            "這次無法確認搜尋範圍，請換個說法或手動查詢。"
                        else->if(lookedUp)"這次沒找到可推薦的內容。可以換個說法，或暫停後手動查詢。" else null
                    }
                    if(execution==null)session.clear()
                    inline.isGone=message==null
                    if(message!=null)inline.add(label(message,14,muted))
                    return@launch
                }
                val used=skills.singleOrNull{it.id==execution.trace.skill && it.tool==execution.trace.tool}
                    ?: return@launch resetAgent()
                val kind=if(result.card!=null)"一般記憶" else "日記摘錄"
                val title=if(result.depth==0)"找到一筆$kind" else "接續上題 · $kind"
                val source=result.source()
                inline.isGone=false
                heard.applied?.let { word->
                    wordRow.isGone=false
                    wordRow.add(label("聽成「${word.heard}」，已用「${word.meant}」查。",13,teal))
                    wordRow.add(guarded("不是這個詞"){
                        if(foreground() && live===call && vault.tree==folder){
                            declined.add(word.heard)
                            resetAgent()
                            wordStore(folder){WordLearning.describe(WordStore(applicationContext,folder.toString())
                                .update {it.reject(word.heard)}.find(word.heard)!!)}
                        }
                    },top=4)
                }
                fun normalPreview(){
                    inline.removeAllViews()
                    inline.add(button("$title · 預覽") preview@{
                        if(!current() || dialog!=null)return@preview
                        if(pending){toast("請等上次分享確認。");return@preview}
                        present(call,folder,source,session.preview(ticket),title,current=::current)
                    })
                    inline.add(label("手機搜尋 · ${used.title}　尚未分享。可問「還有別的嗎？」",13,teal),top=6)
                }
                if(session.stats.issued>=LiveHarness.SHARE_LIMIT){
                    inline.add(label(LiveHarness.explain(StopReason.SHARE_LIMIT),14,muted))
                    return@launch
                }
                if(result.proactive){
                    if(!reminders.enabled || pending || used!=LiveSkill.CARDS)return@launch resetAgent()
                    notices++
                    inline.add(button("有一筆相關記憶 · 預覽"){
                        if(current() && !pending && dialog==null && reminders.enabled)
                            present(call,folder,source,session.preview(ticket),"情境提醒",reminder=true,current=::current)
                    }.apply {
                        filterTouchesWhenObscured=true
                        isEnabled=false
                        postDelayed({if(isAttachedToWindow && current() && reminders.enabled)isEnabled=true},450)
                    })
                    inline.add(secondary("略過這次"){if(current())resetAgent()},top=6)
                    return@launch
                }
                val item=if(quick && !pending && used==LiveSkill.CARDS && result.card!=null)
                    session.preview(ticket,inline=true) else null
                if(item==null){normalPreview();return@launch}
                inline.add(card().apply{
                    add(label("$title　·　只在手機",14,teal,true))
                    add(label(item.text,18,dark,true),top=7)
                    add(label("麥克風仍開啟。這一筆會送至 OpenAI，可能朗讀，送出後無法收回。",13,clay),top=7)
                    add(LinearLayout(this@MainActivity).apply{
                        add(secondary("不分享"){
                            if(current()){
                                session.cancel(item)
                                normalPreview()
                                hint.text="這筆未分享。"
                            }
                        },weight=1f)
                        add(button(LiveHarness.SHARE_BUTTON){
                            if(current() && !pending && dialog==null)
                                grant(call,folder,source,item,::current)
                        }.apply{
                            filterTouchesWhenObscured=true
                            // A new suggestion must not catch a tap intended for the previous view.
                            isEnabled=false
                            postDelayed({if(isAttachedToWindow && current() && !pending)isEnabled=true},450)
                        },weight=1.4f,gap=8)
                    },top=10)
                })
            }
        }

        private fun present(call:LiveLink,folder:Uri,source:LiveSource,item:MemoryPreview?,
                            why:String,reminder:Boolean=false,current:()->Boolean){
            if(item==null){
                toast(if(session.stats.issued>=LiveHarness.SHARE_LIMIT)LiveHarness.explain(StopReason.SHARE_LIMIT)
                    else "這筆預覽已失效或仍在核對，請重新查詢。")
                return
            }
            if(!current() || dialog!=null){session.cancel(item);return}
            val microphone=if(lookup.isGone)"已暫停送音" else "麥克風仍開啟"
            val message="$why · $microphone\n只把下方文字傳給 OpenAI，可能朗讀，送出後無法收回。\n\n${item.text}"
            var accepted=false
            dialog=android.app.AlertDialog.Builder(this@MainActivity).setTitle("只分享這一筆給 Live？")
                .setMessage(message).setNegativeButton("不分享",null)
                .setPositiveButton(LiveHarness.SHARE_BUTTON) consent@{_,_->
                    if(!foreground() || !current() || pending)return@consent
                    accepted=true
                    grant(call,folder,source,item,current)
                }.create().also { prompt->
                    prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    prompt.setOnDismissListener {
                        if(!accepted)session.cancel(item)
                        if(dialog===prompt){
                            dialog=null
                            if(!accepted && reminder && current()){
                                resetAgent()
                                hint.text="這筆未分享。"
                            }
                        }
                    }
                    prompt.show()
                    prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                        filterTouchesWhenObscured=true
                        isEnabled=false
                        postDelayed({if(isAttachedToWindow && dialog===prompt && current() && !pending)
                            isEnabled=true},450)
                    }
                }
        }

        /** Every call to this method originates at a visible, single-item approval control. */
        private fun grant(call:LiveLink,folder:Uri,source:LiveSource,item:MemoryPreview,current:()->Boolean){
            if(!foreground() || !current() || pending){session.cancel(item);return}
            if(!lookup.isGone){
                inline.removeAllViews()
                inline.isGone=true
            }
            verification=scope.launch verify@{
                val receivedBefore=session.stats.received
                val out=session.confirm(item,{
                    val sourceNow=withTimeoutOrNull(session.limits.workMs){
                        withContext(Dispatchers.IO){
                            val shelf=if(source is LiveSource.Diary)vault.memory(folder) else null
                            val cards=CardStore(applicationContext,folder.toString()).read()
                            source.reread(cards,shelf,java.time.LocalDate.now())
                        }
                    }
                    sourceNow.takeIf {current() && foreground()}
                }){delivery->
                    isActive && foreground() && current() && call.share(delivery)
                }
                if(out==null){
                    if(current())hint.text="記憶已變動、過期或無法核對，未分享。請重新查詢。"
                    return@verify
                }
                counts.text=session.stats.summary()
                if(pending){
                    hint.setText(R.string.live_pending)
                    watchdog=scope.launch {
                        delay(session.receiptMs)
                        state("unconfirmed",out.id)
                    }
                }else if(session.stats.received==receivedBefore){
                    hint.text="未確認是否收到，請勿重複分享。"
                }
                if(out.mode==Mode.PAUSED)invalidate()
            }
        }
        private fun invalidate(){
            resetAgent()
            revision++
            job?.cancel()
            results.removeAllViews()
            suggestions.removeAllViews()
        }
        fun clear(){lateCaption=null;clearWords();invalidate();holder.removeAllViews()}
        fun state(value:String,sequence:Long){
            when(value){
                "paused"->{
                    lookup.visibility=View.GONE
                    toggle.isGone=true
                    reminderBox.isGone=true
                    review(reviewRequested,requestedPreview)
                    // Keep the existing end button visible. No need to unmute to create a draft.
                    holder.post{scroll.smoothScrollTo(0,(holder.top-dp(164)).coerceAtLeast(0))}
                }
                "resumed"->{
                    lookup.visibility=View.VISIBLE
                    connected()
                    toggle.isGone=false
                    reminderBox.isGone=LiveSkill.CARDS !in skills
                    hint.text="已恢復送音。"
                    scroll.smoothScrollTo(0,0)
                }
                "pending"->if(pending)hint.setText(R.string.live_pending)
                "shared","unconfirmed"->{
                    val before=session.stats.received
                    if(session.receipt(sequence,value=="shared")){
                        watchdog?.cancel()
                        counts.text=session.stats.summary()
                        if(session.stats.received>before)hint.setText(R.string.live_shared)
                        else hint.text="未確認是否收到，請勿重複分享。"
                    }
                }
            }
        }
        private fun review(edit:Boolean,preview:PausePreview?){
            clear()
            val call=live ?: return
            hint.text="已暫停送音，通話仍計費。請校對問題。"
            var updating=false
            var refresh:(()->Unit)?=null
            val query=field(transcript.latestUser()?.words.orEmpty().takeLast(160),"例如上週跑步、那這週呢？",2){
                invalidate()
                if(!updating)lateCaption=null
                refresh?.invoke()
            }.apply{filters=arrayOf(InputFilter.LengthFilter(160))}
            holder.add(secondary("恢復送音並繼續 Live"){clear();call.microphone(false)})
            holder.add(suggestions,top=8)
            fun showCards(automatic:Boolean){
                if(automatic && !suggestCards)return
                if(pending){toast("請先等候上次分享結果。");return}
                val folder=vault.tree ?: return
                invalidate()
                suggestions.removeAllViews()
                val id=revision
                fun current()=foreground() && lookup.isGone && live===call && id==revision && vault.tree==folder
                val store by lazy { CardStore(applicationContext,folder.toString()) }
                if(!automatic)lateCaption=null
                hint.text=if(automatic)"已暫停送音，通話仍計費。正在比對一般記憶…" else "只在手機選取一筆，尚未分享。"
                job=scope.launch{
                    try{
                        if(automatic)delay(280)
                        val topic=query.text.toString()
                        if(automatic && !SpokenIntent.maySuggestPaused(topic)){
                            if(current())hint.text="已暫停送音。需要時可手動選一筆記憶。"
                            return@launch
                        }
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
                        if(automatic)hint.text=getString(R.string.live_matches,cards.size)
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
                                    if(dialog!=null)return@selectCard
                                    val source=LiveSource.Card(item)
                                    val why=if(automatic)"一般記憶 · 手機推薦" else "你選取的記憶 · ${item.privacy.title}"
                                    present(call,folder,source,session.manual(source.evidence,selected=!automatic),why,current=::current)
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
            holder.add(secondary("手動選一筆記憶"){showCards(false)},top=8)
            refresh={if(!edit && suggestCards && !pending)showCards(true)}
            lateCaption={words->
                val latest=words.trim().substringAfterLast('\n').takeLast(160)
                if(!pending && latest.isNotBlank() && latest!=query.text.toString()){
                    updating=true
                    try{query.setText(latest)}finally{updating=false}
                }
            }
            if(!edit && suggestCards && !pending)showCards(true)
            val contextLabel=label("",14,teal,true)
            fun contextText(){
                contextLabel.text=prior?.let { "可追問「更早之前呢？」或「下一步呢？」 · "+it.query.rangeLabel() } ?: "可問上週、昨天或最近 7 天。"
            }
            contextText()
            val options=Column().apply{isGone=!edit}
            if(!edit)holder.add(link("校對問題、找日記或判斷意圖"){
                options.isGone=!options.isGone
                if(!options.isGone)holder.post{scroll.smoothScrollBy(0,dp(180))}
            },top=6)
            else holder.add(label("請核對問題　·　目前已暫停送音",16,dark,true),top=10)
            holder.add(options)
            options.add(contextLabel,top=8)
            options.add(link("清除本次查詢脈絡"){invalidate();prior=null;query.setText("");contextText()})
            options.add(query,top=8)
            if(suggestCards)options.add(link("用這個問題重新推薦 · 只在手機比對"){showCards(true)})
            fun ask(decide:Boolean){
                lateCaption=null
                val q=query.text.toString().trim()
                if(q.isBlank() || q.any{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()}){
                    toast("請輸入單行問題。");return
                }
                invalidate()
                val id=revision
                val folder=vault.tree ?: return
                val anchor=transcript.latestUser()
                val anchorWords=anchor?.words?.takeIf {it.length<=160}
                fun current()=foreground() && lookup.isGone && live===call && revision==id && vault.tree==folder &&
                    (!decide || transcript.latestUser()==anchor)
                fun execute(){
                    if(!current())return
                    hint.text=if(decide)"正在分類問題…" else "正在本機搜尋…"
                    job=scope.launch {
                        try{
                            if(decide){
                                val response=try{call.decision(q)}
                                    catch(e:CancellationException){throw e}
                                    catch(e:Exception){DecisionAnswer.failed(e)}
                                if(!current())return@launch
                                paths.record(response.reason)
                                hint.text=response.explanation()
                                if(response.intent!="recall")return@launch
                            }
                            if(!current())return@launch
                            hint.text="正在本機搜尋，尚未分享。"
                            val anchor=prior
                            val (spec,turn)=withContext(Dispatchers.IO){
                                val data=vault.memory(folder)
                                val shelf=CardStore(applicationContext,folder.toString()).read().liveShelf(data,java.time.LocalDate.now())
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
                            if(spec.error==null && anchorWords!=null){
                                val lesson=withContext(Dispatchers.IO){
                                    val cards=CardStore(applicationContext,folder.toString()).read().rows
                                        .filter {it.privacy==Privacy.NORMAL && it.shareable()}.map {Sounds.plain(it.body)}
                                    sounds?.lesson(anchorWords,q,cards+listOfNotNull(turn?.answers?.joinToString {Sounds.plain(it.quote)}))
                                }
                                if(!current())return@launch
                                if(lesson!=null)offerMemory(folder,lesson)
                            }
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
                                    else if(!Confirmed.valid(value))toast("請使用單行純文字。")
                                    else if(current() && dialog==null){
                                        val source=LiveSource.Diary(spec,hit,value)
                                        present(call,folder,source,session.manual(source.evidence),"日記摘錄 · 你已校對"){
                                            current() && clip.text.toString().trim()==value
                                        }
                                    }
                                })
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){if(current())hint.text="無法完成，請檢查語音服務或日記資料夾。"}
                    }
                }
                if(!decide){execute();return}
                if(!call.decisionAvailable || !approvals.available){
                    hint.text="付費分類暫時無法使用，可以直接查手機。"
                    return
                }
                if(LiveIntent.protectedText(q)){
                    hint.text="問題可能包含私人資訊，請保留在手機，或刪除私密部分後再試。"
                    return
                }
                val token=approvals.review(q,id) ?: return toast("請重新核對單行問題。")
                decisionDialog=android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("付費分類並視需要查本機")
                    .setMessage("只將以下問題經連線服務傳給 OpenAI Decisions。日記另行確認。\n\n$q")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("同意分類"){_,_->
                        val active=current() && call.decisionAvailable && query.isAttachedToWindow &&
                            transcript.latestUser()==anchor && !pending && !LiveIntent.protectedText(q)
                        if(approvals.take(token,query.text.toString().trim(),revision,active))execute()
                        else hint.text="核對內容已失效，沒有送出分類。"
                    }.create().also { prompt->
                        prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        prompt.setOnDismissListener {
                            if(decisionDialog===prompt){
                                decisionDialog=null
                                approvals.cancel()
                            }
                        }
                        prompt.show()
                        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply{
                            filterTouchesWhenObscured=true
                            isEnabled=false
                            postDelayed({if(isAttachedToWindow && prompt.isShowing && decisionDialog===prompt)
                                isEnabled=true},450)
                        }
                    }
            }
            options.add(button("用這句話找日記 · 只在手機"){ask(false)},top=8)
            options.add(secondary("請 Decisions 判斷意圖 · 付費"){ask(true)},top=6)
            options.add(results)
            if(preview!=null && preview.matches(transcript.latestUser(),query.text.toString(),
                    SystemClock.elapsedRealtime()) && foreground() && decisionsReady(call) && live===call &&
                    lookup.isGone && query.isAttachedToWindow)ask(true)
        }
    }

    private fun startLive() {
        val request=micRequest.takeLaunch() ?: return
        val code=request.code
        val samePage=if(request.quick)quickEligible() && code==DeviceIdentity.PRIVATE else liveTab
        if(!started || !samePage || selectedSkills()!=request.skills || screen!=Screen.HOME ||
            live!=null || speechJob?.isActive==true)return
        notice=""
        transcript=Transcript()
        begin(Screen.CALL,true)
        val stack=body()
        val status=label("連線中…",25,dark,true)
        stack.add(status,top=20)
        stack.add(label("麥克風音訊送至 OpenAI · 記憶逐筆授權",14,clay,true),top=8)
        val mine=label("連線完成後就可以說話。",17,dark).apply{maxLines=3;ellipsize=TextUtils.TruncateAt.START}
        val theirs=label("等待回覆…",16,muted).apply{maxLines=3;ellipsize=TextUtils.TruncateAt.START}
        stack.add(card().apply { add(label("我的話",13,teal,true)); add(mine,top=10) },top=24)
        stack.add(card().apply { add(label("拾日",13,teal,true)); add(theirs,top=10) },top=12)
        val end=button("取消連線",clay) { stopLive() }
        val panel=LivePanel(request.skills,request.quick)
        closeLivePreview=panel::resetAgent
        stack.add(panel.counts,top=8)
        stack.add(LinearLayout(this).apply{
            add(panel.toggle,weight=1f)
            add(panel.lookup,weight=1.25f,gap=6)
        },top=10)
        stack.add(end,52,top=10)
        stack.add(panel.inline,top=10)
        stack.add(panel.wordRow,top=8)
        stack.add(panel.hint,top=8)
        stack.add(panel.reminderBox,top=8)
        stack.add(panel.holder,top=8)
        stack.add(label("結束後只根據你的發言整理，可在儲存前校對。",14,muted),top=10)
        try {
            live=LiveLink(root,code,{
                end.text="結束並整理日記"
                panel.connected()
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
                if(part.user)transcript.latestUser()?.let(panel::topic)
                if (part.user) mine.text=transcript.mine().takeLast(170) else theirs.text=transcript.theirs().takeLast(130)
            },{ reason,confirmed ->
                lastLiveReport=panel.finish()
                closeLivePreview=null
                live=null; timerJob?.cancel()
                if(!isDestroyed && !isFinishing) {
                    val success=confirmed && (reason=="close_requested" || reason=="remote_hangup" || reason=="closed")
                    notice=if (success) "" else when(reason) {
                        "gateway" -> if(code==DeviceIdentity.PRIVATE)"無法連上私人服務，請檢查網路。你也可以只在手機聊。" else "找不到 USB 服務，請先在電腦開啟拾日連線服務。"
                        "setup" -> "私人服務尚未就緒，請檢查雲端設定。"
                        "quota" -> "已達通話或短時間請求上限，請稍後再試。"
                        "pair" -> if(code==DeviceIdentity.PRIVATE)"裝置授權失效，請確認手機時間或至設定重新登記。" else "配對碼不正確或已失效，請重新配對。"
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
        closeLivePreview?.invoke()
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
        if(note.source==Origin.LIVE || note.source==Origin.PARTIAL)
            lastLiveReport?.let {report->
                stack.add(label(report.stats.summary(),14,teal),top=6)
                stack.add(label(LiveHarness.totals(report),14,muted),top=6)
                val details=label(lastRoutes+"\n"+LiveHarness.describe(report).substringAfter('\n'),14,muted).apply {isGone=true}
                val show=link(LiveHarness.REPORT){}
                show.setOnClickListener {
                    details.isGone=!details.isGone
                    show.text=if(details.isGone)LiveHarness.REPORT else "收起本通處理紀錄"
                }
                stack.add(show)
                stack.add(details,top=4)
            }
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
        replacements=emptyList()
        lastLiveReport=null
        lastRoutes=""
        if(entry?.source in listOf(Origin.TEXT, Origin.DICTATION) && screen==Screen.BUSY) { text="";spoken=false }
        entry=null; draft=null; notice=""; errorNote=""; transcript=Transcript()
        originalIncluded=false; space=Space.WRITE
    }
    private fun discard() = confirm("放棄這份草稿？","尚未儲存的對話與摘要會從畫面移除。","放棄"){
        clearDraft(); home()
    }
    private fun goBack() {
        when (screen) {
            Screen.HOME -> if(space!=Space.WRITE) {space=Space.WRITE;home()} else moveTaskToBack(true)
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
        if(screen==Screen.HOME && space==Space.WRITE && text.isEmpty() &&
            shownShortcut!=null && (vault.tree==null || shownShortcut!=vault.homeChoice.shown))home()
        if(screen==Screen.HOME && space==Space.REVIEW && reviewRunner==null && vault.tree!=null)home()
        if(returningFromReview) returningFromReview=false else scheduleForegroundCheck()
    }
    override fun onPause() {
        closeLivePreview?.invoke()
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
