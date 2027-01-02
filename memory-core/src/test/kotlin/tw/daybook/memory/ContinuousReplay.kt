package tw.daybook.memory

import org.junit.Test
import java.security.MessageDigest
import java.util.HexFormat

private const val SCORES_170 = "325164c1cde7ff89f9eb33b0885da5a230ae94c096cb428a56b3b079330f7474"

/** Pin ordered, non-comment lines across checkout styles. New versions may append
 * cases but must not silently replace the measured inputs of an existing release. */
internal fun checkFrozen(lines:List<String>, expected:String) {
    val bytes=lines.joinToString("\n").toByteArray(Charsets.UTF_8)
    val digest=MessageDigest.getInstance("SHA-256").digest(bytes)
    check(HexFormat.of().formatHex(digest)==expected) { "Frozen evaluation input changed" }
}

/** Numeric, dependency-free replay of the measured Android corpus. Shipping is
 * conditional on every old hit surviving and no new false reads on either split. */
internal object ContinuousReplay {
    private data class Row(val label:Boolean,val previous:Boolean,val current:Boolean)
    private fun flag(s:String):Boolean = when(s) {
        "yes"->true
        "no"->false
        else->error("invalid replay bit")
    }
    fun run():String {
        val lines=checkNotNull(javaClass.getResourceAsStream("/evaluation-170.txt"))
            .bufferedReader().use { it.readLines() }.filterNot{it.startsWith('#')}
        check(lines.size==72)
        checkFrozen(lines,SCORES_170)
        val original=checkNotNull(javaClass.getResourceAsStream("/intent-scores.txt"))
            .bufferedReader().use { it.readLines() }.filterNot{it.startsWith('#')}
        check(original.size==40)
        val rows=lines.mapIndexed { i,line->
            val a=line.split(' ')
            check(a.size==9 && a[0].toInt()==i)
            check(a[1]==when { i<24->"calibration";i<40->"regression";else->"challenge" })
            check(a[2] in setOf("recall","skip") && a[4] in setOf("personal","other"))
            val signal=IntentSignal.valueOf(a[3])
            check(signal in setOf(IntentSignal.INDIRECT,IntentSignal.EXPLICIT,IntentSignal.BLOCKED))
            if(i<40){
                val v=original[i].split(' ')
                check(a[2]==v[2] && a[5]==v[3] && a[6]==v[4])
                check(signal==if(v[5]=="outside")IntentSignal.BLOCKED else IntentSignal.INDIRECT)
            }
            val score=IntentScore(a[5].toFloat(),a[6].toFloat())
            val before=immediate{AdaptiveRouter().choose(signal,RoutingContext()){score}}
            var calls=0
            val after=immediate{MemoryRecovery.route(signal,RoutingContext(),a[4]=="personal"){calls++;score}}
            check(calls==if(signal==IntentSignal.INDIRECT)1 else 0)
            check(before.maySearch==flag(a[7]) && after.maySearch==flag(a[8])){"row $i changed"}
            Row(a[2]=="recall",before.maySearch,after.maySearch)
        }
        fun compare(start:Int,end:Int):String {
            val part=rows.subList(start,end)
            val change=ContinuousEvaluation.compare(part.map{it.label},part.map{it.previous},part.map{it.current})
            check(change.safe && (start!=24 || change.recovered>=2))
            val b=change.baseline
            val a=change.candidate
            return """{"size":${part.size},"before":${b.correctReads},"after":${a.correctReads},"missed":${a.missed},"beforeFalse":${b.falseReads},"afterFalse":${a.falseReads},"lost":${change.lost},"newFalse":${change.newFalseReads}}"""
        }
        return """{"samples":72,"calibration":${compare(0,24)},"regression":${compare(24,40)},"challenge":${compare(40,72)}}"""
    }
}

class ContinuousReplayTest {
    @Test fun editedScoreFailsEvenWhenTheRouteDoesNotChange() {
        val x=IntentScore(.633755f,.4726024f)
        val y=IntentScore(.633754f,.4726024f)
        check(MemoryRecovery.accepts(x,true) && MemoryRecovery.accepts(y,true))
        val cases=checkNotNull(javaClass.getResourceAsStream("/evaluation-170.txt"))
            .bufferedReader().use { it.readLines() }.filterNot{it.startsWith('#')}.toMutableList()
        cases[40]=cases[40].replace("0.633755","0.633754")
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            checkFrozen(cases,SCORES_170)
        }
    }

    @Test fun preservedHistoryAndNewQuestionsAreReportedSeparately(){
        val result=ContinuousReplay.run()
        check(ContinuousReplay.run()==result)
        check(result.contains(""""size":16,"before":5,"after":8,"missed":0"""))
        check(result.contains(""""size":32,"before":5,"after":7,"missed":9,"beforeFalse":1,"afterFalse":1"""))
    }
}
