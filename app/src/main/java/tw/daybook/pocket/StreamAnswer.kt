package tw.daybook.pocket

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Once an independently grounded line has been published, no retry may change its meaning. */
internal class InvalidStream : Exception()

internal class StreamRows(
    private val query:RecallQuery,
    private val candidates:List<RecallHit>,
    private val prepare:(suspend (Citation)->Unit)?=null,
    private val publish:suspend (List<Citation>)->Unit
) {
    private val raw=StringBuilder()
    private var start=0
    private val approved=mutableListOf<Citation>()
    private var rejected=false
    private var prepared=false

    suspend fun accept(chunk:String){
        currentCoroutineContext().ensureActive()
        if(raw.length+chunk.length>4096)throw InvalidStream()
        val from=raw.length
        raw.append(chunk)
        for(i in from until raw.length)if(raw[i]=='\n'){
            record(raw.substring(start,i))
            start=i+1
        }
        if(prepare!=null && !prepared && !rejected && start==0 && raw.length in 10..165){
            val source=SpokenParts.lead(raw.toString(),query,candidates) ?: return
            prepared=true
            prepare.invoke(source)
        }
    }
    private suspend fun record(line:String){
        if(line.isBlank() || rejected)return
        val item=RecallAgent.read(line,candidates).singleOrNull()
        if(item==null || !query.permits(item.hit) || approved.size==3 ||
            approved.any {it.hit.note.id==item.hit.note.id}){
            rejected=true
            if(approved.isNotEmpty())throw InvalidStream()
            return
        }
        approved.add(item)
        publish(approved.toList())
    }
    suspend fun finish(full:String):List<Citation>{
        if(raw.toString().trim()!=full.trim())throw InvalidStream()
        record(raw.substring(start))
        if(rejected)return emptyList()
        if(approved.sortedBy {it.hit.note.file}!=RecallAgent.read(full,candidates))throw InvalidStream()
        return approved.toList()
    }
}

internal data class SpokenPart(val index:Int,val text:String)

/** Read actual evidence first. A plan, unlike a diary entry, must be identified as such up front. */
internal object SpokenParts {
    private fun split(body:String,hasPrefix:Boolean):Int =
        if(body.length<=14 || hasPrefix ||
            listOf("但是","並未","改成","改在","更正","取消","並沒有","其實","不過").any(body::contains))
            -1 else body.indexOfFirstPunctuation()

    /** The preparation hint has no display or playback authority. Only match a
     * unique natural clause, with a literal source number and exact punctuation. */
    fun lead(raw:String,query:RecallQuery,candidates:List<RecallHit>):Citation? {
        val s=raw.trimStart()
        if(s.length<10 || s[0] !in '1'..'5' || s[1]!='|')return null
        val h=candidates.getOrNull(s[0].digitToInt()-1) ?: return null
        if(h.plan || !query.permits(h) || h.passage.length>150 ||
            !h.passage.startsWith(s.substring(2)))return null
        val edge=split(h.passage,false)
        if(edge<0 || s.length<edge+3)return null
        val first=h.passage.take(edge+1)
        if(candidates.count{it.passage.startsWith(first)}!=1)return null
        return Citation(h,h.passage)
    }

    fun forTurn(turn:RecallTurn):List<SpokenPart> = buildList {
        require(turn.answers.size<=3 && turn.query.error==null)
        require(turn.answers.distinctBy{it.hit.note.id}.size==turn.answers.size)
        turn.trail?.let {require(it.grounded() && it.citations()==turn.answers)}
        for((index,c) in turn.answers.withIndex()){
            val h=c.hit
            require(c.quote==h.passage && turn.query.permits(h) && c.quote.length<=150)
            val prefix=when{
                turn.trail!=null && index==0->"兩天都提到${turn.trail.via}。"
                h.plan->"當時的計畫是，"
                else->""
            }
            val body=c.quote.trim().let{if(it.last() in "。！？!?")it else it+"。"}
            // Keep short sentences intact. Long passages may start at a natural clause boundary.
            val edge=split(body,prefix.isNotEmpty())
            if(edge<0)add(SpokenPart(index,prefix+body))
            else{
                add(SpokenPart(index,prefix+body.take(edge+1)))
                add(SpokenPart(index,body.drop(edge+1)))
            }
            add(SpokenPart(index,"記於${h.note.day}。"))
        }
    }
    private fun String.indexOfFirstPunctuation():Int =
        (7 until minOf(25,length-3)).firstOrNull {this[it] in "，。！？；,!?;" &&
            take(it).count(Char::isLetterOrDigit)>=5 && drop(it+1).any(Char::isLetterOrDigit)} ?: -1
}

/** End frame of two adjacent 10 ms windows above a conservative PCM16 voice floor. */
internal object VoiceOnset {
    /** Melo adds a quiet margin per invocation. Only trim quiet edges, never a central
     * pause. Keep >=110 ms at either end plus strong transients. Ownership transfers. */
    fun tighten(samples:ShortArray):ShortArray {
        val hop=441
        val reserve=11*hop
        val cap=22*hop
        if(samples.size<2*reserve+hop || frame(samples)<0)return samples
        fun quiet(start:Int):Boolean {
            var power=0L
            for(i in start until start+hop){
                val x=samples[i].toInt()
                if(x>900 || x< -900)return false
                power+=x*x
            }
            return power<hop*100L*100
        }
        var left=0
        var right=samples.size
        while(left<reserve+cap && left+hop<=right && quiet(left))left+=hop
        while(samples.size-right<reserve+cap && right-hop>=left && quiet(right-hop))right-=hop
        left=maxOf(0,left-reserve)
        right=minOf(samples.size,right+reserve)
        if(left==0 && right==samples.size)return samples
        val sliced=samples.copyOfRange(left,right)
        samples.fill(0)
        val fade=220
        for(i in 0 until fade){
            if(left>0)sliced[i]=(sliced[i]*i/fade).toShort()
            if(right<samples.size){
                val k=sliced.lastIndex-i
                sliced[k]=(sliced[k]*i/fade).toShort()
            }
        }
        return sliced
    }
    fun frame(samples:ShortArray):Int {
        val window=441
        var count=0
        for(end in window..samples.size step window){
            var energy=0L
            for(i in end-window until end)energy+=samples[i].toLong()*samples[i]
            count=if(energy>=window*150L*150)count+1 else 0
            if(count==2)return end
        }
        return -1
    }
}
