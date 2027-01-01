package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StreamAnswerTest {
    private val day=LocalDate.of(2027,1,1)
    private fun note(ago:Long,summary:String,plan:String=""):MemoryNote {
        val e=Entry(day.minusDays(ago).atTime(9,0),Origin.TEXT,"私有附加原文")
        return MemoryNote.parse(e.filename,e.markdown(Draft(summary,plan),true))!!
    }
    private val a=note(3,"沒有去游泳，改在家裡讀書。","去買運動鞋。")
    private val b=note(2,"到操場跑了三圈，然後散步。")
    private fun hit(n:MemoryNote)=RecallHit(n,n.summary,false,.71f,false,false,.71f)
    private val results=Retrieval(listOf(hit(a),hit(b)),IndexMode.HYBRID)
    private suspend fun watch(vararg tokens:String,after:suspend(RecallTurn)->Unit={}):RecallTurn =
        RecallAgent.stream("運動有什麼改變",day,null,{_,_->results},after){_,out->
            tokens.forEach {out(it)}
            tokens.joinToString("")
        }

    @Test fun noPartialWordAndWholeNegationBeforeNextChunk()=runBlocking {
        val updates=mutableListOf<RecallTurn>()
        val turn=RecallAgent.stream("運動有什麼改變",day,null,{_,_->results},{updates.add(it)}){_,out->
            out("1");out("｜去游");out("泳")
            assertTrue(updates.isEmpty())
            out("\r\n2|到操")
            assertEquals(a.summary,updates.single().answers.single().quote)
            out("場跑了三圈。")
            assertEquals(1,updates.size)
            "1｜去游泳\r\n2|到操場跑了三圈。"
        }
        assertTrue(turn.fromModel && !turn.direct)
        assertEquals(listOf(1,2),updates.map{it.answers.size})
        assertEquals(turn.answers,updates.last().answers)
        assertEquals(1,turn.calls)
    }

    @Test fun chunksCanSplitAtEveryCharacterAndAcrossLineBoundaries()=runBlocking {
        val text="2|到操場跑了三圈\n1|在家裡讀書\n"
        for(k in 0..text.length){
            val events=mutableListOf<String>()
            val result=watch(text.take(k),text.drop(k)){events.add(it.answers.last().quote)}
            assertEquals(listOf(b.summary,a.summary),events)
            assertEquals(events,result.answers.map{it.quote})
        }
    }

    @Test fun noSourceNoAudioAndRetryOnlyInsideScope()=runBlocking {
        for(s in listOf("0","", "1|去火星", "7|去游泳", "1|私有附加原文","1|去買運動鞋","1|<b>","1|跑步|x","查|洩漏私密")){
            val events=mutableListOf<RecallTurn>()
            val result=watch(s){events.add(it)}
            assertTrue(s,events.isEmpty() && !result.fromModel)
            assertTrue(result.calls<=2 && result.passes<=2)
        }
        val nothing=RecallAgent.stream("今天的運動",day,null,{_,_->results},{fail("outside scope")}){_,_->error("model ran")}
        assertEquals(0,nothing.calls)
    }

    @Test fun malformedSuffixNeverSpeaksOrSilentlyChangesCommittedAnswer(){
        for(s in listOf("1|家裡讀書","2|偽造資料","0","查|運動")){
            val emitted=mutableListOf<RecallTurn>()
            assertThrows(InvalidStream::class.java){
                runBlocking{watch("1|去游泳\n",s){emitted.add(it)}}
            }
            assertEquals(a.summary,emitted.single().answers.single().quote)
        }
    }

    @Test fun unrelatedWeakSimilaritiesNeedIndependentSupport()=runBlocking{
        val low=Retrieval(listOf(hit(a).copy(similarity=.42f)),IndexMode.HYBRID)
        var n=0
        val answer=RecallAgent.stream("國外渡假",day,null,{_,_->low},{fail("should abstain")}){_,out->
            n++
            out("0")
            "0"
        }
        assertTrue(answer.answers.isEmpty())
        assertEquals(1,n)
        var calls=0
        val valid=RecallAgent.stream("室內閱讀",day,null,{_,_->low},{assertEquals(a,it.answers.single().hit.note)}){_,out->
            (if(++calls==1)"1" else "1|在家裡讀書").also {out(it)}
        }
        assertEquals(2,calls)
        assertEquals(a,valid.answers.single().hit.note)
        assertEquals(2,valid.calls)
    }

    @Test fun askingToCompareTwoOccurrencesNeedsTwoPlausibleSources()=runBlocking {
        val data=Retrieval(listOf(hit(a).copy(similarity=.425f),hit(b).copy(similarity=.390f)),IndexMode.HYBRID)
        for(list in listOf(data,results.copy(hits=listOf(hit(b))))){
            val answer=RecallAgent.stream("兩次通勤的時間有什麼不同",day,null,{_,_->list},{fail("weak comparison")}){_,_->error("cannot compare")}
            assertTrue(answer.answers.isEmpty() && answer.calls==0)
        }
    }

    @Test fun weakSingleMatchCannotSupportATrend()=runBlocking {
        val low=Retrieval(listOf(hit(a).copy(similarity=.412f),hit(b).copy(similarity=.364f)),IndexMode.HYBRID)
        for(q in listOf("我出國滑雪的距離有什麼變化","以前和最近的通勤時間差別","旅遊費用的趨勢")){
            val answer=RecallAgent.stream(q,day,null,{_,_->low},{fail("weak trend")}){_,_->error("no standalone inference")}
            assertTrue(answer.answers.isEmpty() && answer.calls==0)
        }
    }

    @Test fun cancellationAndSourceFailureAreNotRetriedOrRelabeled(){
        assertThrows(CancellationException::class.java){
            runBlocking{watch("1|去游泳\n"){throw CancellationException()}}
        }
        assertThrows(SecurityException::class.java){
            runBlocking{watch("1|去游泳\n"){throw SecurityException()}}
        }
    }

    @Test fun neverDeliverTruncatedOrDivergentResponses(){
        assertThrows(InvalidStream::class.java){
            runBlocking{RecallAgent.stream("運動",day,null,{_,_->results},{}){_,out->
                out("1|去游泳\n");"2|到操場跑了三圈"
            }}
        }
    }

    @Test fun noInventedLeadInOrLostDates()=runBlocking<Unit> {
        val turn=watch("1|去游泳\n2|到操場跑了三圈")
        val parts=SpokenParts.forTurn(turn)
        assertTrue(parts.first().text.startsWith(a.summary.trimEnd('。')))
        val speech=parts.joinToString(""){it.text}
        for(n in listOf(a,b)){
            assertTrue(n.summary in speech && n.day.toString() in speech)
        }
        assertEquals(listOf(0,1),parts.map {it.index}.distinct())
        assertTrue(parts.size>=2)
        val forged=turn.copy(answers=listOf(Citation(hit(a),"去游泳")))
        assertThrows(IllegalArgumentException::class.java){ SpokenParts.forTurn(forged) }
    }

    @Test fun distinguishPlansAndKeepCorrectionsInTheSameUtterance()=runBlocking {
        val plan=hit(a).copy(plan=true,passage=a.plan)
        val intent=RecallTurn("下一步",RecallQuery("",null,day,planOnly=true),
            listOf(Citation(plan,a.plan)),true,1,1,"")
        val spoken=SpokenParts.forTurn(intent)
        assertTrue(spoken.first().text.startsWith("當時的計畫是，"))
        assertEquals("記於${a.day}。",spoken.last().text)
        assertThrows(IllegalArgumentException::class.java){
            SpokenParts.forTurn(intent.copy(query=intent.query.copy(planOnly=false)))
        }
        val n=note(1,"原本決定早上去操場跑步，但是下雨所以取消，並沒有出門。")
        val value=intent.copy(query=RecallQuery("跑步",null,day),answers=listOf(Citation(hit(n),n.summary)))
        assertEquals(n.summary,SpokenParts.forTurn(value).first().text)
        val longNote=note(1,"今天早上去操場跑步，然後和朋友在河邊聊天。")
        val parts=SpokenParts.forTurn(value.copy(answers=listOf(Citation(hit(longNote),longNote.summary))))
        assertEquals(3,parts.size)
        assertEquals(longNote.summary,parts.take(2).joinToString(""){it.text})
    }

    @Test fun excessiveOrDanglingDataCannotOpenANewRow(){
        assertThrows(InvalidStream::class.java){runBlocking{watch("字".repeat(4097))}}
        val shown=mutableListOf<RecallTurn>()
        assertThrows(InvalidStream::class.java){runBlocking{watch("1|在家裡讀書\n","2|"){shown.add(it)}}}
        assertEquals(listOf(a.summary),shown.flatMap{it.answers}.map{it.quote})
    }

    @Test fun speechMarginsDoNotRemoveSoftConsonantsOrInteriorPauses(){
        val dry=ShortArray(44100){i->when(i){
            in 13230..15500 -> 140
            in 15501..21600 -> 2400
            in 26000..30999 -> -2400
            else-> 12
        }.toShort()}
        val unchanged=dry.copyOfRange(13230,31000)
        val speech=VoiceOnset.tighten(dry)
        assertTrue(speech.size in 26000 until dry.size)
        val from=speech.indexOfFirst {it.toInt()==140}
        assertTrue(from>=4410)
        assertArrayEquals(unchanged,speech.copyOfRange(from,from+unchanged.size))
        assertTrue(VoiceOnset.frame(speech)>0)
        assertTrue(dry.all {it.toInt()==0})
        val continuous=ShortArray(24000){750}
        assertSame(continuous,VoiceOnset.tighten(continuous))
    }

    @Test fun ignoresSilenceAndIsolatedPeaksAndWaitsForAudibleFrames(){
        val samples=ShortArray(44100)
        samples[10]=30000
        assertEquals(-1,VoiceOnset.frame(samples))
        for(i in 4410 until 9000)samples[i]=if(i%2==0)1400 else -1400
        val k=VoiceOnset.frame(samples)
        assertTrue(k in 4410..5292)
        assertTrue(VoiceOnset.frame(ShortArray(4))<0)
    }
}
