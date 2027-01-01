package tw.daybook.pocket

import android.app.AlertDialog
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.view.isEmpty
import kotlinx.coroutines.*

/** Shared two-step review and save. Persist only through the originating plan's checked write. */
internal abstract class PeriodPage(private val unit:String):PrivatePage() {
    private var draft=false
    protected fun resetDraft(){draft=false}
    protected fun showDraft(range:String,days:Int,total:Int,items:List<MemoryNote>,filename:String,
                            complete:Boolean,result:ReflectionResult,partial:Boolean,topic:String?=null,
                            write:suspend(String,String,String)->String) {
        val next=if(unit=="月")"下個月" else "下週"
        val stack=layout("每${unit}反思")
        draft=true
        stack.add(label(range,15,teal,true),top=8)
        stack.add(label("$days 天，$total 篇日記",23,dark,true),top=6)
        if(unit=="月"){
            if(topic!=null)stack.add(label("多次提到「$topic」",16,teal,true),top=9)
            val daysRow=LinearLayout(this)
            for(n in items){
                daysRow.add(label(n.day.dayOfMonth.toString(),15,teal,true).apply {
                    gravity=android.view.Gravity.CENTER
                    contentDescription="選入 ${n.day}"
                    background=box(mist,14)
                },38,weight=1f,gap=if(daysRow.isEmpty())0 else 4)
            }
            stack.add(daysRow,top=10)
            stack.add(label("選入 ${items.size} 天的摘要，可在下方查看原句。",13,muted),top=6)
        }
        stack.add(label(if(result.modelUsed)"Gemma 4 已選出原句，可以修改問題和回應。"
            else "未取得可核對的模型焦點，這次使用固定提問。",14,muted),top=8)
        if(partial) stack.add(label("部分日記未納入，統計只涵蓋已讀取的內容。",14,clay),top=6)
        var question=result.question
        var response=""
        var action=""
        val edit=card()
        fun entry(title:String,prompt:String,init:String,limit:Int,update:(String)->Unit) {
            edit.add(label(title,14,teal,true),top=8)
            edit.add(field(init,prompt,2,update).apply{contentDescription=title;filters=arrayOf(InputFilter.LengthFilter(limit))},top=5)
            edit.add(View(this).apply{setBackgroundColor(border)},1,top=7)
        }
        entry("給自己的問題","留下一個問題",question,240){question=it}
        entry("我的回應","寫下你的想法，選填","",2000){response=it}
        entry("${next}想試的事","留一個小行動，選填","",600){action=it}
        stack.add(edit,top=12)
        stack.add(label(if(unit=="月")"每七天選一篇，另保留共同主題的日期。儲存下方片段、來源連結與你的文字。" else "每天選一篇，儲存下方摘要片段、來源連結與你的文字。",14,muted),top=12)
        stack.add(button("確認並儲存${unit}反思"){
            if(question.isBlank())toast("請先留下一個問題。")
            else if(!saving){
                val early=if(complete)"" else "\n本${unit}尚未結束，儲存後不會自動補入其餘日記。"
                confirm("新增每${unit}反思？","將在 ${vault.title} 建立明文 Markdown：\n${filename}$early\n\n不會覆寫原本的日記。","新增${unit}反思"){
                    save(question,response,action,write)
                }
            }
        },54,top=12)
        for(n in items) {
            val tile=card()
            tile.add(label("${n.day}   ·   ${n.source.label}",14,teal,true))
            tile.add(label(WeekAgent.excerpt(n),16,dark),top=7)
            tile.add(link("在 Obsidian 開啟"){open(n.file)})
            stack.add(tile,top=12)
        }
        stack.add(link("放棄草稿"){back()},top=12)
    }
    private fun save(q:String,response:String,action:String,write:suspend(String,String,String)->String){
        if(!draft || working || saving)return
        saving=true
        dismissKeyboard()
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        work=scope.launch {
            try{
                val file=withContext(Dispatchers.IO){write(q,response,action)}
                draft=false
                val stack=layout("每${unit}反思")
                stack.add(label("已儲存並回讀確認",22,teal,true),top=20)
                stack.add(label(file,16,dark),top=10)
                stack.add(secondary("在 Obsidian 開啟"){open(file)},top=20)
                stack.add(button("回到首頁"){finish()},54,top=12)
            }catch(e:Exception){
                if(isActive){
                    val error=if(e is Vault.Changed || e is Vault.TooManyFiles || e is SecurityException)problem(e)
                        else "寫入或回讀未確認。請先檢查資料夾中的檔案。"
                    AlertDialog.Builder(this@PeriodPage).setMessage(error).setPositiveButton("保留草稿",null).show()
                }
            }finally{saving=false;window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)}
        }
    }
    override fun leave(){
        if(!draft)finish()
        else confirm("離開${unit}反思？","尚未儲存的問題和回應將被捨棄，原本的日記不會改變。","放棄"){finish()}
    }
}
