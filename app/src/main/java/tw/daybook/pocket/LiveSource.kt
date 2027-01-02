package tw.daybook.pocket

import java.time.LocalDate
import tw.daybook.memory.Access
import tw.daybook.memory.Evidence
import tw.daybook.memory.Proposal
import tw.daybook.memory.Stats

/** A snapshot for consent, and a read-only check against the same folder after the tap. */
internal sealed class LiveSource {
    abstract val evidence:Evidence
    abstract fun reread(cards:Cards,shelf:MemoryShelf?,day:LocalDate):Evidence?

    class Card(private val item:Confirmed):LiveSource(){
        private fun Confirmed.snapshot()=Evidence(this,body,when(privacy){
            Privacy.NORMAL->Access.GENERAL
            Privacy.MANUAL->Access.MANUAL
            Privacy.LOCAL->Access.LOCAL
        },until)
        override val evidence=item.snapshot()
        override fun reread(cards:Cards,shelf:MemoryShelf?,day:LocalDate)=
            cards.rows.singleOrNull{it.id==item.id}?.snapshot()
    }
    class Diary(private val query:RecallQuery,private val hit:RecallHit,value:String):LiveSource(){
        // Keep the user's exact reviewed excerpt, while checking the entire permitted note again.
        override val evidence=Evidence(hit.note,value,Access.GENERAL)
        override fun reread(cards:Cards,shelf:MemoryShelf?,day:LocalDate):Evidence? {
            if(shelf==null || hit.note.day>day || query.error!=null || !query.permits(hit))return null
            val fresh=cards.liveShelf(shelf,day).notes.singleOrNull { it.id==hit.note.id } ?: return null
            return Evidence(fresh,evidence.text,Access.GENERAL)
        }
    }
}

internal fun LiveSuggestion.source():LiveSource {
    card?.let {return LiveSource.Card(it)}
    val turn=checkNotNull(diary)
    return LiveSource.Diary(turn.query,turn.answers.single().hit,text)
}
internal fun LiveSuggestion.proposal()=if(proactive)Proposal.reminder(this,source().evidence)
    else Proposal(this,source().evidence,depth>0)

/** Transient user feedback. Neither the excerpt nor the counters enter the journal. */
internal fun Stats.summary()=if(issued==0)"本通未分享記憶" else buildString {
    append("本通記憶 · Live 已確認收到 $received 筆")
    if(waiting)append(" · 等待確認 1 筆")
    if(unconfirmed>0)append(" · 未確認 $unconfirmed 筆")
}
