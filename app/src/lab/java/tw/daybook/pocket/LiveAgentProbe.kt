package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.time.LocalDate
import tw.daybook.memory.*
import org.json.JSONObject

/** Synthetic inputs and counters only. This variant has no network permission. */
internal object LiveAgentProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val today=LocalDate.of(2027,1,2)
        fun note(days:Long,body:String,plan:String=""):MemoryNote{
            val entry=Entry(today.minusDays(days).atTime(10,0),Origin.TEXT,"NEVER_SHARE")
            return MemoryNote.parse(entry.filename,entry.markdown(Draft(body,plan),true))!!
        }
        val old=note(7,"公園跑步三公里","換鞋")
        val recent=note(1,"公園跑步四公里","準備飲水")
        val blocked=note(0,"公園跑步五公里")
        val shelf=MemoryShelf(listOf(blocked,recent,old),emptySet())
        var cards=Cards().save(null,Kind.PREFERENCE,"我喜歡紫色風箏",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我喜歡橘色風箏",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我喜歡紅色風箏",privacy=Privacy.MANUAL)
            .save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.LOCAL,source=blocked.id)
            .save(null,Kind.PREFERENCE,"我喜歡綠色風箏",privacy=Privacy.NORMAL,until=today)
        var reads=0
        var scans=0
        var loads=0
        val agent=LiveMemoryAgent({reads++;cards},{scans++;shelf}){loads++;BgeEncoder(app)}
        suspend fun ask(q:String,last:LiveSuggestion?=null):LiveSuggestion? {
            val session=MemorySession<LiveSuggestion>({elapsedRealtime()},{today},{SessionScope("fixture",Mode.LIVE)})
            if(last!=null){
                val seed=checkNotNull(session.begin(Utterance(0,"seed")))
                session.retrieve(seed){tw.daybook.memory.Proposal(last,last.source().evidence)}
            }
            val ticket=checkNotNull(session.begin(Utterance(1,q)))
            return agent.dispatch(session,ticket,today,elapsedRealtime()).value
        }
        val silent=listOf("你好","我剛剛買了一隻風箏","我忘了帶雨傘","別查了","幫我查密碼","還有別的嗎","你喜歡什麼顏色的風箏")
        for(q in silent)check(ask(q)==null)
        check(reads==0 && scans==0 && loads==0)
        val spoken="我 喜欢 什么 颜色的 风 筝？"
        val normalized=Adaptive.normalize(NoteSearch.normalize(spoken))
        step("caption",JSONObject().put("subject","風箏" in normalized).put("preference","喜歡" in normalized)
            .put("standard","什麼" in normalized).put("variant","什麽" in normalized)
            .put("simplified","什么" in normalized).put("alternate","甚麼" in normalized)
            .put("route",LiveIntent.decide(spoken,null){error("unexpected model")}!=null)
            .put("matches",Adaptive.recommend(cards.rows,spoken,today).size))
        val start=elapsedRealtime()
        val one=checkNotNull(ask(spoken))
        val first=elapsedRealtime()
        val two=checkNotNull(ask("那，還有別的嗎？",one))
        val second=elapsedRealtime()
        check("橘色" in one.text && "紫色" in two.text && two.depth==1)
        check(scans==0 && loads==0 && ask("還有嗎",two)==null)
        check(ask("換個話題",one)==null)
        step("card",JSONObject().put("mutedInputs",silent.size).put("firstMs",first-start)
            .put("followMs",second-first).put("distinct",2))
        val beforeModel=elapsedRealtime()
        val implicit=checkNotNull(ask("我想不起來風箏的顏色"))
        check(implicit.card==one.card && loads==1)
        val afterModel=elapsedRealtime()
        val beforeReads=reads
        check(ask("我想知道風箏的原理")==null && reads==beforeReads && loads==2)
        step("intent",JSONObject().put("semanticMs",afterModel-beforeModel).put("accepted",1).put("rejected",1))
        val beforeDiary=elapsedRealtime()
        val prior=checkNotNull(ask("上週我有去公園跑步嗎？"))
        val afterDiary=elapsedRealtime()
        val next=checkNotNull(ask("那這週呢？",prior))
        val afterFollow=elapsedRealtime()
        val action=checkNotNull(ask("下一步呢？",next))
        val earlier=checkNotNull(ask("更早之前呢？",action))
        check("三公里" in prior.text && "四公里" in next.text && "飲水" in action.text)
        check(earlier.text==prior.text && next.valid(cards,shelf,today))
        check(listOf(prior,next,action,earlier).none { "NEVER_SHARE" in it.text || "五公里" in it.text })
        step("diary",JSONObject().put("firstMs",afterDiary-beforeDiary).put("followMs",afterFollow-afterDiary)
            .put("grounded",4).put("encoderLoads",loads))
        val original=checkNotNull(one.card)
        cards=cards.save(original,original.kind,original.body,privacy=Privacy.MANUAL)
            .save(null,Kind.FACT,"更正",source=recent.id,changed=true)
        check(!one.valid(cards,null,today) && ask("還有嗎",one)==null)
        check(!next.valid(cards,shelf,today) && ask("下一步呢",next)==null)
        check(ask("還有嗎",two.copy(at=elapsedRealtime()-90001))==null)
        val window=MemorySession<LiveSuggestion>({elapsedRealtime()},{today},{SessionScope("fixture",Mode.LIVE)})
        val cancelled=checkNotNull(window.begin(LiveUtterance(1,"還有嗎")))
        window.clear()
        check(window.retrieve(cancelled){error("cancelled")}==null)
        step("veto",JSONObject().put("staleCard",true).put("hiddenSource",true).put("expired",true).put("cancelled",true))
    }
}
