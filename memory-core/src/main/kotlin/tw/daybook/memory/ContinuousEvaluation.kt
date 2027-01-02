package tw.daybook.memory

data class EvaluationDelta(
    val baseline: RoutingMetrics, val candidate: RoutingMetrics, val recovered: Int,
    val lost: Int, val newFalseReads: Int
) {
    val safe get() = lost == 0 && newFalseReads == 0
}

/** Aligned synthetic observations. Net gains cannot hide a regression on any row. */
object ContinuousEvaluation {
    fun compare(labels: List<Boolean>, before: List<Boolean>, after: List<Boolean>): EvaluationDelta {
        require(labels.size == before.size && labels.size == after.size)
        val positives = labels.count { it }
        require(positives in 1 until labels.size)
        fun metrics(results: List<Boolean>): RoutingMetrics {
            val hits = labels.indices.count { labels[it] && results[it] }
            val errors = results.count { it } - hits
            return RoutingMetrics(hits, positives - hits, errors, labels.size - positives - errors)
        }
        return EvaluationDelta(metrics(before), metrics(after),
            labels.indices.count { labels[it] && !before[it] && after[it] },
            labels.indices.count { labels[it] && before[it] && !after[it] },
            labels.indices.count { !labels[it] && !before[it] && after[it] })
    }
}
