package tw.daybook.pocket

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToInt

internal object SpeechText {
    private const val DIGITS="零一二三四五六七八九"
    private val iso=Regex("""(?<!\d)(\d{4})-(\d\d)-(\d\d)(?!\d)""")
    private val numbers=Regex("""\d+(?:\.\d+)?""")
    private fun digits(s:String)=s.map {DIGITS[it-'0']}.joinToString("")
    fun number(s:String):String {
        require(s.isNotEmpty() && s.all {it in '0'..'9'})
        if(s.length>4 || s.first()=='0')return digits(s)
        var zero=false
        return buildString {
            for(i in s.indices){
                val pos=s.lastIndex-i
                val value=s[i]-'0'
                if(value==0){zero=true;continue}
                if(zero)append('零')
                zero=false
                if(!(pos==1 && value==1 && i==0))append(DIGITS[value])
                if(pos!=0) append("十百千"[pos-1])
            }
        }
    }
    /** Normalize dates on a speech-only copy. Do not mutate user text, dates or search keys. */
    fun normalize(text:String):String {
        val clean=Normalizer.normalize(text,Normalizer.Form.NFKC)
            .replace('。','.').replace('、',',').replace('；',',').replace('：',',')
        val dates=iso.replace(clean) {m->
            digits(m.groupValues[1])+"年"+number(m.groupValues[2].toInt().toString())+"月"+
                number(m.groupValues[3].toInt().toString())+"日"
        }
        return numbers.replace(dates){r->
            val v=r.value
            if('.' in v)number(v.substringBefore('.'))+"點"+digits(v.substringAfter('.')) else number(v)
        }
    }
    fun question(raw:String):String {
        val q=Dictation.append("",raw.replace(Regex("[\\r\\n\\t]+")," ")).trim()
        require(q.length<=160)
        return q
    }
    fun reply(turn:RecallTurn):String {
        if(turn.answers.isEmpty())return "沒有足夠的日記線索，請看畫面上的提示。"
        val lines=StringBuilder()
        val path=turn.trail
        if(path!=null){
            require(path.grounded() && path.citations()==turn.answers)
            lines.append("兩天都提到${path.via}。")
        }
        for((index,citation) in turn.answers.withIndex()){
            val h=citation.hit
            require(citation.quote==h.passage && turn.query.permits(h))
            val label=if(h.plan)"寫下的下一步" else "的日記"
            val line="${h.note.day}$label，${citation.quote.trimEnd('。','！','？')}。"
            if(index>0 && lines.length+line.length>142){
                lines.append("其他引文請看畫面。")
                break
            }
            lines.append(line)
        }
        return lines.toString()
    }

    fun pcm(data:FloatArray):ShortArray {
        require(data.size in 1..(44100*25))
        var peak=0f
        for(x in data){require(x.isFinite());peak=maxOf(peak,abs(x))}
        require(peak>.0001f)
        val gain=minOf(30000f/peak,65000f)
        return ShortArray(data.size){i-> (data[i]*gain).roundToInt().coerceIn(-32767,32767).toShort()}
    }
}
