package tw.daybook.pocket

import java.util.UUID
import java.time.LocalDate

internal enum class Privacy(val title:String){
    NORMAL("一般 · 可在手機推薦"),MANUAL("私人 · 僅手動分享"),LOCAL("敏感 · 只留手機")
}

internal enum class Kind(val title:String){
    PREFERENCE("偏好"),FACT("事件"),PLAN("計畫"),HABIT("習慣")
}
internal data class Confirmed(val id:UUID,val version:Int,val kind:Kind,val body:String,
    val source:UUID?,val updated:Long,val privacy:Privacy=Privacy.MANUAL,val until:LocalDate?=null){
    fun expired(day:LocalDate=LocalDate.now())=until!=null && !day.isBefore(until)
    fun shareable(day:LocalDate=LocalDate.now())=privacy!=Privacy.LOCAL && !expired(day)
    init{require(version>0 && valid(body))}
    companion object {
        fun valid(value:String)=value.length in 1..120 && value.isNotBlank() &&
            value.toByteArray().decodeToString()==value &&
            value.none{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt() ||
                it=='\u2028' || it=='\u2029'}
    }
}

internal data class Cards(val rows:List<Confirmed> = emptyList(),val hidden:Set<UUID> = emptySet()){
    init{
        require(rows.size<=500 && hidden.size<=20000)
        require(rows.distinctBy{it.id}.size==rows.size)
        val sources=rows.mapNotNull{it.source}
        require(sources.distinct().size==sources.size)
    }
    fun restore(other:Cards):Cards{check(rows.isEmpty() && hidden.isEmpty());return other}
    fun current(card:Confirmed)=rows.singleOrNull{it==card && it.shareable()}?.body
    fun save(old:Confirmed?,kind:Kind,value:String,source:UUID?=null,changed:Boolean=false,privacy:Privacy=old?.privacy?:Privacy.MANUAL,until:LocalDate?=old?.until):Cards{
        val origin=old?.source ?: source
        if(old!=null)check(old in rows && source==null)
        else if(origin!=null)check(origin !in hidden && rows.none{it.source==origin})
        val item=Confirmed(old?.id?:UUID.randomUUID(),(old?.version?:0)+1,kind,value,origin,System.currentTimeMillis(),privacy,until)
        return Cards(listOf(item)+rows.filterNot{it.id==item.id},
            if(origin!=null && (old!=null || changed))hidden+origin else hidden)
    }
    fun forget(card:Confirmed):Cards{
        check(card in rows)
        return Cards(rows-card,card.source?.let{hidden+it}?:hidden)
    }
    fun filter(shelf:MemoryShelf)=if(hidden.isEmpty())shelf else shelf.copy(notes=shelf.notes.filterNot{it.id in hidden})
}
