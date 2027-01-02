package tw.daybook.pocket

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A spelling the phone heard and the one the user may have meant. No audio, no probability. */
internal data class SoundPair(val heard:String,val meant:String) {
    override fun toString()="SoundPair"
}

/** Pronunciations come from the packaged lexicon. One instance per page or call, no persistence. */
internal class Sounds(private val lex:MeloLexicon) {
    companion object {
        /** Words that change a date, a count, a person or a decision are never treated as a mishearing. */
        private val fixed=("不沒無否未非別勿禁止只再改撤零〇一二兩三四五六七八九十百千萬有去在誰他她它的和跟了"+
            "我你您們得地是也把又要會到想能很讓先這那就但從著與為嗎呢啊吧什麼哪幾多少最都").toSet()
        /** These count time only beside a number or another calendar word. 時光 can be a name. */
        private const val calendar="年月日週周天星期禮拜昨今後前早晚時點分秒"
        private const val dated="零〇一二兩三四五六七八九十百千萬幾上下這那本每半整"+calendar
        /** Grammar around a word, never part of it. A time word such as 星 may still sit inside a name. */
        private const val glue="是我你您們的得地是也把又要會到想能很讓那就但從著與為嗎呢啊吧了在和跟去有都最不沒"
        // Packaged symbols are derived from sample syllables, never typed in as raw identifiers.
        private val retroflex=listOf("張髒","昌倉","商桑")
        private val finals=listOf("知資","金京","陳成")
        private const val PAIRS=80_000
        private const val SOURCE_CHARS=180_000
        fun load(app:Context)=Sounds(MeloLexicon(app.assets.open("melo/lexicon.bin").use {it.readBytes()}))
        fun plain(text:String)=LiveIntent.normalize(text)
    }
    private val cache=HashMap<Char,Int>()
    private fun code(c:Char)=if(c !in '\u3400'..'\u9fff')0 else cache.getOrPut(c){lex.syllable(c)}
    private fun initial(c:Char)=(code(c)-1) shr 8
    private fun final(c:Char)=(code(c)-1) and 255
    private val starts=retroflex.associate {initial(it[0]) to initial(it[1])}
    private val ends=finals.associate {final(it[0]) to final(it[1])}
    private fun same(a:Char,b:Char)=code(a)>0 && code(a)==code(b)
    /** Common Taiwanese mergers. Used only when the user has already typed the intended word. */
    private fun near(a:Char,b:Char)=code(a)>0 && code(b)>0 &&
        (starts[initial(a)] ?: initial(a))==(starts[initial(b)] ?: initial(b)) &&
        (ends[final(a)] ?: final(a))==(ends[final(b)] ?: final(b))
    private fun open(text:String,i:Int):Boolean {
        val c=text[i]
        if(code(c)==0 || c in fixed)return false
        return c !in calendar || text.getOrNull(i-1)?.let {it in dated}!=true && text.getOrNull(i+1)?.let {it in dated}!=true
    }
    private fun beside(c:Char)=code(c)>0 && c !in glue

    /**
     * Learn from an edit only when it replaces one short word with another of the same sound.
     * Insertions, rewrites, dates, numbers and negation return null.
     */
    fun lesson(heard:String,meant:String,sources:List<String> = emptyList()):SoundPair? {
        val a=plain(heard)
        val b=plain(meant)
        if(a.length!=b.length || a.length !in 2..160 || a==b ||
            LiveIntent.protectedText(heard,a) || LiveIntent.protectedText(meant,b))return null
        val changed=a.indices.filter {a[it]!=b[it]}
        var from=changed.first()
        var to=changed.last()+1
        if(to-from>6 || changed.any {!open(a,it) || !open(b,it) || !near(a[it],b[it])})return null
        if(to-from==1){
            val left=from>0 && beside(b[from-1])
            val right=to<b.length && beside(b[to])
            val leftKnown=left && sources.any {b.substring(from-1,to) in it}
            val rightKnown=right && sources.any {b.substring(from,to+1) in it}
            when{
                leftKnown || left && !rightKnown->from--
                right->to++
                else->return null
            }
        }
        val pair=SoundPair(a.substring(from,to),b.substring(from,to))
        return pair.takeIf {tw.daybook.memory.LearnedTerm.valid(it.heard) && tw.daybook.memory.LearnedTerm.valid(it.meant)}
    }

    /**
     * Propose one word after an empty read. Exact syllables only. The longest shared run wins,
     * a tie says nothing. The caller checks that the proposal would find an eligible source.
     */
    suspend fun suggest(question:String,sources:List<String>,accept:suspend (SoundPair)->Boolean):SoundPair? {
        val q=plain(question)
        if(q.length !in 2..160)return null
        val at=q.indices.filter {code(q[it])>0}.groupBy {code(q[it])}
        val found=mutableMapOf<SoundPair,Int>()
        var chars=0
        var pairs=0
        val job=currentCoroutineContext()
        for(source in sources){
            job.ensureActive()
            chars+=source.length
            if(chars>SOURCE_CHARS)break
            for(j in source.indices)for(i in at[code(source[j])].orEmpty()){
                if(i>0 && j>0 && same(q[i-1],source[j-1]))continue
                if(++pairs>PAIRS)return null
                var n=1
                while(i+n<q.length && j+n<source.length && same(q[i+n],source[j+n]))n++
                if(n<2)continue
                val changed=(0 until n).filter {q[i+it]!=source[j+it]}
                if(changed.isEmpty() || changed.any {!open(q,i+it) || !open(source,j+it)})continue
                var from=changed.first()
                var to=changed.last()+1
                if(to-from==1)when{
                    from>0 && beside(q[i+from-1])->from--
                    to<n && beside(q[i+to])->to++
                    else->continue
                }
                if(to-from>6)continue
                val pair=SoundPair(q.substring(i+from,i+to),source.substring(j+from,j+to))
                found[pair]=maxOf(found[pair] ?: 0,n)
            }
        }
        val usable=found.filterKeys { p->
            tw.daybook.memory.LearnedTerm.valid(p.heard) && tw.daybook.memory.LearnedTerm.valid(p.meant) &&
                sources.none {p.heard in it} && !LiveIntent.protectedText(p.meant)
        }
        for(size in usable.values.distinct().sortedDescending()){
            val good=usable.filterValues {it==size}.keys.take(8).filter {job.ensureActive();accept(it)}
            if(good.isNotEmpty())return good.singleOrNull()
        }
        return null
    }
}
