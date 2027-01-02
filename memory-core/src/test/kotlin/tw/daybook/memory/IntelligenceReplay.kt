package tw.daybook.memory

import org.junit.Assert.assertThrows
import org.junit.Test

private const val SCORES_180 = "08c49be82d39e7a513493339de01ce81fe199959b3c4027e538d8b0f582f4f17"

/** The mobile fixtures exercise the text and model. This portable check replays their
 * scores and ordinal outcomes and compares every paired observation, not just totals. */
internal object IntelligenceReplay {
    private fun bit(digit:String)=when(digit) {
        "1"->true
        "0"->false
        else->error("Invalid flag")
    }
    internal fun ranked(gold:Int,record:String):RankedResult {
        require(gold>=-1)
        val got=if(record=="-")emptyList() else record.split(',').map{it.toInt()}
        require(got.size<=3 && got.distinct()==got && got.all{it>=0})
        return RankedResult(gold!=-1,got.indexOf(gold)+1,got.isNotEmpty())
    }

    fun run():String {
        fun rows(file:String)=checkNotNull(javaClass.getResourceAsStream("/$file.txt"))
            .bufferedReader().use{it.readLines()}.filterNot{it.startsWith('#')}
        val prior=rows("evaluation-170")
        val all=rows("intelligence-180")
        checkFrozen(all,SCORES_180)
        check(prior.size==72 && all.size==152)
        val labels=mutableListOf<Boolean>()
        val before=mutableListOf<Boolean>()
        val after=mutableListOf<Boolean>()
        var calls=0
        for((id,row) in all.take(120).withIndex()){
            val f=row.split(' ')
            check(f.size==11 && f[0]=="I" && f[1].toInt()==id)
            if(id<72){
                val p=prior[id].split(' ')
                check(bit(f[2])==(p[2]=="recall") && f[3]==p[5] && f[4]==p[6])
                check(f[5]==p[3] && bit(f[6])==(p[8]=="yes"))
            }
            val signal=IntentSignal.valueOf(f[7])
            val cue=MemoryCue.valueOf(f[8])
            val start=calls
            val path=immediate {
                SemanticRouter.route(signal,RoutingContext(),cue){
                    calls++
                    IntentScore(f[3].toFloat(),f[4].toFloat())
                }
            }
            check(calls-start==if(signal==IntentSignal.INDIRECT)1 else 0)
            check(path.name==f[9] && path.maySearch==bit(f[10])){"Changed intent $id"}
            labels.add(bit(f[2]))
            before.add(bit(f[6]))
            after.add(path.maySearch)
        }
        fun intent(start:Int,end:Int,minGain:Int):String{
            val delta=ContinuousEvaluation.compare(labels.subList(start,end),before.subList(start,end),after.subList(start,end))
            check(delta.safe && delta.recovered>=minGain)
            val a=delta.baseline
            val b=delta.candidate
            return """{"size":${end-start},"before":${a.correctReads},"after":${b.correctReads},"missed":${b.missed},"beforeFalse":${a.falseReads},"afterFalse":${b.falseReads},"gain":${delta.recovered},"lost":${delta.lost},"newFalse":${delta.newFalseReads}}"""
        }
        val ranking=mutableListOf<Pair<RankedResult,RankedResult>>()
        val live=mutableListOf<Pair<RankedResult,RankedResult>>()
        for((id,row) in all.drop(120).withIndex()){
            val f=row.split(' ')
            check(f.size==9 && f[0]=="R" && f[1].toInt()==id)
            val gold=f[2].toInt()
            ranking.add(ranked(gold,f[3]) to ranked(gold,f[4]))
            if(id<22) {
                fun liveRank(side:Int):RankedResult {
                    val first=f[side+5].toInt()
                    val reads=f[side+7].toInt()
                    check(first>=-1 && reads in 0..1 && (first==-1 || reads==1))
                    return ranked(gold,if(first==-1)"-" else first.toString())
                }
                live.add(liveRank(0) to liveRank(1))
            }else check(f.drop(5).all{it=="-2"})
        }
        fun report(pairs:List<Pair<RankedResult,RankedResult>>,gain:Int=0):String {
            val d=RetrievalQuality.compare(pairs.map{it.first},pairs.map{it.second})
            check(d.safe && d.after.first-d.before.first>=gain)
            fun metrics(x:RetrievalMetrics)=with(x) {
                """{"targets":$targets,"empty":$emptyCases,"first":$first,"top3":$top3,"falseOffers":$falseOffers,"sixths":$reciprocalSixths,"mrr3":$mrr3}"""
            }
            return """{"before":${metrics(d.before)},"after":${metrics(d.after)},"lostFirst":${d.lostFirst},"lostTop3":${d.lostTop3},"newFalse":${d.newFalse}}"""
        }
        return """{"past":${intent(0,72,5)},"spoken":${intent(72,120,3)},"queryEncodes":$calls,"cards":${report(ranking.take(22))},"diary":${report(ranking.drop(22))},"combined":${report(ranking,3)},"liveCards":${report(live)}}"""
    }
}

class IntelligenceReplayTest {
    @Test fun ordinalInputsAreValidated(){
        assertThrows(IllegalArgumentException::class.java){ IntelligenceReplay.ranked(1,"0,0") }
        assertThrows(IllegalArgumentException::class.java){ IntelligenceReplay.ranked(-1,"-1") }
        assertThrows(IllegalArgumentException::class.java){ IntelligenceReplay.ranked(2,"0,1,2,3") }
        check(IntelligenceReplay.ranked(-1,"-")==RankedResult(false,0,false))
        check(IntelligenceReplay.ranked(1,"2,0,1")==RankedResult(true,3,true))
        check(IntelligenceReplay.run()==IntelligenceReplay.run())
    }
}
