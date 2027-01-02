package tw.daybook.memory

/** Only ordinal positions leave the evaluator. Zero means the target was not in the top three. */
data class RankedResult(val hasTarget:Boolean,val rank:Int,val offered:Boolean) {
    init {
        require(rank in 0..3)
        require(rank==0 || (hasTarget && offered))
    }
}

data class RetrievalMetrics(
    val targets:Int, val emptyCases:Int, val first:Int, val top3:Int,
    val falseOffers:Int, val reciprocalSixths:Int
) {
    val mrr3:Double get()=if(targets==0)0.0 else reciprocalSixths/(6.0*targets)
}

data class RetrievalDelta(
    val before:RetrievalMetrics, val after:RetrievalMetrics,
    val lostFirst:Int, val newFalse:Int, val lostTop3:Int
) {
    val safe get()=lostFirst==0 && newFalse==0 && lostTop3==0 &&
        after.reciprocalSixths>=before.reciprocalSixths
}

/** Evaluate rank against independently labeled synthetic evidence. Never infer truth from consent. */
object RetrievalQuality {
    fun measure(rows:List<RankedResult>):RetrievalMetrics {
        require(rows.isNotEmpty())
        val targets=rows.count {it.hasTarget}
        return RetrievalMetrics(targets,rows.size-targets,rows.count {it.rank==1},rows.count {it.rank>0},
            rows.count {!it.hasTarget && it.offered},rows.sumOf { if(it.rank==0)0 else 6/it.rank })
    }

    fun compare(before:List<RankedResult>,after:List<RankedResult>):RetrievalDelta {
        require(before.size==after.size && before.indices.all {before[it].hasTarget==after[it].hasTarget})
        return RetrievalDelta(measure(before),measure(after),
            before.indices.count {before[it].rank==1 && after[it].rank!=1},
            before.indices.count {!before[it].hasTarget && !before[it].offered && after[it].offered},
            before.indices.count {before[it].rank>0 && after[it].rank==0})
    }
}
