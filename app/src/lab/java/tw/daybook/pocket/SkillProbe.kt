package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import org.json.JSONObject
import tw.daybook.memory.*

/** Runs the same registry as a call, with synthetic providers in the offline lab UID. */
internal object SkillProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val day=LocalDate.of(2027,1,2)
        val entry=Entry(day.minusDays(1).atTime(9,0),Origin.TEXT,"NEVER_SHARE")
        val note=checkNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft("公園跑步三公里","準備飲水"),true)))
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.NORMAL)
        var lookups=0
        var reads=0
        var scans=0
        var encoders=0
        val agent=LiveMemoryAgent({reads++;cards},{scans++;MemoryShelf(listOf(note),emptySet())}){
            encoders++;BgeEncoder(app)
        }
        val session=MemorySession<LiveSuggestion>({elapsedRealtime()},{day},{SessionScope("skills",Mode.LIVE)})
        var turn=0L
        suspend fun ask(q:String,granted:Set<LiveSkill>,expected:LiveSkill?=null):LiveSuggestion? {
            val ticket=checkNotNull(session.begin(Utterance(++turn,q)))
            val answer=agent.dispatch(session,ticket,day,elapsedRealtime(),granted){lookups++}
            if(expected==null){
                check(answer.trace.calls==0 && answer.value==null && session.preview(ticket)==null)
            }else{
                check(answer.trace==SkillTrace(Outcome.READY,expected.id,expected.tool,1))
                check(answer.value!=null)
            }
            check(session.stats.issued==0)
            return answer.value
        }
        val card="我喜歡什麼顏色的風箏？"
        val diary="昨天我有去公園跑步嗎？"
        val follow="下一步呢？"
        val cardOnly=setOf(LiveSkill.CARDS)
        val summaryOnly=setOf(LiveSkill.SUMMARY)
        val journal=summaryOnly+LiveSkill.PLAN
        ask("我想不起來風箏的顏色",emptySet())
        ask(card,summaryOnly)
        ask(diary,cardOnly)
        check(reads+lookups+scans+encoders==0)
        val candidate=checkNotNull(ask(card,cardOnly,LiveSkill.CARDS))
        check(candidate.card==cards.rows.single() && scans==0 && encoders==0)
        val summary=checkNotNull(ask(diary,summaryOnly,LiveSkill.SUMMARY))
        check("三公里" in summary.text && "飲水" !in summary.text)
        ask(follow,summaryOnly)
        check(lookups==2 && reads==2 && scans==1)
        ask(diary,journal,LiveSkill.SUMMARY)
        val plan=checkNotNull(ask(follow,journal,LiveSkill.PLAN))
        check("飲水" in plan.text && "三公里" !in plan.text && plan.depth==1)
        check(plan.diary?.answers?.single()?.hit?.note==note)
        check(listOf(summary,plan).none{"NEVER_SHARE" in it.text})
        check(lookups==4 && reads==4 && scans==3)
        step("skills",JSONObject().put("registered",LiveSkill.entries.size).put("blocked",turn-lookups)
            .put("toolCalls",lookups).put("diaryScans",scans).put("scopedFollow",true)
            .put("autoSent",session.stats.issued))
    }
}
