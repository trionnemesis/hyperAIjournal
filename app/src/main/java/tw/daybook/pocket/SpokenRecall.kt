package tw.daybook.pocket

import java.time.LocalDate

/** A short literal or date-only request needs no model to repeat verified text.
 * Return null whenever precision is uncertain. The caller retains the full agent. */
internal object SpokenRecall {
    private val term=Regex("""[\p{L}\p{Nd}_-]{2,36}""")
    private val complex=Regex("關聯|關係|為什麼|如何|比較|不同|改變|幾次|多少|頻率|總共|有誰|是不是|沒有去過|哪一次")
    private val navigation=Regex("""(?:那)?(?:更早之前|更早|先前|之前|較早|後來|再後來|之後|隔天)(?:呢|嗎)?[？?。]?""")
    fun calendarFollow(question:String,last:RecallTurn?):Boolean =
        last!=null && last.answers.isNotEmpty() && last.topic.isEmpty() && !last.query.planOnly &&
            last.trail==null && navigation.matches(question.trim())

    fun direct(shelf:MemoryShelf,question:String,today:LocalDate,last:RecallTurn?):RecallTurn? {
        if(last?.matches(shelf)==false || GraphAgent.relatedQuestion(question) || complex.containsMatchIn(question))return null
        val range=RecallAgent.plan(question,today,last)
        if(range.error!=null || range.through>today)return null
        // A follow-up after a pure calendar question has no topic to expand. Use the
        // closest available date on the requested side and keep explicit "隔天" exact.
        val moving=range.follow && range.topic.isEmpty() && calendarFollow(question,last)
        val plan=if(moving){
            val dates=shelf.notes.asSequence().filter {
                it.day<=range.through && (range.from==null || it.day>=range.from) &&
                    it.file !in range.exclude && (range.restrict.isEmpty() || it.file in range.restrict)
            }.map {it.day}
            val nearest=(if(range.from==null)dates.maxOrNull() else dates.minOrNull()) ?: return null
            range.copy(from=nearest,through=nearest)
        }else range
        val key=plan.topic.let {if(it.length>=3 && it.endsWith("了"))it.dropLast(1) else it}
        if(key.isEmpty()){
            if(plan.from==null && !plan.planOnly && plan.restrict.isEmpty())return null
        }else if(!term.matches(key) || key.none(Char::isLetter))return null
        val query=plan.copy(topic=key)
        val exact=mutableListOf<Citation>()
        for(n in shelf.notes){
            if(n.day>query.through || (query.from!=null && n.day<query.from) ||
                n.file in query.exclude || (query.restrict.isNotEmpty() && n.file !in query.restrict))continue
            val text=if(query.planOnly)n.plan else n.summary
            if(text.isBlank() || !text.contains(key,ignoreCase=true))continue
            // Do not crop a long sentence or split a statement from its correction.
            if(text.length>150)return null
            val hit=RecallHit(n,text,query.planOnly,null,key.isNotEmpty(),key.isNotEmpty(),1f)
            if(!query.permits(hit))return null
            exact.add(Citation(hit,text))
        }
        if(exact.isEmpty())return null
        val found=exact.sortedByDescending {it.hit.note.file}.distinctBy {it.hit.note.id}
        val answer=found.take(2).asReversed()
        val scope=when{
            query.planOnly->"以下是寫下的計畫，無法據此判斷是否完成。"
            moving && range.from==null->"這是再往前最近一天的日記。"
            moving->"這是接下來第一個有記錄的日子。"
            key.isEmpty()->"以下是指定日期的日記。"
            else->"以下是日記裡提到「$key」的原句。"
        }
        val limit=found.size>answer.size
        val suffix=if(limit)"共找到 ${found.size} 篇，顯示最近兩篇。" else ""
        return RecallTurn(question,query,answer,false,1,0,scope+suffix,
            limited=limit || shelf.limited || shelf.skipped>0,direct=true)
    }
}
