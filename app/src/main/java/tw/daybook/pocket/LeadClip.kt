package tw.daybook.pocket

import kotlinx.coroutines.*

/** One optional clip for the first complete clause copied by the model. Its PCM stays
 * private until the full line is accepted and the normal source checks have run. */
internal class LeadClip {
    private var source:RecallTurn?=null
    private var phrase:String?=null
    private var task:Job?=null
    @Volatile private var approved=false
    @Volatile private var samples:ShortArray?=null

    fun start(scope:CoroutineScope,turn:RecallTurn,render:suspend (String)->ShortArray){
        if(task!=null)return
        val part=SpokenParts.forTurn(turn).first().text
        source=turn
        phrase=part
        task=scope.launch(Dispatchers.IO){samples=render(part)}
    }
    fun approve(turn:RecallTurn){
        val expected=source ?: return
        if(turn.answers.size!=1)return
        approved=turn.answers==expected.answers && turn.query==expected.query &&
            turn.question==expected.question && turn.fromModel && !turn.direct && turn.trail==null
    }
    suspend fun take(text:String):ShortArray?{
        if(!approved || text!=phrase)return null
        task?.join()
        currentCoroutineContext().ensureActive()
        return samples.also {samples=null}
    }
    suspend fun close()=withContext(NonCancellable){
        task?.cancelAndJoin()
        samples?.fill(0)
        samples=null
        approved=false
        source=null
        phrase=null
        task=null
    }
}
