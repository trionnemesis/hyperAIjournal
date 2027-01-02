package tw.daybook.pocket

import kotlinx.coroutines.*
import tw.daybook.memory.LearnedTerm
import tw.daybook.memory.PersonalVocabulary
import tw.daybook.memory.TermState

/** Every learned word is visible here and can be stopped or removed. Nothing is shared. */
internal class WordsActivity:PrivatePage(){
    override fun leave()=finish()
    override fun start()=refresh()

    private fun change(action:(PersonalVocabulary)->PersonalVocabulary){
        val folder=vault.tree ?: return finish()
        if(saving || working)return
        saving=true
        scope.launch {
            try{
                withContext(Dispatchers.IO){WordStore(applicationContext,folder.toString()).update(action)}
            }catch(_:Exception){toast("詞彙沒有更新，請重新開啟核對。")}
            finally{saving=false}
            refresh()
        }
    }

    private fun refresh(){
        val folder=vault.tree ?: return finish()
        val page=layout("個人詞彙")
        val info=label("讀取手機內的詞彙…",15,muted)
        page.add(info,top=12)
        work=scope.launch {
            val words=try{withContext(Dispatchers.IO){WordStore(applicationContext,folder.toString()).read()}}
                catch(e:CancellationException){throw e}
                catch(_:Exception){
                    info.text="無法開啟詞彙。搜尋仍會照原字進行。"
                    page.add(secondary("清除全部詞彙"){clear(folder)},top=12)
                    return@launch
                }
            if(folder!=vault.tree)return@launch finish()
            info.text="把常被聽錯的同音字，對應到你要說的詞。只改手機搜尋，字幕和日記保持原樣。"
            page.add(secondary(if(words.automatic)"自動記住我的更正 · 開" else "自動記住我的更正 · 關"){
                change {it.automatic(!words.automatic)}
            },top=12)
            page.add(label("開啟後，點「是」或改字送出就會記錄，不必再點「記住」。仍要兩次確認並通過手機上的影子比對才會直接使用。",13,muted),top=6)
            if(words.terms.isEmpty())page.add(label("還沒有詞彙。查不到資料時，手機會問你是不是聽錯了同音字。",15,muted),top=18)
            for(term in words.terms)page.add(row(term),top=12)
            if(words.terms.isNotEmpty())page.add(link("清除全部詞彙"){clear(folder)},top=14)
            page.add(label("依日記資料夾加密保存，最多 ${PersonalVocabulary.LIMIT} 個詞。不存問題或錄音，不進備份，也不傳給 Live。",13,muted),top=14)
        }
    }

    private fun row(term:LearnedTerm)=card().apply {
        add(label("${term.heard}  →  ${term.meant}",19,dark,true))
        add(label(when(term.state){
            TermState.ACTIVE->"直接使用"
            TermState.TRIAL->"試用 · 先問再查"
            TermState.PAUSED->"已停用"
        }+"　·　確認 ${term.confirmed} 次",14,if(term.state==TermState.PAUSED)clay else teal),top=8)
        add(android.widget.LinearLayout(this@WordsActivity).apply {
            if(term.state==TermState.PAUSED)add(secondary("重新試用"){confirmAgain(term)},weight=1f)
            else add(secondary("停用"){change {var next=it.reject(term.heard)
                if(next.find(term.heard)?.state==TermState.TRIAL)next=next.reject(term.heard)
                next}},weight=1f)
            add(link("刪除"){change {it.forget(term.heard)}},weight=1f,gap=8)
        },top=10)
    }

    private fun confirmAgain(term:LearnedTerm)=change {
        // A deliberate restart is one confirmation. The replay runs again on the next one.
        it.confirm(term.heard,term.meant,false)
    }

    private fun clear(folder:android.net.Uri)=confirm("清除全部個人詞彙？","之後會照原字搜尋。記憶卡和日記不會更改。","清除"){
        if(saving || folder!=vault.tree)return@confirm
        saving=true
        scope.launch {
            try{withContext(Dispatchers.IO){WordStore(applicationContext,folder.toString()).clear()}}
            catch(_:Exception){toast("無法清除，請稍後再試。")}
            finally{saving=false}
            refresh()
        }
    }
}
