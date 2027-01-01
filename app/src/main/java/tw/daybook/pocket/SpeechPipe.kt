package tw.daybook.pocket

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal class VoicedPart(val source:RecallTurn,val part:SpokenPart,val samples:ShortArray) {
    fun clear(){samples.fill(0)}
}

/** One ordered producer, one synthesizer, one audio consumer. No independent jobs outlive a turn. */
internal object SpeechPipe {
    suspend fun run(
        produce:suspend (suspend (RecallTurn)->Unit)->RecallTurn,
        verify:suspend (RecallTurn)->Unit,
        present:suspend (RecallTurn)->Unit,
        render:suspend (String)->ShortArray,
        promptedReplay:Boolean=false,
        play:suspend (suspend ()->VoicedPart?)->Unit
    ):RecallTurn=coroutineScope {
        // At most three verified lines, at most one synthesized part waiting for the speaker.
        val rows=Channel<RecallTurn>(3)
        val audio=Channel<VoicedPart>(1,onUndeliveredElement={it.clear()})
        val answer=async(Dispatchers.IO){
            var latest:RecallTurn?=null
            suspend fun advance(value:RecallTurn){
                ensureActive()
                val previous=latest
                val approved=previous?.answers.orEmpty()
                if(value.answers.take(approved.size)!=approved ||
                    (previous!=null && (previous.query!=value.query || previous.question!=value.question)))throw InvalidStream()
                if(value.answers.size==approved.size)return
                if(!promptedReplay && !value.direct && !value.fromModel && value.trail==null){
                    if(previous!=null)throw InvalidStream()
                    return
                }
                SpokenParts.forTurn(value)
                verify(value)
                ensureActive()
                present(value)
                rows.send(value)
                latest=value
            }
            try {
                val final=produce(::advance)
                advance(final)
                final
            }catch(t:Throwable){rows.close(t);throw t}
            finally{rows.close()}
        }
        val synth=launch(Dispatchers.IO){
            var sent=0
            try {
                for(source in rows){
                    for(part in SpokenParts.forTurn(source)){
                        if(part.index<sent)continue
                        ensureActive()
                        val pcm=render(part.text)
                        // send transfers exclusive ownership, including on cancellation via the undelivered hook.
                        audio.send(VoicedPart(source,part,pcm))
                    }
                    sent=source.answers.size
                }
            }catch(t:Throwable){audio.close(t);throw t}
            finally{audio.close()}
        }
        try{
            play {
                val item=audio.receiveCatching()
                item.exceptionOrNull()?.let {throw it}
                item.getOrNull()?.also { packet ->
                    try{
                        ensureActive()
                        verify(packet.source)
                        ensureActive()
                    }catch(t:Throwable){packet.clear();throw t}
                }
            }
            synth.join()
            answer.await()
        }finally{
            rows.cancel()
            audio.cancel()
            answer.cancel()
            synth.cancel()
        }
    }
}
