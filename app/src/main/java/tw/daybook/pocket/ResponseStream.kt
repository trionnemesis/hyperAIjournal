package tw.daybook.pocket

import android.os.SystemClock.elapsedRealtime

/** One turn only. No diary text or model output is retained here. Times are offsets from send. */
internal class StreamClock(val start:Long=elapsedRealtime()) {
    fun elapsed()=elapsedRealtime()-start
    @Volatile var searchMs=0L
    @Volatile var embeddings=0
    @Volatile var hybrid=false
    @Volatile var hashMs=0L
    @Volatile var loadMs=0L
    @Volatile var firstTokenMs=-1L
    @Volatile var chunks=0
    @Volatile var firstRowChunk=0
    @Volatile var firstRowMs=-1L
    @Volatile var firstVisibleMs=-1L
    @Volatile var modelDoneMs=-1L
    @Volatile var textDoneMs=-1L
    @Volatile var leadMs=-1L
    @Volatile var usedLead=false
    @Volatile var firstSynthesisMs=-1L
    @Volatile var firstReadyMs=-1L
    @Volatile var queuedMs=-1L
    @Volatile var headMs=-1L
    @Volatile var onsetMs=-1L
    @Volatile var onsetFrame=-1
    @Volatile var segments=0
    @Volatile var frames=0
    @Volatile var played=0
    @Volatile var underruns=0
    @Volatile var starvation=0
    @Volatile var finalWriteMs=-1L
    @Volatile var finishedMs=-1L
}

internal class ResponseStream(val clock:StreamClock,
    val prepare:(suspend (RecallTurn)->Unit)?=null,private val deliver:suspend (RecallTurn)->Unit) {
    suspend fun publish(turn:RecallTurn){
        if(clock.firstRowMs<0){
            clock.firstRowMs=clock.elapsed()
            clock.firstRowChunk=clock.chunks
        }
        deliver(turn)
    }
}
