package tw.daybook.pocket

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.ln

/** Only approved Daybook front matter and sections. All fields remain data, never commands. */
@ConsistentCopyVisibility
internal data class MemoryNote private constructor(
    val day:LocalDate, val id:UUID, val file:String, val summary:String, val plan:String, val source:Origin
) {
    val text get() = if (plan.isBlank()) summary else "$summary\n$plan"
    /** Preserve the whole note for search. Only the explicit replacement can ground the question. */
    val reflectionText:String get() {
        val change=correction.findAll(summary).lastOrNull()
        val last=if(change==null) summary else summary.substring(change.range.last+1).trim()
        return last.take(108)
    }
    companion object {
        private val correction=Regex("最後決定改成|最後決定改為|最後決定|最後確認是|更正為|更正成|後來改成|改成|改為|而是")
        val filename = Regex("""(\d{4}-\d\d-\d\d)-(\d{6})-拾日-([0-9a-f]{8})\.md""")
        private val allowed = listOf(Origin.TEXT, Origin.DICTATION, Origin.LIVE)
        private val entity = Regex("""&#([0-9]{1,3});""")
        private val time = DateTimeFormatter.ofPattern("HHmmss",Locale.ROOT)
        private fun decode(value:String)=entity.replace(value) {
            val code = it.groupValues[1].toInt()
            if (code in 32..126) code.toChar().toString() else it.value
        }
        fun parse(file:String,md:String):MemoryNote? {
            val match=filename.matchEntire(file) ?: return null
            val day=runCatching { LocalDate.parse(match.groupValues[1]) }.getOrNull() ?: return null
            val clock=runCatching { LocalTime.parse(match.groupValues[2],time) }.getOrNull() ?: return null
            if (clock.format(time)!=match.groupValues[2]) return null
            if (md.length>MemoryShelf.MAX_BYTES || '\u0000' in md) return null
            val lines=md.removePrefix("\uFEFF").lines()
            if(lines.firstOrNull()!="---") return null
            val end=(1 until minOf(lines.size,32)).firstOrNull { lines[it]=="---" } ?: return null
            fun field(key:String):String? = lines.subList(1,end).singleOrNull { it.startsWith("$key:") }
                ?.substringAfter(':')?.trim()?.removeSurrounding("\"")
            if(field("date")!=day.toString()) return null
            val source=allowed.firstOrNull { it.slug==field("source") } ?: return null
            val raw=field("entry_id") ?: return null
            val id=runCatching { UUID.fromString(raw) }.getOrNull() ?: return null
            if(id.toString()!=raw || !raw.startsWith(match.groupValues[3]+"-")) return null
            val summary=mutableListOf<String>()
            val plan=mutableListOf<String>()
            var target:MutableList<String>?=null
            for(i in end+1 until lines.size) {
                val line=lines[i].trim()
                when {
                    line=="## 今天想留下的事" -> {
                        if(target!=null) return null
                        target=summary
                    }
                    line=="## 下一步" && target===summary -> target=plan
                    line=="## 我的原文" || (target!=null && line.startsWith('#')) -> break
                    line.isNotEmpty() && target!=null -> target.add(decode(line.removePrefix("> ").trim()))
                }
            }
            val what=summary.joinToString("\n")
            val next=plan.joinToString("\n")
            if(what.isBlank() || what.length>6000 || next.length>6000) return null
            return MemoryNote(day,id,file,what,next,source)
        }
    }
}

internal data class MemoryShelf(val notes:List<MemoryNote>,val reflected:Set<LocalDate>,
    val skipped:Int=0, val excluded:Int=0, val limited:Boolean=false, val weeks:Set<LocalDate> = emptySet(),
    val months:Set<YearMonth> = emptySet()) {
    companion object {
        const val MAX_BYTES=65536
        const val MAX_FILES=400
        const val MAX_TOTAL=6*1024*1024
        const val MAX_INDEX_CHARS=180000
        const val MAX_LIST=5000
        const val MAX_HISTORY=1600
        const val MAX_HISTORY_BYTES=16*1024*1024
        const val MAX_HISTORY_CHARS=640000
        private val reflectedName=Regex("""(\d{4}-\d\d-\d\d)-拾日反思\.md""")
        private val nonJournal=Regex("""(?m)^source: (demo|partial|reflection)\r?$""")
        fun read(names:Collection<String>,history:Boolean=false, load:(String)->ByteArray?):MemoryShelf {
            val months=names.mapNotNull { name->
                if(!name.endsWith("-拾日月反思.md") || name.length!=7+"-拾日月反思.md".length)return@mapNotNull null
                runCatching {YearMonth.parse(name.take(7))}.getOrNull()
            }.toSet()
            val weeks=names.mapNotNull { name ->
                if(!name.endsWith("-拾日週反思.md") || name.length!=10+"-拾日週反思.md".length)return@mapNotNull null
                runCatching { BookWeek(LocalDate.parse(name.take(10))).start }.getOrNull()
            }.toSet()
            val reflections=names.mapNotNull { name ->
                val matched=reflectedName.matchEntire(name) ?: return@mapNotNull null
                runCatching { LocalDate.parse(matched.groupValues[1]) }.getOrNull()
            }.toSet()
            val candidates=names.filter { it.length<=64 && MemoryNote.filename.matches(it) }.distinct().sortedDescending()
            val notes=mutableListOf<MemoryNote>()
            val seen=mutableSetOf<UUID>()
            var bytes=0
            var indexed=0
            var skipped=0
            var excluded=0
            val fileCap=if(history)MAX_HISTORY else MAX_FILES
            val byteCap=if(history)MAX_HISTORY_BYTES else MAX_TOTAL
            val charCap=if(history)MAX_HISTORY_CHARS else MAX_INDEX_CHARS
            var limited=candidates.size>fileCap
            for (name in candidates.take(fileCap)) {
                val data=load(name)
                if(data==null || data.size !in 1..MAX_BYTES) { skipped++;continue }
                bytes+=data.size
                if(bytes>byteCap) {limited=true; break}
                val text=try { data.decodeToString(throwOnInvalidSequence=true) }
                    catch(_:java.nio.charset.CharacterCodingException) { skipped++;continue }
                val n=MemoryNote.parse(name,text)
                if(n==null) {
                    if(nonJournal.containsMatchIn(text.take(400))) excluded++ else skipped++
                } else if(seen.add(n.id)) {
                    indexed+=n.summary.length+n.plan.length
                    if(indexed>charCap){limited=true;break}
                    notes.add(n)
                } else skipped++
            }
            return MemoryShelf(notes,reflections,skipped,excluded,limited,weeks,months)
        }
    }
}

