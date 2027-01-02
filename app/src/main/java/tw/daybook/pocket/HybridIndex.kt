package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class IndexMode { RECENT, LITERAL, HYBRID, UNAVAILABLE }
internal enum class PassageScope { ALL, SUMMARY, PLAN }
internal data class RecallHit(
    val note:MemoryNote, val passage:String, val plan:Boolean, val similarity:Float?,
    val exact:Boolean, val lexical:Boolean, val rank:Float
) {
    val reason:String get()=when {
        exact -> "原句符合"
        lexical && similarity!=null -> "字詞與語意"
        lexical -> "相關字詞"
        similarity!=null -> "語意相近"
        else -> "日期符合"
    }
}
internal data class Retrieval(val hits:List<RecallHit>, val mode:IndexMode, val computed:Int=0,
    val limited:Boolean=false, val best:Float?=null)

/** Page scoped. No on-disk index. Invalidation on navigation also fences late, cancelled writes. */
internal class VectorMemo {
    private val entries=LinkedHashMap<String,FloatArray>()
    private var epoch=0L
    val size:Int @Synchronized get()=entries.size
    @Synchronized fun clear(){epoch++;entries.clear()}
    @Synchronized fun begin(keys:Set<String>):Long {
        entries.keys.retainAll(keys)
        return ++epoch
    }
    @Synchronized fun find(id:String,token:Long)=if(token==epoch) entries[id] else null
    @Synchronized fun put(id:String,token:Long,vector:FloatArray) {
        if(epoch==token && entries.size<HybridIndex.MAX_VECTORS) entries[id]=vector
    }
}

internal data class Passage(val note:MemoryNote,val body:String,val plan:Boolean) {
    val key by lazy { EncoderAssets.sha((note.file+"\u0000"+plan+"\u0000"+body).toByteArray()) }
}

