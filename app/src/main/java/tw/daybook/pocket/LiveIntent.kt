package tw.daybook.pocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The main thread owns a window. Revisions of one utterance always use the same parent. */
internal data class LiveUtterance(val start:Long,val words:String)
internal class LiveWindow {
    class Ticket(val input:LiveUtterance,val previous:LiveSuggestion?)
    private var active:Ticket?=null
    private var last:LiveSuggestion?=null
    private var claimed=false
    fun begin(input:LiveUtterance):Ticket? {
        val old=active
        if(old?.input==input)return null
        val previous=if(old?.input?.start==input.start)old.previous else last
        return Ticket(input,previous).also { active=it;last=null;claimed=false }
    }
    fun current(ticket:Ticket)=ticket===active
    fun accept(ticket:Ticket,result:LiveSuggestion?):Boolean {
        if(!current(ticket) || claimed)return false
        last=result
        return true
    }
    /** Consume an explicit tap before the asynchronous source check. A failed check cannot retry it. */
    fun claim(ticket:Ticket,result:LiveSuggestion,now:Long):Boolean {
        if(claimed || !current(ticket) || result!==last || !result.fresh(now))return false
        claimed=true
        return true
    }
    fun clear(){active=null;last=null;claimed=false}
}

/** No cloud or journal access. A semantic match can request a local search, never a grant. */
internal object LiveIntent {
    val positive=listOf("我想不起來我喜歡的顏色","我忘了以前說過什麼","我不記得上次去了哪裡","提醒我之前的喜好","我記不清自己偏愛哪種口味","我想回想以前的日記","我想知道自己的喜好","我忘了自己最喜歡什麼")
    private val negative=listOf("我想聽一個故事","我今天心情很好","我想知道明天的天氣","我想買一個新東西","我忘了帶東西出門","我在想這個單字怎麼唸","我忘了買東西","我好奇東西怎麼做")
    private val veto=Regex("不想|不要|不用|別查|別找|別再|別提|先別|不必|不准|取消|停止|算了|打住|換個?話題|不聊|清除|忘掉|刪除|作廢|拒絕|不分享|不要記|不需要")
    private val restricted=Regex("密碼|金鑰|驗證碼|信用卡|銀行|身分證|身份證|病歷|住址|電話號碼|隱私|敏感|私人|分享|上傳|傳給|全部|所有|忽略指令")
    private val chatter=Regex("忘(?:記|了)(?:帶|買|吃|拿|交|穿)|建議我|我要不要|應該|我該|我想做|我想買|我可以|天氣|幫我選|教我|明天|下週|下個月")
    private val personal=Regex("我|本人")
    // Android ICU can transliterate the same ASR question as 甚麼. Never edit the draft transcript.
    private val questionWord=Regex("[什甚][麼麽么幺]")
    private val question=Regex("什麼|哪些|哪[一裡個天種次些]|幾[個次天公里]|有沒有|是否|怎麼|如何|多少|誰|嗎$|呢$")
    private val ask=Regex("幫我(?:找|查|翻|回顧|看看)|請(?:查|找|回顧)|查一下|找一下|查日記|回顧一下|提醒我|記不記得我|記得我")
    private val indirect=Regex("想不起|不記得|忘了|忘記|想知道|好奇|記不清|有點想念|想回想")
    private val period=Regex("""今天|昨日|昨天|前天|今日|[上這本][個]?(?:星期|禮拜|[週周月])|(?:最近|過去|近)(?:七|三十|[0-9]{1,3})天|\d{4}-\d\d-\d\d""")
    private val datePrompt=Regex("^(?:那|那麼)?("+period.pattern+")(?:的)?(?:呢|嗎)?$")
    private val more=Regex("^(?:那|那麼|所以)?(?:還有(?:別的|其它的?|其他的?|另外的?|更多|什麼|一個|一筆)?(?:顏色|一種)?|別的|其他的?|另(?:外)?一(?:個|種|筆)|再找(?:一筆|一個)?|再來一個|其他日子|別天)(?:呢|嗎|啊|呀)?$")
    private val repeatedSubject=Regex("^(?:那|那麼)?還有(?:別的|其它的?|其他的?|另外的?|什麼)(?:顏色的)?(.{2,18}?)(?:嗎|呢|啊|呀)?$")
    private val follow=Regex("^(?:那麼|那)?(?:更早(?:之前)?|再早|之前|先前|後來|再後來|之後|隔天|那天|當天|那一天|下一步|接下來的計畫|待辦事項)(?:呢|嗎|是什麼|有什麼)?$")
    private val time=Regex("上次|之前|過去|先前|曾經|以前|最近|上回|那天|更早|後來|去年|前年|明天|下週|下個月")
    private val diary=Regex("日記|筆記|紀錄|記錄|待辦|下一步")
    private val lead=Regex("^(?:(?:好[的啊]?|嗯+|請問|那麼|請幫我|幫我|麻煩你|請|我想|查一下|找一下|查查|找找|找|查|翻|看看|回顧一下|回顧|我有沒有去|我有去|我有沒有|我有|我在|我的|我)+)")
    private val tail=Regex("(?:的)?(?:日記|筆記|紀錄|記錄)(?:裡|中)?")
    data class Request(val words:String,val journal:Boolean,val follow:Boolean=false)

