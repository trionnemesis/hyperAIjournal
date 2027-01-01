package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import android.net.TrafficStats
import android.os.Process
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/** Fixed synthetic corpus only. No note contents, platform IDs or arbitrary paths in receipts. */
internal object MemoryProbe {
    suspend fun verify(app:Context,mode:String,report:(String,JSONObject)->Unit) {
        require(mode in setOf("seed","inspect","stored","prompt","due","finished"))
        val vault=Vault(app)
        check(vault.title=="Documents/Daybook-Lab-020")
        val today=LocalDate.now()
        val test=listOf(
            Triple(0L,Origin.DICTATION,Draft("我在河堤散步，拍下水面上的夕陽。","挑一張照片放進 RiverAlbum。")),
            Triple(0L,Origin.TEXT,Draft("晚餐後我整理了書桌。","")),
            Triple(1L,Origin.LIVE,Draft("上次沿著河堤散步，聽見樹上的鳥叫。","備份 RiverAlbum。")),
            Triple(12L,Origin.TEXT,Draft("到圖書館借了一本科普書。","")),
            Triple(1L,Origin.DEMO,Draft("河堤散步示範辦馬拉松。","RiverAlbum")),
            Triple(1L,Origin.PARTIAL,Draft("河堤散步缺了最後一段字幕。","RiverAlbum"))
        )
        val rows=test.mapIndexed { i, (ago,source,draft)->
            Entry(today.minusDays(ago).atTime(9,i),source,"RawOnly 範例原文",UUID.fromString("cab0000$i-0000-4000-8000-00000000000$i")) to draft
        }
        val uid=Process.myUid()
        val sent=TrafficStats.getUidTxBytes(uid)
        val received=TrafficStats.getUidRxBytes(uid)
        if(mode=="seed") {
            val empty=vault.memory()
            check(empty.notes.isEmpty() && empty.reflected.isEmpty() && empty.skipped==0 && empty.excluded==0)
            for((note,draft) in rows) check(vault.create(note,draft,true)==note.filename)
            report("created",JSONObject().put("samples",rows.size))
        }
        val started=elapsedRealtime()
        val book=vault.memory()
        check(book.notes.size==4 && book.excluded==2 && book.skipped==0 && !book.limited)
        check(book.notes.all { n -> rows.any { (entry,draft)-> n.id==entry.id && n.file==entry.filename && n.summary==draft.summary && n.plan==draft.plan } })
        val index=NoteSearch(book.notes)
        val matches=index.find("河堤散步")
        check(matches.size==2 && matches.map { it.day }.toSet()==setOf(today,today.minusDays(1)))
        check(index.find("RiverAlbum").size==2)
        check(index.find("河堤",today,today).size==1)
        check(index.find("RawOnly").isEmpty() && index.find("馬拉松").isEmpty())
        check(index.find("圖書館",today.minusDays(6),today).isEmpty())
        check(index.find("圖書館",today.minusDays(29),today).size==1)
        report("retrieval",JSONObject().put("elapsedMs",elapsedRealtime()-started).put("eligible",book.notes.size)
            .put("excluded",book.excluded).put("days",matches.size).put("noOriginal",true).put("rangeChecked",true))
        val plan=requireNotNull(ReflectionAgent.plan(today,book.copy(reflected=emptySet())))
        check(plan.current.size==2 && plan.past.single().day==today.minusDays(1))
        if(mode=="prompt") {
            ModelFile.verify(app)
            val examples=listOf(
                "和朋友一起完成了三個月的設計專案，最後一天特別開心。",
                "我原本打算晨跑，最後決定改成下班後在公園慢慢走。",
                "我走回家的時候聞到桂花的味道。",
                "晚上煮了一鍋番茄湯，配剛烤好的麵包。",
                "傍晚到球場跟同事打籃球，聊了很久。",
                "剛收到了一封許久沒見的朋友寄來的信。"
            )
            val cases=listOf(plan)+examples.map { text ->
                val entry=Entry(today.atTime(12,0),Origin.TEXT,text)
                val note=requireNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft(text,""),false)))
                requireNotNull(ReflectionAgent.plan(today,MemoryShelf(listOf(note),emptySet())))
            }
            LocalModel(app,false).use { engine ->
                engine.start()
                var accepted=0
                for((index,candidate) in cases.withIndex()){
                    var focus=""
                    val result=ReflectionAgent.run(candidate){ prompt ->
                        engine.infer(prompt).text.also { focus=it }
                    }
                    if(result.modelUsed) accepted++
                    report("grounding",JSONObject().put("case",index).put("used",result.modelUsed)
                        .put("focus",focus.take(48)).put("question",result.question))
                }
                check(accepted>=6)
            }
        } else if(mode=="due" || mode=="finished") {
            // Exercise an elapsed hour only in the disposable lab. Never touch the device clock.
            check(today in book.reflected)
            if(mode=="due") {
                vault.autoHour=0
                vault.markRun(today.minusDays(1))
                check(DailyGate.due(java.time.LocalDateTime.now(),vault.autoHour,vault.lastRun))
                report("due",JSONObject().put("enabled",true))
            } else {
                val triggered=vault.lastRun==today && vault.autoHour==0
                vault.autoHour=null
                check(triggered && vault.autoHour==null)
                report("finished",JSONObject().put("triggered",true).put("disabled",true))
            }
        } else if(mode=="stored") {
            check(today in book.reflected && ReflectionAgent.plan(today,book)==null)
            val stopped=try {vault.createReflection(requireNotNull(vault.tree),plan,"驗證第二次儲存會被擋下？","");false}
                catch(_:Vault.Changed){ true }
            check(stopped)
            report("duplicateBlocked",JSONObject().put("blocked",true))
        } else {
            check(book.reflected.isEmpty())
            ModelFile.verify(app)
            val t=elapsedRealtime()
            var calls=0
            var output=""
            val result=LocalModel(app,false).use { engine ->
                ReflectionAgent.run(plan) {
                    calls++
                    check("RawOnly" !in it && "馬拉松" !in it && "圖書館" !in it && "RiverAlbum" !in it)
                    engine.start()
                    engine.infer(it).text.also { raw->output=raw }
                }
            }
            val payload=JSONObject().put("elapsedMs",elapsedRealtime()-t).put("current",plan.current.size)
                .put("past",plan.past.size).put("calls",calls).put("modelUsed",result.modelUsed)
                .put("selection",output.take(80)).put("question",result.question)
            report("reflection",payload)
            check(calls==1 && result.modelUsed)
            check(plan.matches(today,vault.memory()))
            check(!plan.matches(today.plusDays(1),book))
            check(!plan.matches(today,book.copy(notes=book.notes-plan.past.toSet())))
        }
        val tx=TrafficStats.getUidTxBytes(uid)
        val rx=TrafficStats.getUidRxBytes(uid)
        val measured=listOf(sent,received,tx,rx).all { it>=0 }
        report("network",JSONObject().put("measured",measured).put("tx",if(measured)tx-sent else -1).put("rx",if(measured)rx-received else -1))
        if(measured) check(tx==sent && rx==received)
    }
}
