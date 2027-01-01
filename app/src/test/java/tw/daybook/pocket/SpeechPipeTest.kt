package tw.daybook.pocket

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

class SpeechPipeTest {
    private val day=LocalDate.of(2026,12,31)
    private fun source(i:Long,text:String):Citation {
        val e=Entry(day.minusDays(i).atTime(9,0),Origin.TEXT,"附加內容")
        val n=MemoryNote.parse(e.filename,e.markdown(Draft(text,""),true))!!
        return Citation(RecallHit(n,text,false,.8f,false,false,.8f),text)
    }
    private val a=source(2,"昨晚睡不著。")
    private val b=source(1,"今晚提早上床。")
    private fun turn(vararg ids:Citation)=RecallTurn("睡眠改善",RecallQuery("睡眠",null,day),ids.toList(),true,1,1,"")
    private fun audio()=ShortArray(1024){700}

    @Test fun playsInOrderWhileGeneratorIsStillWorkingAndErasesAudio()=runBlocking{
        val firstPlay=CompletableDeferred<Unit>()
        val nextReady=CompletableDeferred<Unit>()
        val delivered=mutableListOf<Int>()
        val kept=CopyOnWriteArrayList<ShortArray>()
        val seen=CopyOnWriteArrayList<Int>()
        val result=withTimeout(5000){
            SpeechPipe.run({send->
                send(turn(a))
                firstPlay.await()
                send(turn(a,b))
                turn(a,b)
            },{}, {seen.add(it.answers.size)}, {body->
                audio().also {pcm->kept.add(pcm);if(body.contains("記於"))nextReady.complete(Unit)}
            }){read->
                while(true){
                    val packet=read() ?: break
                    try{
                        assertTrue(packet.samples[0].toInt()!=0)
                        delivered.add(packet.part.index)
                        if(delivered.size==1){firstPlay.complete(Unit);nextReady.await()}
                    }finally{packet.clear()}
                }
            }
        }
        assertEquals(2,result.answers.size)
        assertEquals(listOf(1,2),seen.toList())
        assertEquals(listOf(0,0,1,1),delivered)
        assertTrue(kept.all {pcm->pcm.all {it.toInt()==0}})
    }

    @Test fun noEvidenceNoAudioEvenOnDegradedAnswer()=runBlocking {
        for(t in listOf(turn(),turn(a).copy(fromModel=false))){
            val result=SpeechPipe.run({t},{},{},{error("synthesis not allowed")}){read->assertNull(read())}
            assertEquals(t,result)
        }
    }

    @Test fun explicitReplayRequiresSourceVerificationEvenWhenOriginalWasOnlyAnExtract()=runBlocking {
        val fallback=turn(a).copy(fromModel=false)
        var gates=0
        val said=mutableListOf<String>()
        val given=SpeechPipe.run({fallback},{assertSame(fallback,it);gates++},{},{audio()},
            promptedReplay=true){read->
            while(true){
                val packet=read() ?: break
                try{
                    assertTrue(gates>=said.size+2)
                    said.add(packet.part.text)
                }finally{packet.clear()}
            }
        }
        assertSame(fallback,given)
        assertEquals(listOf(a.quote,"記於${a.hit.note.day}。"),said)
        assertEquals(3,gates)
        val stale=runCatching {
            SpeechPipe.run({fallback},{throw SecurityException()},{},{error("must not synthesize")},
                promptedReplay=true){read->read()}
        }
        assertTrue(stale.exceptionOrNull() is SecurityException)
    }

    @Test fun freshGateImmediatelyBeforePlaybackBlocksRevokedEvidence(){
        val kept=CopyOnWriteArrayList<ShortArray>()
        assertThrows(SecurityException::class.java){
            runBlocking {
                withTimeout(3000){
                    SpeechPipe.run({turn(a)},{if(kept.isNotEmpty())throw SecurityException()},{},
                        {audio().also{kept.add(it)}}){read->read();fail("played after revocation")}
                }
            }
        }
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all {pcm->pcm.all {it.toInt()==0}})
    }

    @Test fun cannotReplaceAPublishedRow() {
        assertThrows(InvalidStream::class.java){
            runBlocking{
                SpeechPipe.run({send->send(turn(a));turn(b)},{},{},{audio()}){read->
                    while(true){val piece=read()?:break;piece.clear()}
                }
            }
        }
    }

    @Test fun cancellationOfPlaybackCancelsGeneratorAndErasesBufferedSamples()=runBlocking {
        val kept=CopyOnWriteArrayList<ShortArray>()
        val arrived=CompletableDeferred<Unit>()
        val stopped=CompletableDeferred<Unit>()
        withTimeout(3000){
            val active=launch {
                SpeechPipe.run({send->
                    try {send(turn(a,b));awaitCancellation()}
                    finally{stopped.complete(Unit)}
                },{},{},{audio().also {kept.add(it)}}){read->
                    val piece=requireNotNull(read())
                    try{arrived.complete(Unit);awaitCancellation()} finally{piece.clear()}
                }
            }
            arrived.await()
            active.cancelAndJoin()
            stopped.await()
        }
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all {pcm->pcm.all {it.toInt()==0}})
    }
}
