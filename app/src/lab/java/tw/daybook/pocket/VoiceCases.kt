package tw.daybook.pocket

import java.time.LocalDate
import android.content.Context
import org.json.JSONObject

/** Fixed synthetic memory. Never use Vault, intent strings or shared documents here. */
internal object VoiceCases {
    val day:LocalDate=LocalDate.of(2027,1,1)
    val prompts=listOf(VoiceProbe.samples.last(),"昨天看見兩隻白鷺鷥嗎？")
    suspend fun preflight(app:Context,report:(String,JSONObject)->Unit){
        val voice=PhoneVoice(app)
        val engine=PhoneRecall(app)
        try{
            for((id,prompt) in prompts.withIndex()){
                val turn=engine.ask(memory(id),VoiceEval.plain(prompt),day,null,spoken=true)
                check(correct(id,turn))
                var queued=false
                var ready=false
                voice.speak(turn,muted=true,onQueued={queued=true}){
                    check(correct(id,turn))
                    ready=true
                }
                check(ready && queued)
                report("fixture",JSONObject().put("case",id+1).put("citations",turn.answers.size)
                    .put("muted",true).put("microphone",false).put("queued",queued))
            }
            val entry=RecallFixtures.entry(99,day.minusDays(1))
            val bytes=entry.markdown(Draft("傍晚到光明書店買書。",""),false).toByteArray()
            val notes=MemoryShelf.read(listOf(entry.filename)){bytes}.notes
            val q="昨天去了光名書店"
            val plan=RecallAgent.plan(q,day,null)
            check(voice.suggest(q,plan,notes){}=="昨天去了光明書店")
            check(voice.suggest("昨天去了光名碼頭",plan,notes){}==null)
            report("suggestion",JSONObject().put("positive",true).put("rejected",true))
        }finally{engine.clear();voice.detach().forEach {it.close()}}
    }
    fun memory(id:Int):MemoryShelf{
        require(id in prompts.indices)
        if(id==0)return VoiceProfile.memory(day)
        val bird=RecallFixtures.entry(88,day.minusDays(1))
        val file=bird.markdown(Draft("黃昏在濕地看見兩隻白鷺鷥，停在水邊。",""),false).toByteArray()
        return MemoryShelf.read(listOf(bird.filename)){file}
    }
    fun correct(id:Int,turn:RecallTurn):Boolean{
        if(!turn.direct || turn.calls!=0 || !turn.matches(memory(id)))return false
        val quotes=turn.answers.map {it.quote}
        return when(id){
            0->turn.query.from==day.minusDays(11) && turn.query.through==day.minusDays(5) &&
                quotes==listOf("傍晚沿著河堤慢跑四公里，流汗後心情輕鬆多了。","我在河堤慢跑三公里，回到家比昨天早。")
            1->turn.query.from==day.minusDays(1) && turn.query.through==day.minusDays(1) &&
                quotes==listOf("黃昏在濕地看見兩隻白鷺鷥，停在水邊。")
            else->false
        }
    }
}
