package tw.daybook.pocket

import android.app.AlertDialog
import android.widget.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.Locale
import kotlinx.coroutines.*

internal class MonthActivity:PeriodPage("月") {
    private var month=YearMonth.now()

    override fun start(){
        val now=LocalDateTime.now()
        val due=ReflectionGate.due(now,null,null,null,null,vault.monthHour,vault.monthRun)
        if(intent.getBooleanExtra("automatic",false) && due==ScheduledReview.MONTH){
            month=YearMonth.from(now).minusMonths(1)
            prepare(month)
        }else choose()
    }
    private fun choose(message:String="",existing:String?=null){
        resetDraft()
        val today=LocalDate.now()
        val current=YearMonth.from(today)
        month=minOf(month,current)
        val target=month
        val stack=layout("每月反思")
        stack.add(label("${target.year} 年 ${target.monthValue} 月",25,dark,true),top=14)
        stack.add(label("${target.atDay(1)}  —  ${minOf(today,target.atEndOfMonth())}",15,teal,true),top=6)
        stack.add(LinearLayout(this).apply {
            add(secondary("往前一月"){month=target.minusMonths(1);choose()},weight=1f)
            add(secondary("完整上月"){month=current.minusMonths(1);choose()},weight=1f,gap=6)
            add(secondary("本月至今"){month=current;choose()},weight=1f,gap=6)
        },top=15)
        val info=card()
        if(message.isNotEmpty())info.add(label(message,16,if(existing==null)clay else teal,true))
        if(existing==null){
            info.add(label("回顧不同時段的日記，找出跨日出現的主題。Gemma 4 會從最多七天的片段中挑選一句，邀請你回想。",16,dark),top=6)
            if(target==current)info.add(label("這個月可以先預覽。若提早儲存，同月就不會再新增第二份。",14,muted),top=8)
            info.add(button("整理這個月"){prepare(target)},54,top=14)
        }else{
            info.add(label(existing,14,muted),top=8)
            info.add(button("在 Obsidian 開啟"){open(existing)},54,top=14)
        }
        stack.add(info,top=14)
        val timing=card()
        val hour=vault.monthHour
        timing.add(label(if(hour==null)"目前為手動月反思" else getString(R.string.monthly_time,hour),17,teal,true))
        timing.add(label("開啟後，每月 1 日指定時間過後，第一次停留在空白的本機首頁時會整理完整上月。只產生草稿，關閉 App 不執行。",14,muted),top=8)
        timing.add(secondary(if(hour==null)"設定每月自動反思" else "調整每月時間"){
            val times=(0..23).map{"%02d:00".format(Locale.ROOT,it)}.toTypedArray()
            var selected=hour ?: 20
            AlertDialog.Builder(this).setTitle("每月 1 日的前景反思時間")
                .setSingleChoiceItems(times,selected){_,i->selected=i}
                .setPositiveButton("同意並開啟"){_,_->
                    runCatching{vault.monthHour=selected}.onSuccess{choose(message,existing)}
                        .onFailure{toast("請先確認資料夾授權。")}
                }.setNegativeButton("取消",null).show()
        },top=12)
        if(hour!=null)timing.add(link("關閉每月自動反思"){vault.monthHour=null;choose(message,existing)})
        stack.add(timing,top=14)
        stack.add(label("按日曆月整理，最多讀取最近 1,600 份候選檔案。只採用拾日日記的摘要，略過示範、反思與未完整的字幕。",13,muted),top=12)
    }
    private fun prepare(target:YearMonth){
        if(working)return
        val folder=vault.tree ?: return choose("請重新選擇日記資料夾。")
        val today=LocalDate.now()
        val current=YearMonth.from(today)
        if(target>current || target!=month)return choose("日期已更換，請再選一次。")
        if(target==current.minusMonths(1))vault.markMonth(target)
        val stack=layout("每月反思")
        stack.add(label("整理 $target 的片段",23,dark,true),top=20)
        stack.add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true},top=18)
        val status=label("正在核對日期和筆記…",15,muted)
        stack.add(status,top=14)
        stack.add(link("取消整理"){back()},top=8)
        keep(true)
        work=scope.launch {
            try{
                val shelf=withTimeout(90000){withContext(Dispatchers.IO){vault.memory(folder,history=true)}}
                if(target in shelf.months){
                    choose("這個月已經有一篇反思。","$target-拾日月反思.md")
                    return@launch
                }
                status.setText(R.string.monthly_thinking)
                val plan=withTimeout(15000){withContext(Dispatchers.Default){
                    MonthAgent.plan(today,target,shelf){ensureActive()}
                }}
                if(plan==null){
                    choose(if(shelf.limited || shelf.skipped>0)"已讀取的資料裡找不到這個月的日記，部分檔案未納入。"
                        else "這個月還沒有可用的日記。可以回顧其他月份，或先寫一篇。")
                    return@launch
                }
                val result=withContext(Dispatchers.IO){MonthAgent.reflect(plan){recall.generate(it)}}
                ensureActive()
                if(today!=LocalDate.now() || folder!=vault.tree)throw Vault.Changed()
                showDraft(plan.range,plan.days,plan.total,plan.items,plan.filename,plan.complete,result,plan.partial,
                    plan.topic){q,r,a->vault.createMonth(folder,plan,q,r,a)}
            }catch(e:Exception){if(!isFinishing && !isDestroyed)choose(problem(e))}
            finally{keep(false)}
        }
    }
}
