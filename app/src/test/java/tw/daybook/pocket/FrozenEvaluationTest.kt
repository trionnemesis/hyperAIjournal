package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import tw.daybook.memory.*

class FrozenEvaluationTest {
    @Test fun allSyntheticUtterancesStillProduceTheRecordedSignalsAndNoNewReads(){
        val cases=Historical160.corpus.map{it.second to it.third}+Challenge170.cases
        val rows=checkNotNull(javaClass.getResourceAsStream("/evaluation-170.txt"))
            .bufferedReader().use{it.readLines()}.filterNot{it.startsWith('#')}
        assertEquals(72,cases.size)
        // Freeze the actual questions too. A paraphrase can retain its cue and
        // label while changing the embedding that produced the recorded scores.
        val corpus=cases.joinToString("\n") { (label,words)->"$label $words" }
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(corpus.toByteArray(Charsets.UTF_8))
        assertEquals("b1c7bda30177d91addf5011c93d30a1bbad9e5d70c2297a5eaa5da399c7e7e49",
            java.util.HexFormat.of().formatHex(hash))
        assertEquals(cases.size,rows.size)
        assertEquals(cases.size,cases.map{it.second}.distinct().size)
        val previous=mutableListOf<Boolean>()
        val candidate=mutableListOf<Boolean>()
        for((id,item) in cases.withIndex()){
            val split=rows[id].split(' ')
            assertEquals(id,split[0].toInt())
            assertEquals(item.first,split[2]=="recall")
            val input=LiveIntent.inspect(item.second,null)
            val cue=LiveIntent.personalCue(LiveIntent.normalize(item.second))
            assertEquals("signal $id",split[3],input.signal.name)
            assertEquals("cue $id",split[4]=="personal",cue)
            val score=IntentScore(split[5].toFloat(),split[6].toFloat())
            val hit=when(input.signal) {
                IntentSignal.INDIRECT->MemoryRecovery.accepts(score,cue)
                IntentSignal.EXPLICIT->true
                else->false
            }
            assertEquals("decision $id",split[8]=="yes",hit)
            if(hit)assertNotNull(input.request)
            previous.add(split[7]=="yes")
            candidate.add(hit)
        }
        val delta=ContinuousEvaluation.compare(cases.map{it.first},previous,candidate)
        assertTrue(delta.safe)
        assertEquals(8,delta.recovered)
    }

    @Test fun rateManualAvailabilitySeparatelyFromAutomaticHits()=runBlocking {
        val rows=checkNotNull(javaClass.getResourceAsStream("/evaluation-170.txt"))
            .bufferedReader().use { it.readLines() }.filterNot { it.startsWith('#') }.drop(40)
        val day=LocalDate.of(2027,1,2)
        var missed=0
        var assisted=0
        var recovered=0
        for((index,example) in Challenge170.cases.withIndex()){
            val row=rows[index].split(' ')
            if(row[8]=="yes")continue
            val (positive,question)=example
            if(positive)missed++
            // Unit vectors reproduce both recorded similarities without loading a model.
            fun vector(value:Float)=floatArrayOf(value,kotlin.math.sqrt(1f-value*value))
            val flow=WorkflowEngine<LiveSuggestion>({1L},{day},{SessionScope("lab",Mode.LIVE)},
                LiveHarness.policy(LiveSkill.defaults,true))
            val agent=LiveMemoryAgent({Cards()},{MemoryShelf(emptyList(),emptySet())}){
                SentenceEncoder { phrase->when(phrase) {
                    in LiveIntent.positive->vector(row[5].toFloat())
                    in LiveIntent.negative->vector(row[6].toFloat())
                    else->floatArrayOf(1f,0f)
                } }
            }
            // Keep the 1.7 opportunity set fixed. In 1.8 these may succeed automatically.
            val first=flow.begin(Utterance(1L,question))!!
            val auto=agent.dispatch(flow,first,day,1L)
            if(auto.trace.calls!=0){
                assertTrue("Unexpected read for negative case $index",positive)
                assertEquals(1,auto.trace.calls)
                recovered++
            }
            flow.clear()
            // Without BGE we must retain one manual fallback even for a newly rescued case.
            val turn=flow.begin(Utterance(2L,question))!!
            val result=agent.dispatch(flow,turn,day,1L,routing=RoutingContext(semantic=false))
            assertEquals(Outcome.NO_MATCH,result.trace.outcome)
            assertEquals(0,result.trace.calls)
            val option=SpokenIntent.localOption(question)
            if(option!=null){
                assertTrue("Unexpected offer for negative case $index",positive)
                val click=flow.requestLocal(turn)!!
                val lookup=agent.dispatch(flow,click.turn,day,1L,manual=click)
                assertEquals(option.id,lookup.trace.skill)
                assertEquals(1,lookup.trace.calls)
                assertEquals(Outcome.EMPTY,lookup.trace.outcome)
                assertNull(flow.requestLocal(click.turn))
                assisted++
            }
            assertEquals(0,flow.stats.issued)
            flow.close()
        }
        assertEquals(9,missed)
        assertEquals(7,assisted)
        assertTrue(recovered>=5)
    }
}
