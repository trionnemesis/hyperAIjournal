package tw.daybook.memory

/** Offline, operator-labeled, synthetic scores only. Never updates the runtime router. */
data class LabeledIntent(val recall: Boolean, val score: IntentScore, val outsideScope: Boolean = false)
data class RoutingMetrics(val correctReads: Int, val missed: Int, val falseReads: Int, val skipped: Int)

object RoutingEvaluation {
    fun measure(threshold: IntentThreshold, rows: List<LabeledIntent>,
                vetoOutside: Boolean = false): RoutingMetrics {
        val positives = rows.count { it.recall }
        require(positives in 1 until rows.size) { "Need both positive and negative cases" }
        var correct = 0
        var falseReads = 0
        for (row in rows) if ((!vetoOutside || !row.outsideScope) && threshold.accepts(row.score)) {
            if (row.recall) correct++ else falseReads++
        }
        return RoutingMetrics(correct, positives - correct, falseReads, rows.size - positives - falseReads)
    }

    // Thresholds can only tighten. Prefer the smallest total change on a tie.
    fun select(training: List<LabeledIntent>): IntentThreshold {
        val baseline = measure(IntentThreshold.BASELINE, training)
        val grid = (65..77 step 2).flatMap { minimum ->
            (6..12 step 2).map { margin -> IntentThreshold(minimum / 100f, margin / 100f) }
        }
        return grid.map { it to measure(it, training) }
            .filter { it.second.missed <= baseline.missed }
            .minWith(compareBy({ it.second.falseReads }, { it.first.minimum + it.first.margin },
                { it.first.minimum })).first
    }

    /** A disjoint check split may only veto a frozen candidate, never train another one. */
    fun acceptsCheck(candidate: IntentThreshold, check: List<LabeledIntent>, vetoOutside: Boolean = false): Boolean {
        val before = measure(IntentThreshold.BASELINE, check)
        val after = measure(candidate, check, vetoOutside)
        return after.missed <= before.missed && after.falseReads <= before.falseReads
    }
}
