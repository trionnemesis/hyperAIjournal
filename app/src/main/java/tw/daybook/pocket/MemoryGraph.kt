package tw.daybook.pocket

import java.text.BreakIterator
import java.util.Locale

internal data class GraphTopic(val word:String, val notes:List<MemoryNote>, val marked:Boolean) {
    val days=notes.map {it.day}.distinct().size
}
internal data class GraphTrail(val via:String,val first:MemoryNote,val second:MemoryNote,
    val left:String,val right:String,val semantic:Boolean=false) {
    fun grounded()=first.id!=second.id && first.day!=second.day &&
        left.isNotBlank() && right.isNotBlank() && left in first.summary && right in second.summary &&
        via.length in 2..24 && via in left && via in right
    fun citations():List<Citation> {
        require(grounded())
        return listOf(first to left,second to right).map {(n,text)->
            Citation(RecallHit(n,text,false,null,false,true,0f),text)
        }
    }
}

/** A page-local, bipartite graph of validated notes and their literal topic mentions.
 * IDs can only come from the shelf. A wiki-link in a note is text, never a file path. */
internal class MemoryGraph(notes:List<MemoryNote>, private val checkActive:()->Unit={}) {
    companion object {
        private const val CAP=48000
        private val markers=Regex("""\[\[([\p{L}\p{Nd}_-]{2,24})(?:\|[^\]\n]{1,40})?]]|(?<![\p{L}\p{Nd}_])(?:#|@)([\p{L}\p{Nd}_-]{2,24})(?![\p{L}\p{Nd}_-])""")
        private val latin=Regex("""(?<![A-Za-z0-9_])[A-Za-z][A-Za-z0-9_-]{1,23}(?![A-Za-z0-9_-])""")
        private val skip=setOf("上午","中午","傍晚","這次","上週","本週","這週","下週","那天","去年","今年",
            "完成","進行","安排","記錄","紀錄","出門","活動","寫下","這樣","分享","這些","可以","沒有","很多","因為",
            "發現","最後","時間","不錯","感覺","開始","編號","開心","比較","需要","真的","今天","昨天","明天","下午",
            "有點","一樣","這個","工作","晚上","早上","最近","相關","自己","好像","其他","事情","每次","知道","繼續",
            "http","https","www","com","the","and")
        private val chinese=Regex("""[\u3400-\u9fff]{2,8}""")
        private val separators="，。！？、 …？,.!?\n"
        private fun excerpt(n:MemoryNote,via:String,anchor:String?,passage:String?):String? {
            val text=n.summary
            val at=text.indexOf(via)
            if(at<0)return null
            if(passage!=null) return passage.takeIf {via in it && it in text && it.length<=150}
            val ai=if(anchor==null)at else text.indexOf(anchor,ignoreCase=true)
            if(ai<0)return null
            val lo=minOf(at,ai)
            val end=maxOf(at+via.length,ai+(anchor?.length ?: 0))
            if(end-lo>148)return null
            var start=(lo-50).coerceAtLeast(end-150).coerceAtLeast(0)
            if(start>0 && text[start].isLowSurrogate()) start++
            var last=minOf(text.length,start+150)
            if(text[last-1].isHighSurrogate())last--
            return text.substring(start,last).trim()
        }
        private fun helpful(word:String)=word.length in 2..24 && word.lowercase(Locale.ROOT) !in skip &&
            word.none { it in separators } && word.any(Char::isLetter)
    }
    private val docs=notes.distinctBy {it.id}.sortedByDescending {it.file}
    private val index=linkedMapOf<String,MutableList<MemoryNote>>()
    private val explicit=hashSetOf<String>()
    private val segmented=hashSetOf<String>()
    var limited=false
        private set
    init {
        val cutter=BreakIterator.getWordInstance(Locale.TAIWAN)
        for(n in docs){
            checkActive()
            val s=n.summary
            val words=linkedSetOf<String>()
            for(m in markers.findAll(s).take(12)){
                val k=m.groupValues[1].ifEmpty{m.groupValues[2]}
                if(helpful(k)){words.add(k);explicit.add(k)}
            }
            for(m in latin.findAll(s).take(10)){
                if(helpful(m.value)){words.add(m.value);segmented.add(m.value)}
            }
            cutter.setText(s)
            var begin=cutter.first()
            var end=cutter.next()
            while(end!=BreakIterator.DONE && words.size<32){
                if(end-begin in 2..8){
                    val word=s.substring(begin,end)
                    if(chinese.matches(word) && helpful(word) && word.none { it in "了在和跟有我的是也去從到著把" }){
                        words.add(word)
                        segmented.add(word)
                    }
                }
                begin=end
                end=cutter.next()
            }
            // Bigrams also cover Chinese names not recognized by the platform segmenter.
            for(k in NoteSearch.anchors(s.take(360))){
                if(words.size>=48)break
                if(chinese.matches(k) && k in s && helpful(k))words.add(k)
            }
            for(key in words){
                if(index.size>=CAP && key !in index){limited=true;continue}
                index.getOrPut(key){mutableListOf()}.add(n)
            }
        }
    }

