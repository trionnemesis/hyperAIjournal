package tw.daybook.pocket

import java.time.LocalDate

/** One call only. Anchor to actual visible matches, never to model output or edited sharing text. */
internal object LiveRecall {
    fun plan(text:String,today:LocalDate,prior:RecallTurn?,shelf:MemoryShelf):RecallQuery {
        val query=RecallAgent.plan(text,today,prior)
        if(query.follow && prior?.matches(shelf)!=true)
            return query.copy(error="日記內容已變動，請重新輸入完整問題。")
        return query
    }
    fun turn(query:RecallQuery,hits:List<RecallHit>):RecallTurn? {
        if(query.error!=null)return null
        val citations=hits.filter(query::permits).distinctBy { it.note.file }.take(3).map {
            Citation(it,it.passage)
        }
        if(citations.isEmpty())return null
        return RecallTurn("",query,citations,false,1,0,"")
    }
}