/** CPU exact cosine for a small vault. All calendar bounds are applied before ranking. */
internal class HybridIndex(
    notes:List<MemoryNote>, private val cache:VectorMemo, private val open:()->SentenceEncoder
):AutoCloseable {
    companion object {
        const val MAX_VECTORS=768
        // Candidate floors, not answer confidence. Low-scoring neighbours still need evidence.
        const val MIN_SIMILARITY=.40f
        private val date=Regex("""(?<![0-9])\d{4}-\d\d-\d\d(?![0-9])""")
        private fun slices(note:MemoryNote,body:String,plan:Boolean):List<Passage> = buildList {
            var start=0
            while(start<body.length) {
                var end=minOf(start+150,body.length)
                if(end<body.length && body[end-1].isHighSurrogate()) end--
                val part=body.substring(start,end).trim()
                if(part.isNotEmpty()) add(Passage(note,part,plan))
                if(end==body.length) break
                start=end-18
                if(body[start].isLowSurrogate()) start++
            }
        }
    }
    private val docs=notes.sortedByDescending {it.file}
    private val lexical=NoteSearch(docs)
    private val all=docs.associateWith { n->
        val summary=slices(n,n.summary,false)
        val plan=slices(n,n.plan,true)
        // Give every diary a first excerpt before longer entries consume the remaining budget.
        summary.take(1)+plan.take(1)+summary.drop(1)+plan.drop(1)
    }
    private val token=cache.begin(all.values.flatten().map { it.key }.toSet())
    private var engine:SentenceEncoder?=null
    private var unavailable=false
    private fun encoder()=engine ?: open().also {engine=it}
    override fun close(){engine?.close();engine=null}

    suspend fun search(
        input:String,from:LocalDate?,through:LocalDate,semantic:Boolean=true,limit:Int=20,
        promptPrefix:Boolean=false, scope:PassageScope=PassageScope.ALL, exclude:Set<String> =emptySet(),
        restrict:Set<String> =emptySet(),semanticBudget:Int=MAX_VECTORS
    ):Retrieval{
        val budget=semanticBudget.coerceIn(1,MAX_VECTORS)
        val job=currentCoroutineContext()
        job.ensureActive()
        val raw=NoteSearch.normalize(input.trim().take(160))
        val dayTag=date.find(raw)?.value
        val day=dayTag?.let {runCatching {LocalDate.parse(it)}.getOrNull()}
        if(dayTag!=null && day==null) return Retrieval(emptyList(),IndexMode.LITERAL)
        val query=date.replaceFirst(raw,"").trim()
        val planOnly=scope==PassageScope.PLAN
        val inRange=docs.filter {
            it.day<=through && (from==null || it.day>=from) && (day==null || day==it.day) &&
                it.file !in exclude && (restrict.isEmpty() || it.file in restrict) && (!planOnly || it.plan.isNotBlank())
        }
        val top=limit.coerceIn(1,20)
        if(inRange.isEmpty())return Retrieval(emptyList(),IndexMode.RECENT)
        if(query.isEmpty())return Retrieval(inRange.take(top).map { n ->
            val p=all.getValue(n).first { it.plan==planOnly }
            RecallHit(n,p.body,p.plan,null,false,false,0f)
        },IndexMode.RECENT)
        val terms=NoteSearch.terms(query).toSet()
        if(terms.isEmpty())return Retrieval(emptyList(),IndexMode.LITERAL)
        val allowed=inRange.toSet()
        val originals=lexical.find(query,day ?: from,day ?: through,50).filter { it in allowed }
        val positions=originals.withIndex().associate { it.value to it.index }
        val chunks=inRange.map { note->all.getValue(note).filter {scope==PassageScope.ALL || it.plan==planOnly} }
        val passages=buildList {
            for(i in 0 until (chunks.maxOfOrNull { it.size } ?: 0))
                for(parts in chunks) parts.getOrNull(i)?.let {add(it)}
        }
        val scores=mutableMapOf<Passage,Float>()
        var computed=0
        var mode=if(semantic)IndexMode.HYBRID else IndexMode.LITERAL
        if(semantic) {
            try {
                check(!unavailable)
                val model=encoder()
                val vector=model.encode((if(promptPrefix)"为这个句子生成表示以用于检索相关文章：" else "")+query)
                for(p in passages.take(budget)) {
                    job.ensureActive()
                    val v=cache.find(p.key,token) ?: model.encode(p.body).also {
                        job.ensureActive()
                        computed++
                        cache.put(p.key,token,it)
                    }
                    scores[p]=Vectors.cosine(v,vector)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception) {unavailable=true}
            catch(_:LinkageError) {unavailable=true}
            if(unavailable){mode=IndexMode.UNAVAILABLE;scores.clear()}
        }
        job.ensureActive()
        val compact=query.filterNot(Char::isWhitespace)
        val chosen=mutableMapOf<MemoryNote,RecallHit>()
        for(p in passages) {
            job.ensureActive()
            val literal=NoteSearch.normalize(p.body)
            val exact=literal.contains(query) || (compact!=query && literal.contains(compact))
            val present=NoteSearch.terms(literal).toSet()
            val fraction=terms.count { it in present }.toFloat()/terms.size
            val position=positions[p.note]
            val lexical=exact || (position!=null && fraction>=.5f)
            val similarity=scores[p]
            val floor=if(promptPrefix).36f else MIN_SIMILARITY
            if(!lexical && (similarity==null || similarity<floor)) continue
            val weight=if(exact)1.1f else if(position!=null && lexical).07f/(position+1) else 0f
            val rank=weight+(similarity ?: 0f)+fraction*.06f
            val prior=chosen[p.note]
            if(prior==null || rank>prior.rank) {
                chosen[p.note]=RecallHit(p.note,p.body,p.plan,similarity,exact,lexical,rank)
            }
        }
        val sorted=chosen.values.sortedWith(compareByDescending<RecallHit> {it.rank}.thenByDescending {it.note.file})
        return Retrieval(sorted.take(top),mode,computed,mode==IndexMode.HYBRID &&
            passages.size>budget,scores.values.maxOrNull())
    }
}
