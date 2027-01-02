package tw.daybook.pocket

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*

internal class CardsActivity:PrivatePage(){
    override fun leave()=finish()
    override fun start()=refresh()
    private var returning=false
    override fun onResume(){
        super.onResume()
        if(returning){returning=false;refresh()}
    }
    private fun refresh(){
        val folder=vault.tree ?: return finish()
        val page=layout("長期記憶")
        val info=label("讀取手機內的記憶…",15,muted)
        page.add(info,top=12)
        work=scope.launch{
            try{
                val store=CardStore(applicationContext,folder.toString())
                val state=withContext(Dispatchers.IO){store.read()}
                if(folder!=vault.tree)throw Vault.Changed()
                info.text=getString(R.string.card_totals,state.rows.size,state.hidden.size)
                page.add(button("新增長期記憶"){editCard{refresh()}},top=12)
                page.add(secondary("加密備份與還原"){
                    returning=true
                    startActivity(android.content.Intent(this@CardsActivity,BackupActivity::class.java))
                },top=8)
                page.add(secondary("個人詞彙"){
                    startActivity(android.content.Intent(this@CardsActivity,WordsActivity::class.java))
                },top=8)
                val expired=state.rows.count{it.expired()}
                if(expired>0)page.add(label("有 $expired 筆已到期，已停止分享。可更正期限或遺忘。",14,clay,true),top=10)
                page.add(label("依筆記庫分開保存，不寫入 Obsidian。解除授權只會隱藏，重新授權原資料夾可再讀取。移除 App 會失去這些記憶。",14,muted),top=10)
                val list=Column()
                var count=20
                fun draw(q:String){
                    list.removeAllViews()
                    val found=state.rows.filter{it.body.contains(q,true)||it.kind.title.contains(q)}.sortedByDescending{it.expired()}
                    for(item in found.take(count)){
                        val day=Instant.ofEpochMilli(item.updated).atZone(ZoneId.systemDefault()).toLocalDate()
                        list.add(card().apply{
                            val source=if(item.source==null)"手動" else "日記"
                            add(label("${item.kind.title}　·　$source　·　$day　·　第 ${item.version} 版",14,teal,true))
                            add(label(item.body,17,dark),top=10)
                            add(label(item.privacy.title+"　"+(item.until?.let{if(item.expired())"已到期" else "$it 起失效"}?:"不限期"),14,if(item.expired())clay else muted),top=8)
                            add(secondary("更正"){editCard(old=item){refresh()}},top=10)
                            add(link("遺忘這筆"){
                                if(saving || working)return@link
                                val extra=if(item.source==null)"" else "來源日記整篇將排除於拾日檢索與反思，保留排除標記。"
                                confirm("遺忘後無法復原","$extra 不刪除 Obsidian 原文、回顧副本，無法收回已分享內容。\n\n${item.body}","遺忘"){
                                    if(saving || working || folder!=vault.tree)return@confirm
                                    saving=true
                                    scope.launch{
                                        try{
                                            withContext(Dispatchers.IO){
                                                val left=store.update{it.forget(item)}.rows.map {Sounds.plain(it.body)}
                                                // A learned word must not outlive the only card that mentioned it.
                                                WordStore(applicationContext,folder.toString()).update {
                                                    it.purge(Sounds.plain(item.body),left)
                                                }
                                            }
                                            refresh()
                                        }catch(_:Exception){toast("刪除未確認，請重新開啟檢查。")}
                                        finally{saving=false}
                                    }
                                }
                            })
                        },top=12)
                    }
                    if(found.size>count)list.add(link("顯示更多"){count+=20;draw(q)})
                    if(found.isEmpty())list.add(label("沒有符合的記憶。",15,muted),top=14)
                }
                page.add(card().apply{add(field("","搜尋內容或類型",1){count=20;draw(it.trim())})},top=12)
                page.add(list)
                draw("")
            }catch(_:Exception){info.text="未能開啟記憶，請返回後重試。沒有覆寫資料。"}
        }
    }
}
