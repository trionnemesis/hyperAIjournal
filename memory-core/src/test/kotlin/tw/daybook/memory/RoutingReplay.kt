package tw.daybook.memory

import org.junit.Test

/** The fixture contains measured scores, human labels and one fixed eligibility bit. */
internal object RoutingReplay {
    fun run(): String {
        val lines = checkNotNull(javaClass.getResourceAsStream("/intent-scores.txt"))
            .bufferedReader().use { it.readLines() }.filterNot { it.startsWith("#") }
        require(lines.size == 40)
        val rows = lines.mapIndexed { id, line ->
            val parts = line.split(' ')
            require(parts.size == 6 && parts[0].toInt() == id)
            require(parts[1] == if (id < 24) "train" else "check")
            require(parts[2] in listOf("recall","skip") && parts[5] in listOf("outside","inside"))
            LabeledIntent(parts[2] == "recall", IntentScore(parts[3].toFloat(), parts[4].toFloat()),
                parts[5] == "outside")
        }
        val training = rows.take(24)
        val validation = rows.drop(24)
        val frozen = RoutingEvaluation.select(training)
        check(frozen == IntentThreshold.BASELINE)
        fun compare(split: List<LabeledIntent>): String {
            val before = RoutingEvaluation.measure(IntentThreshold.BASELINE, split)
            val after = RoutingEvaluation.measure(frozen, split, vetoOutside=true)
            check(after.missed <= before.missed && after.falseReads <= before.falseReads)
            // Verify individual decisions and whether the semantic callback ran, not only aggregate accuracy.
            val router = AdaptiveRouter(frozen)
            for (row in split) {
                var calls = 0
                val signal = if (row.outsideScope) IntentSignal.BLOCKED else IntentSignal.INDIRECT
                val path = immediate { router.choose(signal, RoutingContext()) { calls++; row.score } }
                check(calls == if (row.outsideScope) 0 else 1)
                check(path.maySearch == (!row.outsideScope && frozen.accepts(row.score)))
            }
            return """{"size":${split.size},"beforeFalse":${before.falseReads},"afterFalse":${after.falseReads},"hits":${after.correctReads},"missed":${after.missed}}"""
        }
        val train = compare(training)
        check(RoutingEvaluation.acceptsCheck(frozen, validation, vetoOutside=true))
        val held = compare(validation)
        return """{"samples":40,"minimum":${frozen.minimum},"margin":${frozen.margin},"train":$train,"check":$held}"""
    }
}

class RoutingReplayTest {
    @Test fun fixedIndependentSplitIsReproducibleAndQuantifiesMisses() {
        val report = RoutingReplay.run()
        check(report == RoutingReplay.run())
        check(report.contains(""""size":24,"beforeFalse":1,"afterFalse":0,"hits":9,"missed":3"""))
        check(report.contains(""""size":16,"beforeFalse":1,"afterFalse":0,"hits":5,"missed":3"""))
    }
}
