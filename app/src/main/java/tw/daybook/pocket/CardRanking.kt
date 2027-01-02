package tw.daybook.pocket

import java.time.LocalDate

/** A small Taiwanese vocabulary on the search copy only. The actual excerpt is never rewritten. */
internal object CardRanking {
    private val aliases=listOf(
        Regex("腳踏車|自行車|單車") to "單車", Regex("筆記型電腦|筆記本電腦|筆電") to "筆電",
        Regex("照相機|相機") to "相機", Regex("便當盒|飯盒") to "飯盒",
        Regex("行動電話|手機") to "手機", Regex("慢跑|跑步") to "跑步",
        Regex("登山|爬山") to "爬山", Regex("騎單車") to "單車"
    )
    private val filler=Regex("我?想不起來?|記不太起來|記不起來|記不清楚?|記不得|不記得|忘了|忘記|想知道|想回想|請問|幫我|查一下|找一下|長期記憶|記憶卡|記得|一時|有點|突然|自己|本人|最?喜歡|最愛|平常|平時|通常|習慣|偏好|慣用|最?常[用去吃喝帶穿聽買騎選搭點]|愛[吃喝聽看]|什麼|哪[一個]?種|哪一?[台個張款家]|幾個|顏色|牌子|品牌|喜好|[我的是嗎呢啊了]")
    private val verb=Regex("^(?:都|也|最|會|用|帶|選|愛|吃|喝|看|去|買|聽|要|有|好奇|改查|換查|查|找|提醒)+")
    private val negative=Regex("不再|不喜歡|不愛|討厭|取消了|已取消|不是我|我不[吃喝用騎帶穿買]")
    private val weak=setOf("知道","以前","之前","常用","習慣","慣用","平時","最常","自己","喜歡","其他","原本","有點","最好","還有","目前","那個","當時","日常","東西","口味")

    private fun canonical(text:String):String=aliases.fold(LiveIntent.normalize(text)) { s,(pattern,word)->
        pattern.replace(s,word)
    }
    fun focus(text:String)=filler.replace(canonical(text),"").replaceFirst(verb,"").trim()
    private fun terms(text:String)=NoteSearch.anchors(text)-weak

    /** Names are the user's own confirmed words in this question. One is enough to name the topic. */
    fun rank(rows:List<Confirmed>,query:String,day:LocalDate,reminder:Boolean=false,
             names:List<String> = emptyList()):List<Confirmed> {
        val subject=focus(query.takeLast(160))
        val anchors=terms(subject)
        if(anchors.isEmpty())return emptyList()
        // Source eligibility precedes text processing. A recently added card only breaks a tie.
        val eligible=rows.filter { it.privacy==Privacy.NORMAL && it.shareable(day) }
        val matches=eligible.mapNotNull { card->
            val body=canonical(card.body)
            if(negative.containsMatchIn(body) || LiveIntent.protectedText(card.body,body))return@mapNotNull null
            val whole=subject in body
            val named=names.any {it in query && it in body}
            val shared=anchors.intersect(terms(body))
            if(!named && shared.isEmpty() || reminder && !whole)return@mapNotNull null
            if(!whole && !named && shared.size*3<anchors.size)return@mapNotNull null
            Triple(card,(if(whole)100_000 else 0)+(if(named)50_000 else 0),shared)
        }
        val frequency=matches.flatMap {it.third}.groupingBy {it}.eachCount()
        return matches.sortedByDescending { (_,topic,matched)->
            topic + matched.sumOf { 1000 + 500/frequency.getValue(it) }
        }.take(3).map {it.first}
    }
}
