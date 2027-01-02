package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import java.util.UUID
import org.json.JSONObject
import tw.daybook.memory.*

/** Offline device checks through the production workflow. All records and receipts are synthetic. */
internal object HarnessProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val day=LocalDate.of(2027,1,2)
        val folder="flow-"+UUID.randomUUID()
        val store=CardStore(app,folder)
        val cards=store.update {
            it.save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.NORMAL)
                .save(null,Kind.PREFERENCE,"我也喜歡黃色風箏",privacy=Privacy.NORMAL)
                .save(null,Kind.PREFERENCE,"我喜歡黑色風箏",privacy=Privacy.MANUAL)
                .save(null,Kind.PREFERENCE,"我喜歡紅色風箏",privacy=Privacy.LOCAL)
        }
        val entry=Entry(day.minusDays(1).atTime(8,15),Origin.TEXT,"NEVER_SHARE")
        val note=checkNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft("公園跑步三公里","準備飲水"),true)))
        val shelf=MemoryShelf(listOf(note),emptySet())
        var mode=Mode.LIVE
        var reads=0
        var scans=0
        var sent=0
        var seq=0L
        val agent=LiveMemoryAgent({reads++;store.read()},{scans++;shelf}){BgeEncoder(app)}
        val all=LiveHarness.policy(LiveSkill.defaults,true)
        val f=WorkflowEngine<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope(folder,mode)},all,historyLimit=8)
        val q="我喜歡什麼顏色的風箏？"
        suspend fun lookup(words:String,expected:Outcome):Pair<Turn<LiveSuggestion>,LiveSuggestion?> {
            val t=checkNotNull(f.begin(Utterance(++seq,words)))
            val result=agent.dispatch(f,t,day,elapsedRealtime())
            if(result.trace.outcome!=expected){
                val frame=SpokenIntent.inspect(words,null)
                step("mismatch",JSONObject().put("turn",seq).put("expected",expected.name)
                    .put("actual",result.trace.outcome.name).put("calls",result.trace.calls)
                    .put("signal",frame.input.signal.name).put("rank",CardRanking.rank(cards.rows,words,day).size)
                    .put("requested",frame.input.request?.let{CardRanking.rank(cards.rows,it.words,day).size} ?: -1)
                    .put("reads",reads).put("checks",f.snapshot().checks))
            }
            check(result.trace.outcome==expected)
            return t to result.value
        }
        suspend fun confirm(p:Preview,v:LiveSuggestion):Handoff? {
            var exact=false
            val h=f.confirm(p,{v.source().reread(store.read(),null,day)}) {
                sent++
                exact=it.text==v.text && it.mode==Mode.LIVE
                exact
            }
            if(h!=null)check(exact)
            return h
        }
        f.replacePolicy(LiveHarness.policy(setOf(LiveSkill.SUMMARY),true))
        lookup(q,Outcome.DENIED)
        check(f.snapshot().blocked==1 && reads==0 && scans==0 && sent==0)
        f.replacePolicy(all)
        val (oneTicket,first)=lookup(q,Outcome.READY)
        val one=checkNotNull(first)
        val cancel=checkNotNull(f.preview(oneTicket,inline=true))
        f.cancel(cancel)
        check(confirm(cancel,one)==null && sent==0)
        val p=checkNotNull(f.preview(oneTicket))
        val firstSent=checkNotNull(confirm(p,one))
        check(confirm(p,one)==null && f.receipt(firstSent.id,true))
        val (twoTicket,second)=lookup("還有別的嗎？",Outcome.READY)
        val two=checkNotNull(second)
        check(two.depth==1 && one.card!=two.card && two.card?.privacy==Privacy.NORMAL)
        val secondSent=checkNotNull(confirm(checkNotNull(f.preview(twoTicket,inline=true)),two))
        check(!f.receipt(firstSent.id,true) && f.receipt(secondSent.id,true))
        val (diaryTicket,diary)=lookup("昨天我有去公園跑步嗎？",Outcome.READY)
        check(f.preview(diaryTicket,inline=true)==null && checkNotNull(diary).text.contains("三公里"))
        f.cancel(checkNotNull(f.preview(diaryTicket)))
        val (following,action)=lookup("下一步呢？",Outcome.READY)
        check(f.preview(following,inline=true)==null && checkNotNull(action).text.contains("飲水"))
        check(scans==2 && f.stats==Stats(2,2,0))
        val (editTicket,edit)=lookup(q,Outcome.READY)
        val old=checkNotNull(edit)
        val revised=checkNotNull(f.preview(editTicket,inline=true))
        val row=checkNotNull(old.card)
        store.update {it.save(row,row.kind,row.body)}
        check(confirm(revised,old)==null)
        val (staleTicket,stale)=lookup(q,Outcome.READY)
        val revoked=checkNotNull(f.preview(staleTicket,inline=true))
        f.replacePolicy(PolicyEngine())
        check(confirm(revoked,checkNotNull(stale))==null)
        f.replacePolicy(all)
        mode=Mode.PAUSED
        val privateItem=LiveSource.Card(cards.rows.single{it.privacy==Privacy.MANUAL})
        check(f.manual(privateItem.evidence)==null)
        check(f.manual(LiveSource.Card(cards.rows.single{it.privacy==Privacy.LOCAL}).evidence,true)==null)
        f.cancel(checkNotNull(f.manual(privateItem.evidence,true)))
        f.close()
        val snapshot=f.snapshot()
        check(snapshot.reads==6 && reads==6 && snapshot.checks==3 && sent==2 && snapshot.stats==Stats(2,2,0))
        check(snapshot.recent.size==8 && snapshot.recent.last().stage==Stage.CLOSE)
        val output=snapshot.toString()+LiveHarness.describe(snapshot)
        check(listOf(folder,"風箏","公園","NEVER_SHARE","飲水").none{it in output})
        step("workflow",JSONObject().put("tools",snapshot.reads).put("blocked",snapshot.blocked)
            .put("checks",snapshot.checks).put("received",snapshot.stats.received)
            .put("cancelled",snapshot.cancelled).put("policyBeforeRead",true).put("revoked",true)
            .put("duplicateRejected",true).put("directDiaryBlocked",true).put("redacted",true)
            .put("bounded",snapshot.recent.size).put("lookupMs",snapshot.lookupMs).put("verifyMs",snapshot.verifyMs))
    }
}
