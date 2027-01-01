package tw.daybook.pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal data class SpeechUnits(val phones:LongArray,val tones:LongArray)

/** Hash-checked, fixed DBV1 file. Binary search avoids allocating 195,828 dictionary objects. */
internal class MeloLexicon(private val data:ByteArray) {
    companion object {
        const val HASH="1a2847bc644ecb175dff608df3e42984cd8cd2d5cb70ee5e1f7bfe4186fe7f61"
        const val COUNT=195828
        private val punct=mapOf('!' to 103,'?' to 104,'…' to 105,',' to 106,'.' to 107,';' to 106,':' to 106)
    }
    private val table=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    init {
        require(data.size==4753673 && EncoderAssets.sha(data)==HASH)
        require(String(data,0,4,Charsets.US_ASCII)=="DBV1" && table.getInt(4)==COUNT && offset(COUNT)==data.size)
    }
    private fun offset(i:Int)=table.getInt(8+4*i)
    private fun byte(i:Int)=data[i].toInt() and 255
    private fun lookup(word:String):Int {
        val key=word.toByteArray()
        var left=0
        var right=COUNT-1
        while(left<=right){
            val mid=(left+right) ushr 1
            val start=offset(mid)
            val n=byte(start)
            var order=key.size-n
            for(i in 0 until minOf(n,key.size)){
                val delta=(key[i].toInt() and 255)-byte(start+1+i)
                if(delta!=0){order=delta;break}
            }
            when {
                order<0->right=mid-1
                order>0->left=mid+1
                else->return mid
            }
        }
        return -1
    }
    /** The two phone IDs of a Mandarin syllable, without its tone. Zero means unknown. */
    fun syllable(c:Char):Int {
        if(c !in '\u3400'..'\u9fff')return 0
        val i=lookup(c.toString())
        if(i<0)return 0
        val pos=offset(i)
        val start=pos+1+byte(pos)
        if(offset(i+1)-start!=4)return 0
        return (byte(start) shl 8)+byte(start+2)+1
    }
    fun chunks(raw:String):List<SpeechUnits>{
        require(raw.length in 1..320)
        val s=SpeechText.normalize(raw).lowercase(Locale.ROOT)
        val output=mutableListOf<SpeechUnits>()
        val phones=ArrayList<Long>()
        val tones=ArrayList<Long>()
        var words=0
        fun push(phone:Int,tone:Int){phones.add(phone.toLong());tones.add(tone.toLong())}
        fun flush(){
            if(words==0){phones.clear();tones.clear();return}
            if(phones.last()<103)push(107,0)
            // Sentence-boundary "_" tokens on both ends, then intersperse the blank ID.
            val size=(phones.size+2)*2+1
            require(size<=149 && output.size<10)
            val x=LongArray(size)
            val t=LongArray(size)
            for(i in phones.indices){x[i*2+3]=phones[i];t[i*2+3]=tones[i]}
            output.add(SpeechUnits(x,t))
            phones.clear()
            tones.clear()
            words=0
        }
        var pos=0
        while(pos<s.length){
            val c=s[pos]
            val symbol=punct[c]
            if(symbol!=null){
                if(words>0 && phones.last()<103)push(symbol,0)
                if(phones.size>=44 && c!=',')flush()
                pos++
                continue
            }
            if(c !in 'a'..'z' && c !in '\u3400'..'\u9fff'){
                // Never pronounce an invented name or replace an unrecognized word with a guess.
                require(!Character.isLetterOrDigit(s.codePointAt(pos)))
                pos+=Character.charCount(s.codePointAt(pos))
                continue
            }
            val latin=c in 'a'..'z'
            var end=pos+1
            val max=if(latin)23 else 10
            while(end<s.length && end-pos<max &&
                (if(latin)s[end] in 'a'..'z' else s[end] in '\u3400'..'\u9fff'))end++
            var index=-1
            while(end>pos){
                val word=s.substring(pos,end)
                index=lookup(when(word){"嗯"->"恩"; "呣"->"母"; else->word})
                if(index>=0)break
                end=if(latin && end>pos+1)pos+1 else end-1
            }
            require(index>=0)
            val offset=offset(index)
            var at=offset+1+byte(offset)
            val until=offset(index+1)
            if(phones.size+(until-at)/2>70)flush()
            while(at<until){
                push(byte(at),byte(at+1))
                at+=2
            }
            words++
            pos=end
        }
        flush()
        require(output.isNotEmpty())
        return output
    }
}
