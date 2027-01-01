package tw.daybook.pocket

import java.time.LocalDate

internal enum class Space(val title:String,val headline:String) {
    WRITE("記下來","今天，想留住什麼？"),
    CHAT("聊一聊","慢慢說，我在聽。"),
    REVIEW("回顧一下","看看一路上的自己。")
}

internal data class ReviewSelection(val plan:PersonalPlan?,val recent:List<MemoryNote>,val partial:Boolean)

/** No permission-bearing tools. Input is the already filtered shelf, never a raw folder. */
internal object PocketAgent {
    fun canRecord(space:Space)=space==Space.WRITE

    fun review(today:LocalDate,shelf:MemoryShelf):ReviewSelection {
        val plan=PersonalAgent.plan(today,90,"",shelf) ?: PersonalAgent.plan(today,365,"",shelf)
        val range=today.minusDays(364)..today
        val recent=shelf.notes.filter{it.day in range}
            .sortedByDescending{it.file}.distinctBy{it.day}.take(3)
        return ReviewSelection(plan,recent,shelf.limited || shelf.skipped>0 || plan?.partial==true)
    }
}
