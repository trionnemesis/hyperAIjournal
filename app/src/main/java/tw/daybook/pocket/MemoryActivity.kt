package tw.daybook.pocket

import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Row
import androidx.activity.OnBackPressedCallback
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

/** Private screen. The launcher passes navigation flags only, never diary or query text. */
class MemoryActivity:BookActivity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var vault:Vault
    private var work:Job?=null
    @Volatile private var engine:LocalModel?=null
    private var draftVisible=false
    private var saving=false
    private var isReflection=false
    private var days=0
    private var keyword=""
    private var results:LinearLayout?=null
    private var clearOnReturn=false
    private val recall by lazy {PhoneRecall(applicationContext)}
    private var semantic=true

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        vault=Vault(this)
        isReflection=intent.getBooleanExtra("reflect",false)
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true) {
            override fun handleOnBackPressed()=back()
        })
        if(vault.tree==null){ toast("請先選擇日記資料夾。"); finish();return }
        if(!isReflection) searchPage()
        else if(intent.getBooleanExtra("automatic",false) && DailyGate.due(LocalDateTime.now(),vault.autoHour,vault.lastRun))
            reflect()
        else reflectionPage()
    }

    private fun back() {
        when {
            saving -> toast("正在回讀，請稍候。")
            work?.isActive==true -> { engine?.cancel(); work?.cancel() }
            draftVisible -> confirm("離開這份反思？","尚未儲存的提問和回應將捨棄，原有日記不會改變。","放棄"){finish()}
            else -> finish()
        }
    }
    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken,0)
        root.requestFocus()
    }
    private fun startPage(name:String):LinearLayout {
        hideKeyboard()
        draftVisible=false
        page.removeAllViews()
        scroll.scrollTo(0,0)
        val bar=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(21),0,dp(14),0)
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_daybook) },Row(dp(30),dp(30)))
            add(label(name,20,dark,true),weight=1f,gap=10)
            addView(link("返回"){back()},Row(dp(68),dp(48)))
        }
        page.add(bar,60)
        return body()
    }
    private fun heading(name:String,title:String,eyebrow:String):LinearLayout {
        val stack=startPage(name)
        page.removeView(stack)
        banner(title,eyebrow)
        page.add(stack)
        return stack
    }
    private fun scopeText()="僅查詢「${vault.title?.substringAfterLast('/')}」第一層的拾日摘要與下一步。排除示範、附加原文、未完整字幕和反思。"
    private fun shelfStatus(shelf:MemoryShelf):String = buildList {
        if(shelf.limited) add("已達讀取上限，部分舊日記未納入。")
        if(shelf.skipped>0) add("略過 ${shelf.skipped} 篇無法讀取的日記。")
        if(shelf.excluded>0) add("已排除 ${shelf.excluded} 篇示範或非完整日記。")
    }.joinToString(" ")

    private fun open(file:String) {
        scope.launch {
            val uri=withContext(Dispatchers.IO) { runCatching { vault.linkForObsidian(file) }.getOrNull() }
            if(uri==null) toast("請在 Obsidian 依畫面上的檔名尋找日記。")
            else if(hasWindowFocus()) openNote(uri)
        }
    }
    private fun noteCard(note:MemoryNote,preview:Boolean=false,hit:RecallHit?=null):LinearLayout = card().apply {
        val time=note.file.substring(11,13)+":"+note.file.substring(13,15)
        add(label("${note.day}  ·  $time  ·  ${note.source.label}",13,teal,true))
        val long=note.summary.length>180
        if(hit!=null)add(label(hit.reason,13,clay,true),top=5)
        val fragment=if(hit!=null && !hit.plan && long)hit.passage else note.summary.take(180)
        val text=label(if(long)fragment+"…" else note.summary,16,dark)
        add(text,top=8)
        if(!preview && note.plan.isNotBlank()) add(label("下一步　"+(if(hit?.plan==true)hit.passage else note.plan.take(140)),14,muted),top=7)
        if(long) {
            val more=link("顯示完整摘要"){}
            more.setOnClickListener { text.text=note.summary;more.visibility=View.GONE }
            add(more)
        }
        add(link("在 Obsidian 開啟"){open(note.file)},top=4)
    }
    private fun errorMessage(e:Exception)=when (e) {
        is Vault.Changed -> "日期、來源或儲存庫已有變動。請重新整理，不會覆蓋原檔。"
        is Vault.TooManyFiles -> "此資料夾超過 5,000 項，請改用較小的日記專用資料夾。"
        is SecurityException -> "讀寫授權失效，請回到拾日設定重新選擇資料夾。"
        is TimeoutCancellationException -> "手機讀取逾時，請稍後再試。"
        else -> "無法讀取日記，請檢查所選資料夾與儲存空間。"
    }

    private fun searchPage() {
        val stack=startPage("記憶檢索")
        stack.add(label("想起了哪個片段？",24,dark,true),top=10)
        stack.add(label(scopeText(),14,muted),top=8)
        val box=card()
        val input=field(keyword,"描述一件事、輸入日期或留空",1){keyword=it}.apply {
            contentDescription="搜尋拾日日記"
            isSingleLine=true
            filters=arrayOf(InputFilter.LengthFilter(100))
            imeOptions=EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        box.add(input)
        val row=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        fun range() {
            row.removeAllViews()
            for ((key,title) in listOf(0 to "全部",7 to "近 7 天",30 to "近 30 天")) {
                row.add(button(title,if(days==key) mist else Color.TRANSPARENT,teal) {
                    days=key;range(); results?.removeAllViews()
                }.apply {isSelected=days==key},48,weight=1f)
            }
        }
        range()
        box.add(row,top=6)
        val strategy=LinearLayout(this)
        fun methods() {
            strategy.removeAllViews()
            for((enabled,title) in listOf(true to "語意＋字詞",false to "只查字詞")){
                strategy.add(button(title,if(semantic==enabled) mist else Color.TRANSPARENT,teal){
                    semantic=enabled;methods();results?.removeAllViews()
                }.apply{isSelected=semantic==enabled},48,weight=1f)
            }
        }
        methods()
        box.add(strategy,top=6)
        stack.add(box,top=14)
        val run=button("搜尋日記") { }
        val list=Column()
        results=list
        run.setOnClickListener {
            if(work?.isActive==true) return@setOnClickListener
            hideKeyboard()
            run.isEnabled=false
            input.isEnabled=false
            for(i in 0 until row.childCount) row.getChildAt(i).isEnabled=false
            for(i in 0 until strategy.childCount) strategy.getChildAt(i).isEnabled=false
            val query=keyword
            val span=days
            val today=LocalDate.now()
            list.removeAllViews()
            list.add(label("正在手機上核對日記…",15,muted),top=18)
            work=scope.launch {
                try {
                    val (shelf,found)=withTimeout(65000) {
                        withContext(Dispatchers.IO) {
                            val data=vault.memory()
                            data to recall.search(data,query,if(span==0)null else today.minusDays(span.toLong()-1),today,semantic)
                        }
                    }
                    val hits=found.hits
                    list.removeAllViews()
                    list.add(label(getString(R.string.search_count,hits.size,shelf.notes.size),15,teal,true),top=20)
                    if(found.mode==IndexMode.UNAVAILABLE)
                        list.add(label("向量模型無法使用，這次只查字詞。",14,clay),top=6)
                    if(found.mode==IndexMode.HYBRID)
                        list.add(label("BGE 在手機比對語意。相近片段可能指不同的事，請核對原文。",13,muted),top=6)
                    if(found.limited)list.add(label("部分長文僅做字詞比對。",13,clay),top=6)
                    val note=shelfStatus(shelf)
                    if(note.isNotBlank()) list.add(label(note,13,muted),top=6)
                    if(hits.isEmpty()) list.add(label(if(shelf.notes.isEmpty()) "這裡還沒有可搜尋的拾日日記。試著先寫一篇。"
                        else "這次沒有相符的片段。試試較短的關鍵字，或改選全部日期。",16,muted),top=16)
                    else {
                        if(hits.size==20) list.add(label("只顯示前 20 篇，可縮小日期或加上關鍵字。",13,muted),top=6)
                        hits.forEach { list.add(noteCard(it.note,hit=it),top=12) }
                    }
                } catch(e:Exception) {
                    list.removeAllViews()
                    list.add(label(if(e is CancellationException && e !is TimeoutCancellationException)"已取消搜尋。" else errorMessage(e),15,clay),top=12)
                } finally {
                    run.isEnabled=true
                    input.isEnabled=true
                    for(i in 0 until row.childCount) row.getChildAt(i).isEnabled=true
                    for(i in 0 until strategy.childCount) strategy.getChildAt(i).isEnabled=true
                }
            }
        }
        input.setOnEditorActionListener { _,action,event ->
            val pressed=event?.keyCode==android.view.KeyEvent.KEYCODE_ENTER &&
                event.action==android.view.KeyEvent.ACTION_DOWN && event.repeatCount==0
            if(action==EditorInfo.IME_ACTION_SEARCH || pressed){ run.performClick();true } else false
        }
        input.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(v:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(v:CharSequence?,start:Int,before:Int,count:Int){list.removeAllViews()}
            override fun afterTextChanged(v:android.text.Editable?){}
        })
        stack.add(run,54,top=14)
        stack.add(label("日期格式 YYYY-MM-DD。最多查最近 400 個符合檔名的檔案，向量只暫存在手機記憶體。",13,muted),top=10)
        stack.add(list)
    }

    private fun reflectionPage(message:String="",existing:LocalDate?=null) {
        val date=LocalDate.now().format(DateTimeFormatter.ofPattern("M 月 d 日    EEEE",Locale.TAIWAN))
        val stack=heading("每日反思","回看今天的自己",date)
        val intro=card()
        if(message.isNotBlank()) intro.add(label(message,16,if(existing!=null)teal else clay,true),top=4)
        if(existing==null) {
            intro.add(label("今天留下了什麼？",18,dark,true),top=6)
            intro.add(label("挑出今天最近 3 篇日記，尋找 90 天內有相同字詞的舊片段。Gemma 4 在手機選出反思焦點，你可以修改提問、寫下回應，再決定是否儲存。",15,muted),top=8)
            intro.add(button("整理今天的反思") { reflect() },54,top=16)
        } else {
            intro.add(label(ReflectionPlan.nameFor(existing),15,muted),top=10)
            intro.add(button("在 Obsidian 開啟"){open(ReflectionPlan.nameFor(existing))},54,top=12)
        }
        stack.add(intro,top=16)
        val timing=card()
        val hour=vault.autoHour
        timing.add(label(if(hour==null)"目前為手動反思" else getString(R.string.auto_time,hour),17,dark,true))
        timing.add(label("開啟後，每天在指定時間後第一次停留於空白的本機日記首頁時整理一次。關閉 App 不會執行，不會自動存檔。",14,muted),top=8)
        timing.add(secondary(if(hour==null)"設定每日自動反思" else "調整時間") {
            val hours=(0..23).map { "%02d:00".format(Locale.ROOT,it) }.toTypedArray()
            var selected=hour ?: 20
            AlertDialog.Builder(this).setTitle("每日前景反思時間")
                .setSingleChoiceItems(hours,selected){_,i->selected=i}
                .setPositiveButton("同意並開啟"){_,_->
                    runCatching { vault.autoHour=selected }.onSuccess { reflectionPage(message,existing) }
                        .onFailure { toast("請重新選擇日記資料夾。") }
                }.setNegativeButton("取消",null).show()
        },top=12)
        if(hour!=null) timing.add(link("關閉自動反思"){vault.autoHour=null;reflectionPage(message,existing)})
        stack.add(timing,top=12)
        stack.add(label(scopeText(),13,muted),top=12)
    }
    private fun reflect() {
        if(work?.isActive==true) return
        val directory=vault.tree ?: return reflectionPage("請重新選擇日記資料夾。")
        val day=LocalDate.now()
        vault.markRun(day)
        val stack=heading("每日反思","整理今天的線索","本機運算  /  不連雲端")
        val progress=label("核對今天的日記與過往片段…",16,muted)
        stack.add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true },top=20)
        stack.add(progress,top=16)
        stack.add(link("取消整理"){back()},top=14)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        work=scope.launch {
            try {
                val (shelf,plan)=withTimeout(30000) {
                    withContext(Dispatchers.IO) {
                        val input=vault.memory(directory)
                        input to ReflectionAgent.plan(day,input)
                    }
                }
                if(day in shelf.reflected) {
                    reflectionPage("今天已經有一篇反思，這次不會重複新增。",day)
                    return@launch
                }
                if(plan==null) {
                    reflectionPage("今天還沒有可用的日記。先寫下一段生活，再回來看看。 "+shelfStatus(shelf))
                    return@launch
                }
                progress.setText(R.string.reflection_thinking)
                val result=withContext(Dispatchers.IO) {
                    ReflectionAgent.run(plan) { prompt ->
                        ModelFile.verify(applicationContext)
                        LocalModel(applicationContext,false).use { local ->
                            engine=local
                            local.start()
                            ensureActive()
                            local.infer(prompt).text
                        }
                    }
                }
                ensureActive()
                if(day!=LocalDate.now() || vault.tree!=directory) throw Vault.Changed()
                preview(directory,plan,result,shelfStatus(shelf))
            } catch(e:Exception) {
                if(!isFinishing && !isDestroyed)
                    reflectionPage(if(e is CancellationException && e !is TimeoutCancellationException)"已停止整理，沒有寫入反思。" else errorMessage(e))
            } finally { engine=null;window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
    }

    private fun preview(directory:Uri, plan:ReflectionPlan, result:ReflectionResult, scopeNote:String) {
        val stack=startPage("每日反思")
        draftVisible=true
        stack.add(label("${plan.day}    /    草稿",14,teal,true),top=8)
        stack.add(label(if(result.modelUsed)"Gemma 4 從今天的原句挑出焦點。可修改提問或留下自己的想法。"
            else "本次未取得可核對的模型焦點，先使用固定提問。你可以直接改寫。",15,if(result.modelUsed)muted else clay),top=9)
        val card=card()
        var q=result.question
        var response=""
        card.add(label("給自己的問題",14,teal,true))
        card.add(field(q,"一個想問自己的問題",2){q=it}.apply {
            contentDescription="反思提問"; filters=arrayOf(InputFilter.LengthFilter(240))
        },top=6)
        card.add(View(this).apply{setBackgroundColor(border)},1,top=8)
        card.add(label("我的回應  ·  選填",14,teal,true),top=12)
        card.add(field("","慢慢想，寫下此刻的回答…",3){response=it}.apply {
            contentDescription="我的反思回應"; filters=arrayOf(InputFilter.LengthFilter(2000))
        },top=6)
        stack.add(card,top=14)
        stack.add(label("儲存問題、回應與來源連結。每日只新增一篇，不會更改日記。",14,muted),top=12)
        stack.add(button("確認並儲存反思") {
            if(q.isBlank()) toast("請保留一個想問自己的問題。")
            else if(!saving) confirm("新增每日反思？","將在 ${vault.title} 新增明文筆記\n${plan.filename}\n\n確認後會再次核對日期和來源。","新增反思") {
                saveReflection(directory,plan,q,response)
            }
        },54,top=12)
        stack.add(label("今天的日記  ·  ${plan.current.size}",18,dark,true),top=24)
        plan.current.forEach { stack.add(noteCard(it,true),top=10) }
        stack.add(label("過去的線索  ·  ${plan.past.size}",18,dark,true),top=22)
        stack.add(label(if(plan.past.isEmpty())"沒有找到相關舊片段，這次只看今天。" else "依摘要中的重疊字詞找出，可點開核對。",14,muted),top=6)
        plan.past.forEach { stack.add(noteCard(it,true),top=10) }
        if(scopeNote.isNotBlank()) stack.add(label(scopeNote,13,muted),top=10)
        stack.add(link("放棄草稿"){back()},top=10)
    }

    private fun saveReflection(directory:Uri,plan:ReflectionPlan,q:String,response:String) {
        if(saving || !draftVisible) return
        saving=true
        hideKeyboard()
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        work=scope.launch {
            try {
                val name=withContext(Dispatchers.IO) {vault.createReflection(directory,plan,q,response)}
                val stack=heading("每日反思","留給日後的自己","已儲存  /  已回讀確認")
                stack.add(label(name,17,dark,true),top=20)
                stack.add(secondary("在 Obsidian 開啟"){open(name)},top=18)
                stack.add(button("回到首頁"){finish()},54,top=12)
            } catch(e:Exception) {
                if(isActive) {
                    val message=if(e is Vault.Changed || e is Vault.TooManyFiles)errorMessage(e)
                        else "寫入或回讀未確認。請先到資料夾檢查檔案，再決定下一步。"
                    AlertDialog.Builder(this@MemoryActivity).setMessage(message).setPositiveButton("保留草稿",null).show()
                }
            } finally {saving=false;window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)}
        }
    }
    override fun onStop() {
        if(!saving && work?.isActive==true){engine?.cancel();work?.cancel()}
        if(!isReflection && results!=null) {
            recall.clear()
            results?.removeAllViews()
            clearOnReturn=true
        }
        super.onStop()
    }
    override fun onRestart() {
        super.onRestart()
        if(clearOnReturn) {
            clearOnReturn=false
            results?.add(label("為反映日記變更，請再搜尋一次。",14,muted),top=14)
        }
    }
    override fun onDestroy() {engine?.cancel();scope.cancel();super.onDestroy()}
}
