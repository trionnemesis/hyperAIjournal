package tw.daybook.pocket

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

/** Bind the 1.8 numeric receipt to the exact synthetic text, including the order of the distractors. */
class IntelligenceReceiptTest {
    private val rows=checkNotNull(javaClass.getResourceAsStream("/intelligence-180.txt"))
        .bufferedReader().use{ it.readLines() }.filterNot{it.startsWith('#')}

    @Test fun freezeTheOralPromptsAndRankingPools() {
        val corpus=with(IntelligenceCases) {
            buildList {
                add(date.toString())
                spoken.forEach{(positive,q)->add("$positive $q")}
                cards.forEach{add((listOf(it.query,it.expected.toString())+it.candidates).joinToString("|"))}
                notes.forEach{(summary,plan)->add("$summary|$plan")}
                diaries.forEach{add("${it.topic}|${it.age}|${it.plan}|${it.expected}")}
                addAll(prompts)
                addAll(quiet)
            }.joinToString("\n")
        }
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(corpus.toByteArray(Charsets.UTF_8))
        assertEquals("54b839f4a5fc4db7e22e7f7b3b38da3ac3ba8a2a2f8b8f2893d69aaa6a5155df",
            java.util.HexFormat.of().formatHex(digest))
    }

    @Test fun replayAllSignalsOnTheRealMobileAdapter()=runBlocking {
        val cases=IntelligenceCases.all
        assertEquals(120,cases.size)
        assertEquals(cases.size,cases.map{it.second}.distinct().size)
        for((i,example) in cases.withIndex()){
            val (label,words)=example
            val row=rows[i].split(' ')
            assertEquals("I",row[0])
            assertEquals(i,row[1].toInt())
            assertEquals(label,row[2]=="1")
            val score=IntentScore(row[3].toFloat(),row[4].toFloat())
            val old=LiveIntent.inspect(words,null)
            val prior=MemoryRecovery.route(old.signal,RoutingContext(),LiveIntent.personalCue(old.normalized)){score}
            assertEquals("prior grammar $i",row[5],old.signal.name)
            assertEquals("prior decision $i",row[6]=="1",prior.maySearch)
            val frame=SpokenIntent.inspect(words,null)
            assertEquals("grammar $i",row[7],frame.input.signal.name)
            assertEquals("cue $i",row[8],frame.cue.name)
            val current=SemanticRouter.route(frame.input.signal,RoutingContext(),frame.cue){score}
            assertEquals("route $i",row[9],current.name)
            assertEquals("result $i",row[10]=="1",current.maySearch)
            if(current.maySearch)assertNotNull(frame.input.request)
        }
    }

    @Test fun previouslyAssistedRequestsNowRouteWithoutATap(){
        val assisted=Challenge170.cases.withIndex().filter { (index,pair)->
            pair.first && rows[40+index].split(' ')[6]=="0" && LiveIntent.localOption(pair.second)!=null
        }
        assertEquals(7,assisted.size)
        assertTrue(assisted.all{rows[40+it.index].split(' ')[10]=="1"})
    }

    @Test fun actualEligibleCardsHaveExactlyTheRecordedOrder(){
        val date=IntelligenceCases.date
        for((i,case) in IntelligenceCases.cards.withIndex()){
            val r=rows[120+i].split(' ')
            val cards=IntelligenceSources.cards(case)
            val candidates=Adaptive.recommend(cards.rows,case.query,date)
            assertEquals("R",r[0])
            assertEquals(i,r[1].toInt())
            assertEquals(case.expected ?: -1,r[2].toInt())
            assertTrue(candidates.all{it.privacy==Privacy.NORMAL && it.shareable(date) && it.body in case.candidates})
            val ids=candidates.joinToString(","){case.candidates.indexOf(it.body).toString()}.ifEmpty{"-"}
            assertEquals("rank $i",r[4],ids)
        }
        for((i,case) in IntelligenceCases.diaries.withIndex()){
            val r=rows[120+IntelligenceCases.cards.size+i].split(' ')
            assertEquals(case.expected ?: -1,r[2].toInt())
            for(id in r[4].split(',').filter{it!="-"}){
                assertTrue(id.toInt() in IntelligenceCases.notes.indices)
                case.age?.let{ assertEquals(it,id.toInt()) }
            }
        }
    }
}