internal class NoteSearch(notes:List<MemoryNote>) {
    private val documents=notes.sortedByDescending { it.file }
    private val normalized=documents.associateWith { normalize(it.text) }
    private val counts=documents.associateWith { terms(normalized.getValue(it)).groupingBy { term->term }.eachCount() }
    private val frequencies=counts.values.flatMap { it.keys }.groupingBy { it }.eachCount()

    companion object {
        private val dateToken=Regex("""(?<![0-9])\d{4}-\d\d-\d\d(?![0-9])""")
        private val parts=Regex("""[\u3400-\u9fff]+|[\p{L}\p{Nd}&&[^\u3400-\u9fff]]+""")
        private val stop=setOf("今天","明天","昨天","下午","晚上","早上","這個","我的","我想","我去","去了",
            "決定","打算","後來","原本","還是","自己","沒有","現在","覺得","有點","可以","希望","下次","想要",
            "一起","先把","一個","然後","因為","準備","每天","已經","開始","一樣","下班","時候","工作","回家")
        fun normalize(s:String):String=Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('臺','台')
        fun terms(s:String):List<String> = buildList {
            for(m in parts.findAll(s)) {
                val v=m.value
                if(v[0] in '\u3400'..'\u9fff' && v.length>1) addAll(v.windowed(2))
                else add(v)
            }
        }
        internal fun anchors(text:String)=terms(normalize(text)).filter {
            it.length>=2 && it !in stop && !it.all(Char::isDigit) &&
                it.none { c -> c in "我你他的了在和跟去來也把又要會到有想是能很讓先這那就但從著與為得" }
        }.toSet()
    }

    private fun score(n:MemoryNote,query:Set<String>):Double {
        val tokens=counts.getValue(n)
        return query.sumOf {
            val tf=tokens[it] ?: return@sumOf 0.0
            val hits=frequencies.getValue(it)
            val idf=ln(1+(documents.size-hits+0.5)/(hits+0.5))
            idf*(tf*2.2)/(tf+1.2)
        }
    }

    fun find(input:String,from:LocalDate?=null,through:LocalDate?=null,limit:Int=20):List<MemoryNote> {
        val q=normalize(input.trim().take(100))
        val day=dateToken.find(q)?.value
        val words=dateToken.replaceFirst(q,"").trim()
        val query=terms(words).toSet()
        if (words.isNotBlank() && query.isEmpty()) return emptyList()
        return documents.asSequence().filter { n ->
            (day==null || n.day.toString()==day) && (from==null || n.day>=from) && (through==null || n.day<=through)
        }.mapNotNull { n ->
            val value=normalized.getValue(n)
            val exact=words.isNotEmpty() && (value.contains(words) ||
                (words.any { it.isWhitespace() } && value.contains(words.filterNot {it.isWhitespace()})))
            val hits=query.count { it in counts.getValue(n) }
            if (query.isNotEmpty() && !exact && hits*2<query.size) return@mapNotNull null
            val rank=score(n,query)+if(exact) 50.0 else 0.0
            n to rank
        }.sortedWith(compareByDescending<Pair<MemoryNote,Double>> { it.second }.thenByDescending { it.first.file })
            .take(limit.coerceIn(1,50)).map { it.first }.toList()
    }

    /** Only explicitly shared content can ground a link to a previous day. */
    fun related(today:List<MemoryNote>,day:LocalDate):List<MemoryNote> {
        val topics=today.flatMap { anchors(it.reflectionText) }.toSet()
        if(topics.isEmpty()) return emptyList()
        return documents.asSequence().filter { it.day<day && it.day>=day.minusDays(90) }
            .mapNotNull { n ->
                val common=anchors(n.reflectionText).intersect(topics)
                if(common.isEmpty()) null else n to score(n,common)
            }.sortedWith(compareByDescending<Pair<MemoryNote,Double>>{it.second}.thenByDescending {it.first.file})
            .map { it.first }.distinctBy { it.day }.take(2).toList()
    }
}
