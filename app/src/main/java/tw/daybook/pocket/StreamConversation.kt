package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*

/** Shared by the private page and the isolated test surface. The caller controls authorization,
 * date, folder, lifecycle and the one-turn playback confirmation. No write or network tools. */
internal class StreamConversation(private val recall:PhoneRecall,private val speech:PhoneVoice) {
    suspend fun prepare()=coroutineScope {
        launch(Dispatchers.IO){recall.preheat()}
        launch(Dispatchers.IO){speech.prepare()}
        Unit
    }

    suspend fun run(
        question:String,day:LocalDate,history:List<RecallTurn>,spoken:Boolean,graph:Boolean,
        aloud:Boolean,time:StreamClock,snapshot:suspend ()->MemoryShelf,
        foreground:suspend ()->Unit,
        show:suspend (RecallTurn)->Unit={},stage:(String)->Unit={},
        muted:Boolean=false,probe:((SpokenPart,ShortArray)->Unit)?=null
    ):RecallTurn=withContext(Dispatchers.IO){
        withTimeout(180000){
            suspend fun current():MemoryShelf {
                ensureActive()
                foreground()
                val shelf=snapshot()
                if(history.any {!it.matches(shelf)})throw Vault.Changed()
                ensureActive()
                return shelf
            }
            suspend fun verify(turn:RecallTurn){
                if(!turn.matches(current()))throw Vault.Changed()
                foreground()
                ensureActive()
            }
            val first=LeadClip()
            suspend fun render(text:String):ShortArray{
                if(time.firstSynthesisMs<0)time.firstSynthesisMs=time.elapsed()
                return VoiceOnset.tighten(speech.render(text)).also {
                    if(time.firstReadyMs<0)time.firstReadyMs=time.elapsed()
                }
            }
            val parent=this
            val prepare:(suspend (RecallTurn)->Unit)?=if(!aloud)null else {turn->
                verify(turn)
                time.leadMs=time.elapsed()
                first.start(parent,turn,::render)
            }
            suspend fun display(turn:RecallTurn){
                show(turn)
                first.approve(turn)
                if(time.firstVisibleMs<0)time.firstVisibleMs=time.elapsed()
            }
            val shelf=current()
            suspend fun ask(emit:suspend (RecallTurn)->Unit):RecallTurn{
                val feed=ResponseStream(time,prepare,emit)
                return recall.ask(shelf,question,day,history.lastOrNull(),graph,spoken,feed,stage)
                    .also {time.textDoneMs=time.elapsed()}
                    .let {it.copy(limited=it.limited || shelf.limited || shelf.skipped>0)}
            }
            val answer=try{
                if(!aloud)ask{verify(it);display(it)}
                else SpeechPipe.run(::ask,::verify,::display,{text->
                    val prepared=first.take(text)
                    if(prepared!=null)time.usedLead=true
                    prepared ?: render(text)
                }){read->
                    speech.playParts(read,time,muted,{stage("正在分段朗讀，可隨時停止。")},probe)
                }
            }finally{
                if(!isActive){recall.cancel();if(aloud)speech.interrupt()}
                first.close()
            }
            if(answer.answers.isNotEmpty())verify(answer)
            time.finishedMs=time.elapsed()
            answer
        }
    }
}
