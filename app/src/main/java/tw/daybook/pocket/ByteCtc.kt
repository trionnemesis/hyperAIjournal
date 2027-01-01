package tw.daybook.pocket

import java.nio.FloatBuffer

/** Decode the fixed 1000-class Icefall byte-BPE alphabet, after CTC repeat merging. */
internal class ByteCtc(tokens:ByteArray) {
    class Incomplete:IllegalArgumentException()
    companion object {
        const val SHA="6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd"
        const val DIM=1000
    }
    private val pieces:List<ByteArray>
    init{
        require(EncoderAssets.sha(tokens)==SHA)
        // Icefall printable byte alphabet, represented here as Unicode ranges.
        val mapping=(listOf(256..287,32..126,288..305,308..318,321..328,330..382,384..422))
            .flatMap {it.toList()}.withIndex().associate {it.value.toChar() to it.index.toByte()}
        require(mapping.size==256)
        pieces=tokens.decodeToString(throwOnInvalidSequence=true).trimEnd().lines().mapIndexed{i,line->
            require(line.substringAfterLast(' ').toInt()==i)
            val s=line.substringBeforeLast(' ').removePrefix("▁")
            if(i<3)byteArrayOf() else ByteArray(s.length){mapping.getValue(s[it])}
        }
        require(pieces.size==DIM)
    }
    /** Last resort after both original alignments fail UTF-8 validation.
     * Consider a single non-blank alternative with real acoustic support. Never drop a token. */
    fun recover(scores:FloatBuffer,frames:Int):String=
        alternatives(scores,frames,3.5f,1).firstOrNull() ?: throw Incomplete()

    /** Close runners-up only. No extra inference, substitutions or retention of logits. */
    fun nearby(scores:FloatBuffer,frames:Int):List<String> = alternatives(scores,frames,1f,8)
    private fun alternatives(scores:FloatBuffer,frames:Int,margin:Float,limit:Int):List<String>{
        val words=linkedSetOf<String>()
        require(frames in 1..700 && scores.remaining()>=frames*DIM)
        val ids=IntArray(frames)
        data class Option(val index:Int,val id:Int,val gap:Float)
        val choices=ArrayList<Option>()
        for(t in ids.indices){
            val base=scores.position()+t*DIM
            var best=Float.NEGATIVE_INFINITY
            for(i in 0 until DIM){
                val v=scores[base+i]
                require(v.isFinite())
                if(v>best){best=v;ids[t]=i}
            }
            if(ids[t]<3)continue
            for(i in 3 until DIM){
                val gap=best-scores[base+i]
                if(i!=ids[t] && gap<=margin){
                    if(choices.size>=256)return emptyList()
                    choices.add(Option(t,i,gap))
                }
            }
        }
        val data=ByteArray(4096)
        try{
            for(option in choices.sortedBy {it.gap}.take(48)){
                val i=option.index
                if(ids.getOrNull(i-1)==ids[i] || ids.getOrNull(i+1)==ids[i] ||
                    ids.getOrNull(i-1)==option.id || ids.getOrNull(i+1)==option.id)continue
                var at=0
                var last=0
                for(k in ids.indices){
                    val id=if(i==k)option.id else ids[k]
                    if(id!=0 && last!=id){
                        require(id>=3)
                        val piece=pieces[id]
                        require(at+piece.size<=data.size)
                        piece.copyInto(data,at)
                        at+=piece.size
                    }
                    last=id
                }
                val line=data.decodeToString(0,at)
                if('\uFFFD' !in line && line.isNotBlank() && line.all{it.isLetterOrDigit() || it==' '}){
                    words.add(line)
                    if(words.size==limit)break
                }
            }
            return words.toList()
        }finally{ids.fill(0);data.fill(0)}
    }
    fun decode(scores:FloatBuffer,frames:Int):String{
        require(frames in 1..700 && scores.remaining()>=frames*DIM)
        val bytes=ByteArray(4096)
        var count=0
        var last=0
        try{
            repeat(frames){
                var top=Float.NEGATIVE_INFINITY
                var id=0
                for(i in 0 until DIM){
                    val value=scores.get()
                    require(value.isFinite())
                    if(value>top){top=value;id=i}
                }
                if(id!=0 && id!=last){
                    require(id>=3)
                    val piece=pieces[id]
                    require(count+piece.size<=bytes.size)
                    piece.copyInto(bytes,count)
                    count+=piece.size
                }
                last=id
            }
            val result=bytes.decodeToString(0,count)
            require(result.isNotBlank())
            if('\uFFFD' in result)throw Incomplete()
            return result
        }finally{bytes.fill(0)}
    }
}
