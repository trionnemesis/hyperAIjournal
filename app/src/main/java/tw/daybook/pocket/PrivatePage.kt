package tw.daybook.pocket

import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
import kotlinx.coroutines.*
import android.widget.LinearLayout.LayoutParams as Row

/** A foreground-only surface. No model, query, answer or directory is accepted via the Intent. */
internal abstract class PrivatePage:BookActivity() {
    protected val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    protected lateinit var vault:Vault
    protected val recall by lazy { PhoneRecall(applicationContext) }
    protected var work:Job?=null
    protected var saving=false
    // A cancelled native call can be releasing resources until its job actually completes.
    protected val working get()=work?.isCompleted==false
    protected abstract fun start()
    protected abstract fun leave()
    protected open fun interruptWork() {}
    protected fun editCard(old:Confirmed?=null,note:MemoryNote?=null,done:()->Unit){
        if(working || saving)return
        val folder=vault.tree ?: return
        val panel=Column().apply{setPadding(dp(22),dp(8),dp(22),dp(8))}
        val kind=Spinner(this).apply{
            adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,Kind.entries.map{it.title})
            setSelection((old?.kind ?: Kind.FACT).ordinal)
        }
        panel.add(kind,48)
        val edit=field(old?.body ?: note?.summary?.replace('\n',' ') ?: "","一筆記憶，最多 120 字",3){}.apply{
            filters=arrayOf(android.text.InputFilter.LengthFilter(120))
        }
        panel.add(edit,top=8)
        val privacy=Spinner(this).apply{
            adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,Privacy.entries.map{it.title})
            setSelection((old?.privacy ?: Privacy.MANUAL).ordinal)
        }
        panel.add(privacy,48)
        val expiry=Spinner(this).apply{
            adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,
                listOf("維持期限 · "+(old?.until?.toString()?:"不限"),"7 天","30 天","90 天","不限期"))
        }
        panel.add(expiry,48)
        panel.add(label("只存手機。若更正日記來源的內容，原日記整篇將不再供拾日檢索與反思。",13,muted),top=6)
        val dialog=android.app.AlertDialog.Builder(this).setTitle(if(old==null)"新增長期記憶" else "更正記憶")
            .setView(ScrollView(this).apply{addView(panel)}).setNegativeButton("取消",null).setPositiveButton("預覽",null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val value=edit.text.toString().trim()
            if(!Confirmed.valid(value)){toast("請使用 1 至 120 字的單行純文字。");return@setOnClickListener}
            val type=Kind.entries[kind.selectedItemPosition]
            val level=Privacy.entries[privacy.selectedItemPosition]
            val until=when(val index=expiry.selectedItemPosition){
                0->old?.until
                4->null
                else->java.time.LocalDate.now().plusDays(listOf(0L,7L,30L,90L)[index])
            }
            confirm("只在手機記住這一筆？",type.title+" · "+level.title+"\n"+(until?.let{"$it 起失效"}?:"不限期")+"\n\n"+value,"確認記住"){
                if(saving || working || folder!=vault.tree || !dialog.isShowing)return@confirm
                saving=true
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            if(note!=null && note !in vault.memory(folder,true).notes)throw Vault.Changed()
                            ensureActive()
                            check(folder==vault.tree)
                            CardStore(applicationContext,folder.toString()).update{
                                it.save(old,type,value,note?.id,note!=null && value!=note.summary,level,until)
                            }
                        }
                        dialog.dismiss()
                        saving=false
                        done()
                    }catch(_:Exception){toast("未確認寫入。請檢查來源是否已記住、已變動或已達上限。")}
                    finally{saving=false}
                }
            }
        }
    }
    protected fun dismissKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken,0)
        root.requestFocus()
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        vault=Vault(this)
        if(vault.tree==null){toast("請先選擇日記資料夾。");finish();return}
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true){
            override fun handleOnBackPressed()=back()
        })
        start()
    }
    protected fun back() {
        when {
            saving->toast("正在核對寫入內容，請稍候。")
            working->{work?.cancel();interruptWork();recall.cancel()}
            else->leave()
        }
    }
    protected fun layout(title:String,action:Button?=null):LinearLayout {
        dismissKeyboard()
        page.removeAllViews()
        scroll.scrollTo(0,0)
        val row=LinearLayout(this).apply {
            setPadding(dp(21),0,dp(14),0)
            gravity=Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply {setImageResource(R.drawable.ic_daybook)},Row(dp(30),dp(30)))
            add(label(title,20,dark,true),weight=1f,gap=10)
            if(action!=null)addView(action,Row(dp(62),dp(48)))
            addView(link("返回"){back()},Row(dp(62),dp(48)))
        }
        page.add(row,60)
        return body()
    }
    protected fun open(file:String) {
        if(working || saving)return
        scope.launch {
            val link=withContext(Dispatchers.IO){runCatching {vault.linkForObsidian(file)}.getOrNull()}
            if(link==null)toast("無法建立連結，請核對儲存庫。")
            else if(hasWindowFocus())openNote(link)
        }
    }
    protected fun keep(on:Boolean){
        if(on)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    protected fun problem(e:Exception)=when(e){
        is Vault.Changed->"日期、日記或儲存庫已變動，請重新整理。"
        is Vault.TooManyFiles->"目錄超過 5,000 項，請選擇較小的日記資料夾。"
        is TimeoutCancellationException->"這次處理超過時間，請縮短問題或縮小資料夾。"
        is CancellationException->"已停止本機運算。"
        is SecurityException->"授權已失效，請回到設定選擇日記資料夾。"
        else->"無法讀取日記或執行本機模型，請檢查資料夾及模型。"
    }
    override fun onStop(){
        if(!saving) {work?.cancel();recall.clear()}
        super.onStop()
    }
    override fun onDestroy(){ scope.cancel();recall.clear();super.onDestroy() }
}
