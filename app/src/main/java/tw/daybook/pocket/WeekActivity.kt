package tw.daybook.pocket

import android.app.AlertDialog
import android.widget.*
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

internal class WeekActivity:PeriodPage("週") {
    private var previous=false

    override fun start(){
        val now=LocalDateTime.now()
        val automatic=intent.getBooleanExtra("automatic",false)
        val due=ReflectionGate.due(now,null,null,vault.weekHour,vault.weekRun)
        if(automatic && due==ScheduledReview.WEEK) {
            previous=true
            prepare(BookWeek.of(now.toLocalDate()).previous())
        }else choose()
    }
    private fun current():BookWeek {
        val current=BookWeek.of(LocalDate.now())
        return if(previous)current.previous() else current
    }
    private fun choose(message:String="",existing:BookWeek?=null) {
        resetDraft()
        val week=current()
        val stack=layout("每週反思")
        stack.add(label("回看一週的腳步",24,dark,true),top=12)
        stack.add(label("${week.start}  —  ${minOf(week.end,LocalDate.now())}",15,teal,true),top=6)
        val row=LinearLayout(this).apply {
            background=box(border,18)
            setPadding(dp(4),dp(4),dp(4),dp(4))
            for((key,title) in listOf(false to "本週至今",true to "完整上週")){
                add(button(title,if(previous==key)white else border,teal){
                    previous=key;choose()
                }.apply{isSelected=previous==key},48,weight=1f)
            }
        }
        stack.add(row,top=18)
        val info=card()
        if(message.isNotEmpty())info.add(label(message,16,if(existing==null)clay else teal,true),top=6)
        if(existing==null) {
            info.add(label("每天取最後一篇日記。手機會比對不同日子的語意，再由 Gemma 4 挑選值得回想的原句。",16,dark),top=6)
            if(!previous)info.add(label("本週可以先預覽。若提早儲存，這一週就不會再建立第二份。",14,muted),top=10)
            info.add(button("整理這一週"){prepare(week)},54,top=14)
        }else{
            info.add(label(existing.filename,14,muted),top=8)
            info.add(button("在 Obsidian 開啟"){open(existing.filename)},54,top=14)
        }
        stack.add(info,top=14)
        val card=card()
        val hour=vault.weekHour
        card.add(label(if(hour==null)"目前為手動週反思" else getString(R.string.weekly_time,hour),17,teal,true))
        card.add(label("開啟後，週一指定時間過後，第一次停留在空白的本機首頁時回顧完整上週。只產生草稿，關閉 App 不會執行。",14,muted),top=8)
        card.add(secondary(if(hour==null)"設定每週自動反思" else "調整週一時間"){
            val times=(0..23).map{"%02d:00".format(Locale.ROOT,it)}.toTypedArray()
            var selected=hour ?: 20
            AlertDialog.Builder(this).setTitle("每週一的前景反思時間")
                .setSingleChoiceItems(times,selected){_,i->selected=i}
                .setPositiveButton("同意並開啟"){_,_->
                    runCatching {vault.weekHour=selected}.onSuccess {choose(message,existing)}
                        .onFailure {toast("請先確認資料夾授權。")}
                }.setNegativeButton("取消",null).show()
        },top=12)
        if(hour!=null)card.add(link("關閉每週自動反思"){vault.weekHour=null;choose(message,existing)})
        stack.add(card,top=14)
        stack.add(label("一週從週一到週日。只取已授權資料夾的拾日日記，略過原文、反思、示範與未完整字幕。",13,muted),top=12)
    }
    private fun prepare(week:BookWeek){
        if(working)return
        val folder=vault.tree ?: return choose("請重新選擇日記資料夾。")
        val today=LocalDate.now()
        if(week!=current())return choose("日期已更換，請再選一次。")
        if(previous)vault.markWeek(week)
        val stack=layout("每週反思")
        stack.add(label("整理一週的片段",23,dark,true),top=20)
        stack.add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true},top=18)
        val status=label("正在核對日期和筆記…",15,muted)
        stack.add(status,top=14)
        stack.add(link("取消整理"){back()},top=8)
        keep(true)
        work=scope.launch {
            try {
                val shelf=withTimeout(30000){withContext(Dispatchers.IO){vault.memory(folder)}}
                if(week.start in shelf.weeks){choose("這一週已經有一篇反思。",week);return@launch}
                val plan=WeekAgent.plan(today,week,shelf)
                val partial=shelf.limited || shelf.skipped>0
                if(plan==null){
                    choose(if(partial)"已讀取的資料裡找不到這週的日記，部分檔案未納入。"
                        else "這一週還沒有可用的日記。可切換週別，或先回到首頁寫一篇。")
                    return@launch
                }
                status.setText(R.string.weekly_thinking)
                val result=withTimeout(95000){withContext(Dispatchers.IO){
                    val match=WeekAgent.related(plan){BgeEncoder(applicationContext)}
                    ensureActive()
                    WeekAgent.reflect(plan,match){recall.generate(it)}
                }}
                ensureActive()
                if(today!=LocalDate.now() || folder!=vault.tree)throw Vault.Changed()
                showDraft(plan.range,plan.items.size,plan.total,plan.items,plan.week.filename,
                    plan.complete,result,partial){q,r,a->vault.createWeek(folder,plan,q,r,a)}
            }catch(e:Exception){if(!isFinishing && !isDestroyed)choose(problem(e))}
            finally{keep(false)}
        }
    }
}
