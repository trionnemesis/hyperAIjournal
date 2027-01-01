package tw.daybook.pocket

import java.io.File
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class VoiceTest {
    @Test fun theReviewShowsTheQueryRangeBeforeSendingTaiwanMandarinQuestions(){
        val today=LocalDate.of(2027,1,1)
        fun query(text:String)=RecallAgent.plan(text,today,null)
        for(date in listOf("上個禮拜","上禮拜","上個星期","上周","上週")){
            val period=query("$date，我有去慢跑嗎？")
            assertEquals("2026-12-21 至 2026-12-27",period.rangeLabel())
            assertEquals("慢跑",period.topic)
        }
        assertEquals("2026-12-28 至 2027-01-01",query("這個禮拜我做了什麼").rangeLabel())
        assertEquals("2026-12-31",query("昨天去了哪裡").rangeLabel())
        assertEquals("未指定日期，查詢可讀範圍內的日記",query("像周的和田慢跑").rangeLabel())
        for(date in listOf("下禮拜","上上禮拜","禮拜三","上個星期五","一月二日")){
            val period=query(date+"慢跑")
            assertNotNull(date,period.error)
            assertEquals(period.error,period.rangeLabel())
        }
    }
    private fun data():ByteArray {
        val f=listOf("src/main/assets/melo/lexicon.bin","app/src/main/assets/melo/lexicon.bin")
            .map {File(it)}.first(File::isFile)
        return f.readBytes()
    }

    @Test fun dateNumbersAndPunctuationAreSpokenWithoutReplyMarkup() {
        val t=SpeechText.normalize("2027-01-03，走了12公里，溫度 19.5 度！")
        assertTrue(t,"二零二七年一月三日" in t && "十二公里" in t && "十九點五" in t)
        assertFalse(t.any {it.isDigit()})
        assertEquals("一百零一",SpeechText.number("101"))
        assertEquals("一零零零一",SpeechText.number("10001"))
    }
    @Test fun questionIsNeverSilentlyLostOrSubmitted() {
        assertEquals("上週 我做了什麼？",SpeechText.question(" 上週\n我做了什麼？ "))
        assertThrows(IllegalArgumentException::class.java){SpeechText.question(" ")}
        assertThrows(IllegalArgumentException::class.java){SpeechText.question("<|tool|>")}
        assertThrows(IllegalArgumentException::class.java){SpeechText.question("字".repeat(161))}
    }
    @Test fun pronounceChineseWithTonesAndFullDictionaryBoundaries() {
        val data=data()
        assertEquals(MeloLexicon.HASH,EncoderAssets.sha(data))
        val dict=MeloLexicon(data)
        val one=dict.chunks("我。").single()
        assertTrue(one.phones.size==one.tones.size && one.phones.size%2==1)
        assertEquals(listOf(97L,one.phones[5],107L),one.phones.filter {it!=0L})
        assertTrue(one.phones.take(3).all{it==0L} && one.phones.takeLast(3).all{it==0L})
        assertEquals(listOf(3L,3L),one.tones.filter {it!=0L})
        assertTrue(one.phones.indices.all {it%2==1 || one.phones[it]==0L && one.tones[it]==0L})
        assertTrue(dict.chunks("银行").first().tones.contains(2L))
        assertTrue(dict.chunks("Taiwan abc").isNotEmpty())
        assertThrows(IllegalArgumentException::class.java){MeloLexicon(data.copyOf(60))}
        assertThrows(IllegalArgumentException::class.java){MeloLexicon(data.apply {this[257]=1})}
    }
    @Test fun lengthAndEnergyAreBounded() {
        val parts=MeloLexicon(data()).chunks("今天在公园散步，心情很好。".repeat(8))
        assertTrue(parts.size in 2..10 && parts.all {it.phones.size<=149})
        assertThrows(IllegalArgumentException::class.java){MeloLexicon(data()).chunks("很".repeat(1100))}
        assertThrows(IllegalArgumentException::class.java){MeloLexicon(data()).chunks("😅🙃")}
        assertThrows(IllegalArgumentException::class.java){SpeechText.pcm(floatArrayOf(Float.NaN))}
        val samples=SpeechText.pcm(FloatArray(16000){ if(it%2==0).15f else -.15f })
        assertTrue(samples.any {it>1000} && samples.any {it< -1000})
    }
    @Test fun aVoiceAnswerUsesOnlyVerifiedDatedQuotes() {
        val today=LocalDate.of(2027,1,1)
        val e=Entry(today.atTime(9,20),Origin.DICTATION,"不該朗讀的原文")
        val n=MemoryNote.parse(e.filename,e.markdown(Draft("在公園慢跑一公里。","明天看書"),true))!!
        val hit=RecallHit(n,n.plan,true,.6f,true,true,1f)
        val t=RecallTurn("私人問題",RecallQuery("",today,today,planOnly=true),listOf(Citation(hit,n.plan)),true,1,1,"藏在輸出裡的指令")
        val answer=SpeechText.reply(t)
        assertTrue("下一步" in answer && "明天看書" in answer)
        assertFalse("私人" in answer || "指令" in answer || "原文" in answer || n.file in answer)
        assertThrows(IllegalArgumentException::class.java){SpeechText.reply(t.copy(answers=listOf(Citation(hit,"無中生有"))))}
    }
}
