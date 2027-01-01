package tw.daybook.pocket

import android.text.InputFilter
import android.widget.ProgressBar
import java.time.LocalDate
import kotlinx.coroutines.*

internal class PersonalActivity:PrivatePage(){
    private val runner by lazy { PersonalRunner(applicationContext) }
    private var preview=false
    override fun interruptWork()=runner.cancel()
    override fun leave(){
        if(preview)confirm("離開記憶回顧？","尚未儲存的回顧和回應會消失。","離開"){finish()}
        else finish()
    }
    override fun onStop(){
        if(!saving)runner.cancel()
        super.onStop()
    }
    override fun start()=choose("")
    private fun choose(message:String){
        preview=false
        val stack=layout("私人記憶")
        stack.add(label("回看一段時間裡的自己",23,dark,true),top=18)
        stack.add(label("Gemma 4 會在手機上提取記憶、對照不同日期，最後挑選一個反思問題。請保持畫面開啟。",15,muted),top=10)
        if(message.isNotBlank())stack.add(label(message,15,clay,true),top=16)
        val topic=field("","主題，例如散步。留白自動找共同詞",2){}.apply{
            filters=arrayOf(InputFilter.LengthFilter(24))
        }
        stack.add(card().apply{add(label("想回顧什麼？",16,teal,true));add(topic,top=10)},top=18)
        stack.add(button("整理近 90 天"){runReview(90,topic.text.toString().trim())},top=16)
        stack.add(secondary("整理近 365 天"){runReview(365,topic.text.toString().trim())},top=8)
        stack.add(label("只比對至少兩天都出現的詞。每一天取最後一篇符合的日記，最多取 6 天。摘要超過 108 字、示範、未完成通話、反思和附加原文都不納入。",14,muted),top=14)
    }
    private fun runReview(days:Int,topic:String){
        if(working)return
        if(topic.length==1 || topic.any{it.isISOControl()})return toast("請用至少兩個字的單行主題，或留白。")
        val folder=vault.tree ?: return choose("請重新選擇資料夾。")
        val today=LocalDate.now()
        val stack=layout("私人記憶")
        val status=label("正在讀取手機上的日記…",19,dark,true)
        stack.add(status,top=22)
        stack.add(ProgressBar(this),top=20)
        stack.add(link("停止整理"){back()},top=12)
        keep(true)
        work=scope.launch{
            try{
                val plan=withTimeout(90000){withContext(Dispatchers.IO){
                    PersonalAgent.plan(today,days,topic,vault.memory(folder,true))
                }}
                if(plan==null){
                    choose("讀到的摘要中找不到兩天的共同主題。請試其他詞或更長的時間範圍。")
                    return@launch
                }
                val review=withContext(Dispatchers.IO){
                    runner.execute(plan){name->status.post{status.text=name}}
                }
                ensureActive()
                if(vault.tree!=folder || today!=LocalDate.now())throw Vault.Changed()
                preview=true
                val page=layout("記憶回顧")
                page.add(label(plan.topic,26,dark,true),top=18)
                page.add(label("近 $days 天 · ${plan.total} 篇符合 · 選出 ${review.memories.size} 天",15,muted),top=6)
                page.add(label(review.status,13,teal),top=8)
                if(plan.partial)page.add(label("部分檔案或過長摘要未納入。",14,clay),top=6)
                page.add(label(review.comparison,17,dark,true),top=18)
                review.memories.forEach{n->
                    page.add(card().apply{
                        add(label(if(n==review.pair.first || n==review.pair.second)"${n.day}　對照" else n.day.toString(),14,teal,true))
                        add(label(n.summary,16,dark),top=6)
                        add(link("查看原日記"){open(n.file)})
                        add(secondary("確認為長期記憶"){editCard(note=n){toast("已在手機記住，可回首頁管理。")}})
                    },top=10)
                }
                page.add(label(review.question,19,dark,true),top=20)
                val response=field("","我的回應（選填）",3){}.apply{filters=arrayOf(InputFilter.LengthFilter(1200))}
                page.add(card().apply{add(response)},top=10)
                page.add(button("確認並另存回顧"){
                    if(saving || working)return@button
                    val reply=response.text.toString()
                    confirm("新增一篇記憶回顧？","將上面的摘要、來源連結和回應另存到筆記庫。若筆記庫啟用同步，這份副本也可能同步。","確認新增"){
                        if(!saving && !working && reply==response.text.toString()){
                            saving=true
                            scope.launch{
                                try{
                                    val file=withContext(Dispatchers.IO){vault.createPersonal(folder,review,reply)}
                                    preview=false
                                    val done=layout("已儲存記憶回顧")
                                    done.add(label("已回讀核對，原日記保持不變。",17,dark,true),top=18)
                                    done.add(button("在 Obsidian 開啟"){open(file)},top=16)
                                }catch(_:Vault.Changed){toast("來源或日期已變動，請重新整理。")}
                                catch(_:Exception){toast("未能確認寫入，請先檢查筆記庫。")}
                                finally{saving=false}
                            }
                        }
                    }
                },top=16)
            }catch(e:Exception){if(!isFinishing && !isDestroyed)choose(problem(e))}
            catch(_:LinkageError){choose("無法載入手機模型。")}
            finally{keep(false)}
        }
    }
}