    private val edges by lazy {
        index.asSequence().filter {(key,notes)->
            notes.size>=2 && (key in explicit || docs.size<12 || notes.size*4<docs.size*3) &&
                notes.any { it.day!=notes.first().day }
        }.map {(word,anchors)->GraphTopic(word,anchors,word in explicit)}
            .sortedWith(compareByDescending<GraphTopic>{it.marked}.thenByDescending {it.word in segmented}
                .thenByDescending {it.days}.thenByDescending {it.word.length}.thenBy {it.word}).toList()
    }
    fun topics(limit:Int=6):List<GraphTopic> {
        val selected=mutableListOf<GraphTopic>()
        for(item in edges){
            if(selected.none {it.word.contains(item.word) && it.notes==item.notes})selected.add(item)
            if(selected.size>=limit.coerceIn(1,20))break
        }
        return selected
    }

    fun exact(topic:String)=docs.filter {it.summary.contains(topic,true)}
    fun trails(left:String,right:String?,semantic:List<RecallHit> = emptyList()):List<GraphTrail> {
        require(left.isNotBlank())
        val seed=if(semantic.isEmpty())exact(left).map {it.id}.toSet() else semantic.map {it.note.id}.toSet()
        if(seed.isEmpty())return emptyList()
        val target=right?.let { t->exact(t).map {it.id}.toSet() }
        if(target!=null && target.isEmpty())return emptyList()
        val results=mutableListOf<GraphTrail>()
        val candidates=if(right==null)edges.sortedByDescending {it.word.equals(left,true)} else edges
        var work=0
        for(edge in candidates){
            checkActive()
            if(right!=null && (left.contains(edge.word,true) || right.contains(edge.word,true)))continue
            val sources=edge.notes.asSequence().filter {it.id in seed}.take(16)
            val destinations=edge.notes.asReversed().filter { target==null || it.id in target }.take(24)
            for(a in sources) {
                val semanticHit=semantic.firstOrNull {it.note.id==a.id}
                val qa=excerpt(a,edge.word,left,semanticHit?.passage) ?: continue
                for(b in destinations) {
                    if(++work>2048){limited=true;return results}
                    if(a.day==b.day || a.id==b.id)continue
                    val qb=excerpt(b,edge.word,right,null) ?: continue
                    val path=GraphTrail(edge.word,a,b,qa,qb,semanticHit!=null)
                    if(!path.grounded() || results.any {it.via==path.via ||
                        (it.first.id==b.id && it.second.id==a.id) || (it.first.id==a.id && it.second.id==b.id)})continue
                    results.add(path)
                    if(results.size==3)return results
                    break
                }
                if(results.any {it.via==edge.word})break
            }
        }
        return results
    }
}
