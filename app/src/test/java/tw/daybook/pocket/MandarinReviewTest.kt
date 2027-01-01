package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import java.time.LocalDate

class MandarinReviewTest {
    private fun file(name:String)=listOf("src/main/assets/","app/src/main/assets/").map {File(it+name)}.first(File::isFile)
    // Only the local JVM fake substitutes for Android ICU. The pronunciations come from the packaged binary.
    private val lex=MeloLexicon(file("melo/lexicon.bin").readBytes())
    private val review=MandarinReview(lex){value->
        val mapping="鷺鷥絲隻貓堤書館健動騎車風園記錄買場課運廣場鳥畫" zip "鹭鸶丝只猫堤书馆健动骑车风园记录买场课运广场鸟画"
        value.map {mapping.toMap()[it] ?: it}.joinToString("")
    }
    @Test fun keepOriginalAndMakeConservativeContextVisible(){
        val a=review.check("今天傍晚我去河邊散步看見兩只白露絲")
        assertEquals("今天傍晚我去河邊散步看見兩只白露絲",a.original)
        assertEquals("今天傍晚我去河邊散步看見兩隻白鷺鷥",a.draft)
        assertTrue(a.changed)
        assertEquals("我在河堤慢跑三公里",review.check("我在河迪曼跑三公里").draft)
        assertEquals("上週末有去公園散步嗎",review.check("上周末有去公元散步嗎").draft)
        assertEquals("上個星期我有去慢跑嗎",review.check("上個星期我有去曼跑嗎").draft)
        assertEquals("兩隻貓",review.check("兩只貓").draft)
    }
    @Test fun repeatedTermsNeedLocalEvidenceForEachOccurrence(){
        val s="傍晚沿著河堤慢跑四公里流汗後回家，昨天我在河迪曼跑三公里"
        assertEquals(s.replace("河迪曼跑","河堤慢跑"),review.check(s).draft)
        val far="朋友去公園散步，接下來大家吃飯然後和朋友提到公元"
        val boundary="今天慢跑。河迪去上課"
        val spaced="河迪去上課，今天慢跑"
        for(text in listOf(far,boundary,spaced))assertEquals(text,review.check(text).draft)
        assertEquals("沿著河堤跑步，騎車經過河堤",review.check("沿著河迪跑步，騎車經過河迪").draft)
    }
    @Test fun doNotGuessNamesDatesOrDecisions(){
        for(original in listOf("她的名字叫白露絲","河邊的朋友叫白露絲","她叫白露絲在濕地看水鳥","白露絲",
            "公元二〇一九年","曼跑","周先生","上周先生的課","今天只買了一張票",
            "我沒有去慢跑","12 月 3 日去了公園","我不打算改名字","日記裡的帳單","我今天只看到兩個人")){
            assertEquals(original,original,review.check(original).draft)
        }
    }
    @Test fun localPhraseOnlySuggestsOneMatchingWordAndDoesNotReplaceSource(){
        val today=LocalDate.of(2027,1,1)
        fun note(day:Long,body:String,plan:String=""):MemoryNote{
            val entry=Entry(today.minusDays(day).atTime(8,1),Origin.TEXT,"光明碼頭")
            return requireNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft(body,plan),true)))
        }
        val raw="昨天去了光名書店"
        val query=RecallAgent.plan(raw,today,null)
        val items=listOf(note(1,"買了一本書，在 #光明書店。"),note(2,"光名書店在街口。"))
        val hint=review.suggest(raw,query,items)!!
        assertEquals("昨天去了光明書店",hint)
        assertEquals(raw,"昨天去了光名書店")
        assertNull(review.suggest(raw,query,items+note(1,"有光名書店。")))
        assertNull(review.suggest(raw,query,listOf(note(0,"光明書店。"),note(1,"今天看書。","光明書店"))))
        assertNull(review.suggest("昨天去了光名碼頭",query,items))
        assertNull(review.suggest(raw,query.copy(error="拒絕"),items))
    }
    @Test fun closeAcousticRunnerUpCanOnlyAppearAsAnOption(){
        val decoder=ByteCtc(file("zipformer/tokens.txt").readBytes())
        fun scores(delta:Float)=FloatBuffer.wrap(FloatArray(2000){i->when(i){
            297,1375->0f;1955->-delta; else->-18f
        }})
        val raw=decoder.decode(scores(.6f),2)
        assertEquals("白路",raw)
        val list=decoder.nearby(scores(.6f),2)
        assertEquals(listOf("白露"),list)
        val result=review.check(raw,list)
        assertEquals("白路",result.draft)
        assertEquals(list,result.options)
        assertTrue(decoder.nearby(scores(2f),2).isEmpty())
        assertTrue(review.check("白路",listOf("白鹿鹿","白鳥","白白","不路","白路")).options.isEmpty())
        assertTrue(review.check("明天的路",listOf("名天的路")).options.isEmpty())
        assertTrue(review.check("白路先生",listOf("白露先生")).options.isEmpty())
        assertTrue(review.check("沒有去",listOf("沒有娶")).options.isEmpty())
    }
    @Test fun invalidByteCanOnlyUseOneCloseScoringWholeAlternative(){
        val decoder=ByteCtc(file("zipformer/tokens.txt").readBytes())
        fun frame(gap:Float)=FloatBuffer.wrap(FloatArray(3000){i->when(i){5,1000,2014->0f;3->-gap;else->-20f}})
        assertThrows(ByteCtc.Incomplete::class.java){decoder.decode(frame(1f),3)}
        assertEquals("的我",decoder.recover(frame(1f),3))
        assertThrows(ByteCtc.Incomplete::class.java){decoder.recover(frame(12f),3)}
        assertThrows(IllegalArgumentException::class.java){decoder.recover(frame(1f).put(5,Float.NaN),3)}
    }
}
