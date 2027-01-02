package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import java.util.UUID
import org.json.JSONObject
import tw.daybook.memory.*

/** Lab UID only. Never opens a real vault, microphone or transport. Receipts are synthetic. */
internal object ConsentProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val day=LocalDate.of(2027,1,2)
        val workspace="lab-"+UUID.randomUUID()
        val store=CardStore(app,workspace)
        val initial=store.update {
            it.save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.NORMAL)
                .save(null,Kind.PREFERENCE,"我也喜歡黃色風箏",privacy=Privacy.NORMAL)
                .save(null,Kind.PREFERENCE,"我喜歡藍綠色風箏",privacy=Privacy.MANUAL)
                .save(null,Kind.PREFERENCE,"我喜歡白色風箏",privacy=Privacy.LOCAL)
        }
        var mode=Mode.LIVE
        val session=MemorySession<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope(workspace,mode)})
        val agent=LiveMemoryAgent({store.read()},{error("card fixture")}){error("no encoder needed")}
        suspend fun request(at:Long,q:String):Pair<Turn<LiveSuggestion>,LiveSuggestion> {
            val turn=checkNotNull(session.begin(Utterance(at,q)))
            val execution=agent.dispatch(session,turn,day,elapsedRealtime())
            check(execution.trace==SkillTrace(Outcome.READY,LiveSkill.CARDS.id,LiveSkill.CARDS.tool,1))
            val result=execution.value
            return turn to checkNotNull(result)
        }
        val start=elapsedRealtime()
        val (first,one)=request(1,"我喜歡什麼顏色的風箏？")
        val cancelled=checkNotNull(session.preview(first))
        session.cancel(cancelled)
        check(session.authorize(cancelled){error("cancelled")}==null && session.stats.issued==0)
        val p=checkNotNull(session.preview(first))
        val sent=checkNotNull(session.authorize(p){one.source().reread(store.read(),null,day)})
        check(sent.text==one.text && sent.mode==Mode.LIVE)
        check(session.authorize(p){error("duplicate")}==null)
        check(session.receipt(sent.id,true) && !session.receipt(sent.id,true))
        val (second,two)=request(2,"還有別的嗎？")
        check(one.card!=two.card && two.depth==1)
        val candidate=checkNotNull(session.preview(second))
        val row=checkNotNull(two.card)
        store.update{it.save(row,row.kind,row.body)}
        check(session.authorize(candidate){two.source().reread(store.read(),null,day)}==null)
        check(session.stats.issued==1)
        step("consent",JSONObject().put("cancelled",true).put("duplicateBlocked",true)
            .put("revisionBlocked",true).put("follow",true).put("elapsedMs",elapsedRealtime()-start))

        val selected=LiveSource.Card(initial.rows.single{it.privacy==Privacy.MANUAL})
        val restricted=LiveSource.Card(initial.rows.single{it.privacy==Privacy.LOCAL})
        check(session.manual(selected.evidence)==null)
        session.clear()
        mode=Mode.PAUSED
        check(session.manual(restricted.evidence)==null)
        check(session.manual(selected.evidence,selected=false)==null)
        val manual=checkNotNull(session.manual(selected.evidence,selected=true))
        val approval=checkNotNull(session.authorize(manual){selected.reread(store.read(),null,day)})
        check(approval.mode==Mode.PAUSED && !session.receipt(sent.id,true))
        check(session.receipt(approval.id,false) && !session.receipt(approval.id,true))

        val entry=Entry(day.atTime(8,0),Origin.TEXT,"NEVER_SHARE")
        val note=checkNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft("測試散步",""),true)))
        val shelf=MemoryShelf(listOf(note),emptySet())
        val hit=RecallHit(note,note.summary,false,null,true,true,1f)
        val source=LiveSource.Diary(RecallQuery("散步",day,day),hit,"只傳校對過的文字")
        val preview=checkNotNull(session.manual(source.evidence))
        val edited=checkNotNull(session.authorize(preview){source.reread(store.read(),shelf,day)})
        check(edited.text==source.evidence.text && session.receipt(edited.id,true))
        val stale=checkNotNull(session.manual(source.evidence))
        store.update{it.save(null,Kind.FACT,"僅供測試",source=note.id,privacy=Privacy.LOCAL)}
        check(session.authorize(stale){source.reread(store.read(),shelf,day)}==null)
        session.close()
        val stats=session.stats
        check(stats==Stats(3,2,1) && !stats.waiting && edited.text !in stats.summary())
        step("simulated_receipts",JSONObject().put("issued",stats.issued).put("received",stats.received)
            .put("unconfirmed",stats.unconfirmed).put("protectedDiaryBlocked",true)
            .put("manualOnly",true).put("localBlocked",true).put("lateIgnored",true))
    }
}