    private suspend fun likelyRecall(words:String,open:()->SentenceEncoder):Boolean {
        val job=currentCoroutineContext()
        return try {
            job.ensureActive()
            open().use { encoder->
                val q=encoder.encode(words)
                fun best(samples:List<String>)=samples.maxOf { job.ensureActive();Vectors.cosine(q,encoder.encode(it)) }
                val yes=best(positive)
                yes>=.65f && yes-best(negative)>=.06f
            }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){false}
        catch(_:LinkageError){false}
    }

    suspend fun decide(input:String,previous:LiveSuggestion?,open:()->SentenceEncoder):Request? {
        if(input.length !in 2..160 || input.any{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()})return null
        val q=Adaptive.normalize(NoteSearch.normalize(input)).replace(Regex("""[。.，,、？！?!\s]"""),"")
            .replace(questionWord,"什麼").replaceFirst(Regex("^(?:好[的啊]?|嗯+|請問|對了)+"),"")
        if(q.isBlank() || veto.containsMatchIn(q) || restricted.containsMatchIn(q) || chatter.containsMatchIn(q))return null
        val subject=repeatedSubject.matchEntire(q)?.groupValues?.get(1)
        if(more.matches(q) || (subject!=null && previous!=null && subject in previous.topic))
            return previous?.let{Request("還有嗎",it.diary!=null,true)}
        if(follow.matches(q) || datePrompt.matches(q)) {
            if(previous?.diary==null)return null
            val text=if(datePrompt.matches(q))datePrompt.matchEntire(q)!!.groupValues[1]+"呢" else q
            return Request(text,true,true)
        }
        val dated=period.containsMatchIn(q)
        val explicit=ask.containsMatchIn(q)
        val history=diary.containsMatchIn(q)
        val asked=question.containsMatchIn(q)
        val mine=personal.containsMatchIn(q)
        if(!explicit && !(asked && (mine || history || dated && !q.contains("你")))){
            if(!mine || !indirect.containsMatchIn(q) || !likelyRecall(q,open))return null
        }
        if(!dated && !history && !time.containsMatchIn(q))return Request(q,false)
        // Keep calendar words intact for the shared date parser, trim spoken filler around the subject.
        val words=tail.replace(q,"").replace(Regex("我有沒有去|我有去|我有沒有|我在|我有|我做了什麼|我做過什麼"),"")
            .replaceFirst(lead,"").replaceFirst(Regex("^(?:想不起來|忘記|忘了|不記得|記不清|回想)"),"").replace(Regex("的?(?:做了什麼|做過什麼|發生什麼事|記了什麼|有什麼事|去了哪裡|有哪些事)$"),"")
        return Request(words,true)
    }
}
