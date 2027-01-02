package tw.daybook.pocket

import tw.daybook.memory.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias LiveUtterance = tw.daybook.memory.Utterance

/** No cloud or journal access. A semantic match can request a local search, never a grant. */
internal object LiveIntent {
    val positive=listOf("我想不起來我喜歡的顏色","我忘了以前說過什麼","我不記得上次去了哪裡","提醒我之前的喜好","我記不清自己偏愛哪種口味","我想回想以前的日記","我想知道自己的喜好","我忘了自己最喜歡什麼")
    val negative=listOf("我想聽一個故事","我今天心情很好","我想知道明天的天氣","我想買一個新東西","我忘了帶東西出門","我在想這個單字怎麼唸","我忘了買東西","我好奇東西怎麼做")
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

    private val vague=Regex("^(?:(?:可以|請|能不能)?幫我(?:想想|想一下|回想(?:一下)?|查一下|看看|查查|找找)|我忘了|我想不起來|我剛剛說的|我剛才說的)?(?:[那這]件事(?:情)?|那個|之前那件事)(?:是什麼|怎麼樣了|呢|嗎|啊)?$")
    private val others=Regex("^(?:我想知道|我好奇|我想了解)(?:別人|其他人|大家|大眾|他們|她們)(?:都|通常|最|最常|一般)?(?:偏好|喜歡|愛|慣用)")
    fun outsideScope(normalized:String)=others.containsMatchIn(normalized)
    private val privatePattern=Regex("""api[\s_-]*key|sk-[a-z0-9_-]+|口令|身分證|身份证|密码|银行卡|密钥|验证码|电话|電話|地址|手機號碼|電郵|帳號|帳密|金鑰|卡號|病史|醫療|[0-9０-９]{6,}|@""",RegexOption.IGNORE_CASE)
    fun normalize(input:String)=Adaptive.normalize(NoteSearch.normalize(input)).replace(Regex("""[。.，,、？！?!\s]"""),"")
        .replace(questionWord,"什麼").replaceFirst(Regex("^(?:好[的啊]?|嗯+|請問|對了)+"),"")

    // Automatic suggestions and optional cloud classification have independent guardrails.
    fun protectedText(input:String,q:String=normalize(input)):Boolean {
        return q.isBlank() || restricted.containsMatchIn(q) || privatePattern.containsMatchIn(q) ||
            privatePattern.containsMatchIn(input)
    }

    fun unsafe(input:String,q:String)=veto.containsMatchIn(q) || outsideScope(q) || protectedText(input,q)

    // Additional evidence is deliberately narrower than the ordinary question grammar.
    private val selfMemory=Regex("^(?:我(?:想不起來?|不記得|記不清|忘了|忘記|想知道|想回想))(?:我|自己|本人)?(?:最愛|最?喜歡|偏好|慣用|愛[吃聽喝看]|(?:最?常|平常)(?:會)?[去吃聽看選點買用喝]|上[次回](?:寫|記)(?:下|過)).{2,48}$")
    private val general=Regex("別人|大家|他們|她們|其他人|同事|朋友|小孩|別家|[他她牠]的|原理|意思|含義|由來|定義|價格|作法|做法|食譜|為什麼|怎麼")
    fun personalCue(normalized:String)=selfMemory.matches(normalized) &&
        !general.containsMatchIn(normalized) && !veto.containsMatchIn(normalized) &&
        !chatter.containsMatchIn(normalized) && !protectedText(normalized,normalized)
    private val listenOnly=Regex("^(?:請|麻煩你)?(?:先|只要|只想請你)?(?:聽我說|陪我聊|聽我講)(?:就好|一下|就行)?")
    private val makeDraft=Regex("(?:幫我|請|把|麻煩你)?.{0,16}(?:整理成|寫成|產生|建立|生成|整理一下|整理)(?:一篇|一份|今天的?|這次的?)?(?:日記草稿|日記|草稿)")
    private val changeTask=Regex("^(?:請|幫我)?(?:改查|換查|換看|改看|切換到)(記憶卡|長期記憶)?")
    private val cardOnly=Regex("^(?:幫我|請)?(?:找|查)(?:一下)?(?:我的)?(?:記憶卡|長期記憶)")
    private val requestReview=Regex("幫我(?:找|查|翻|回顧)|查日記|改查|換查|查一下|記憶卡|翻日記|找日記")
    class Input(val signal:IntentSignal,val normalized:String="",val request:Request?=null,
                val suggestion:TaskCue=TaskCue.BLOCKED)
    class Choice(val path:RecallPath,val request:Request?,val suggestion:TaskCue)
    private val skip=Input(IntentSignal.BLOCKED)
    fun inspect(input:String,previous:LiveSuggestion?):Input {
        if(input.length !in 2..160 || input.any{it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()})return skip
        val raw=normalize(input)
        if(unsafe(input,raw))return skip
        val listening=listenOnly.containsMatchIn(raw)
        val drafting=makeDraft.containsMatchIn(raw)
        val changing=changeTask.find(raw)
        val onlyCard=cardOnly.find(raw)
        val cards=onlyCard!=null || !changing?.groupValues?.get(1).isNullOrEmpty()
        val q=(changing ?: onlyCard)?.let {raw.removeRange(it.range)} ?: raw
        if(outsideScope(q))return skip
        if((listening && drafting) || ((listening || drafting) && requestReview.containsMatchIn(raw)) ||
            (cards && (diary.containsMatchIn(q) || period.containsMatchIn(q))))
            return Input(IntentSignal.AMBIGUOUS)
        if(listening || drafting)return Input(IntentSignal.BLOCKED,suggestion=if(listening)TaskCue.LISTEN else TaskCue.DRAFT)
        if(chatter.containsMatchIn(q))return skip
        if(vague.matches(q) || q.isBlank())return Input(IntentSignal.AMBIGUOUS)
        if(cards){
            if(more.matches(q) || follow.matches(q) || datePrompt.matches(q))return skip
            return Input(IntentSignal.EXPLICIT,q,Request(q,false))
        }
        val subject=repeatedSubject.matchEntire(q)?.groupValues?.get(1)
        if(more.matches(q) || (subject!=null && previous!=null && subject in previous.topic))
            return previous?.let{Input(IntentSignal.FOLLOW,q,Request("還有嗎",it.diary!=null,true))} ?: skip
        if(follow.matches(q) || datePrompt.matches(q)) {
            if(previous?.diary==null)return skip
            val text=if(datePrompt.matches(q))datePrompt.matchEntire(q)!!.groupValues[1]+"呢" else q
            return Input(IntentSignal.FOLLOW,q,Request(text,true,true))
        }
        val dated=period.containsMatchIn(q)
        val explicit=changing!=null || ask.containsMatchIn(q)
        val history=diary.containsMatchIn(q)
        val asked=question.containsMatchIn(q)
        val mine=personal.containsMatchIn(q)
        val signal=when{
            explicit || (asked && (mine || history || dated && !q.contains("你")))->IntentSignal.EXPLICIT
            mine && indirect.containsMatchIn(q)->IntentSignal.INDIRECT
            else->return skip
        }
        if(!dated && !history && !time.containsMatchIn(q))return Input(signal,q,Request(q,false))
        // Keep calendar words intact for the shared date parser, trim spoken filler around the subject.
        val words=tail.replace(q,"").replace(Regex("我有沒有去|我有去|我有沒有|我在|我有|我做了什麼|我做過什麼"),"")
            .replaceFirst(lead,"").replaceFirst(Regex("^(?:想不起來|忘記|忘了|不記得|記不清|回想)"),"").replace(Regex("的?(?:做了什麼|做過什麼|發生什麼事|記了什麼|有什麼事|去了哪裡|有哪些事)$"),"")
        return Input(signal,q,Request(words,true))
    }

    /** Reconstruct only an eligible, independent local request. Do not carry a previous topic. */
    fun localOption(input:String):LiveSkill? {
        val candidate=inspect(input,null)
        val request=candidate.request ?: return null
        if(candidate.signal!=IntentSignal.INDIRECT || !personalCue(candidate.normalized) || request.follow)return null
        return localSkill(request)
    }

    fun localSkill(request:Request):LiveSkill? {
        if(!request.journal)return LiveSkill.CARDS
        if(request.words.isBlank())return null
        return if(Regex("下一步|接下來的計畫|待辦|有何計畫|打算做什麼").containsMatchIn(request.words))
            LiveSkill.PLAN else LiveSkill.SUMMARY
    }

    suspend fun classify(text:String,memo:IntentReferences,open:()->SentenceEncoder):IntentScore? =
        try {
            currentCoroutineContext().ensureActive()
            open().use { memo.score(text,it) }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        catch(_:LinkageError){null}

    val threshold=IntentThreshold.BASELINE
    suspend fun route(input:String,previous:LiveSuggestion?,context:RoutingContext,
                      memo:IntentReferences,open:()->SentenceEncoder):Choice {
        val parsed=inspect(input,previous)
        val personal=parsed.signal==IntentSignal.INDIRECT && personalCue(parsed.normalized)
        val path=MemoryRecovery.route(parsed.signal,context,personal){
            classify(parsed.normalized,memo,open)
        }
        val suggestion=if(path==RecallPath.CLARIFY || path==RecallPath.REVIEW_DECISION)
            TaskCue.UNCLEAR else parsed.suggestion
        return Choice(path,parsed.request.takeIf { path.maySearch },suggestion)
    }

    suspend fun decide(input:String,previous:LiveSuggestion?,open:()->SentenceEncoder):Request? =
        route(input,previous,RoutingContext(),IntentReferences(),open).request
}

/** Serial reads. Only constant, public examples are cached. Never key a cache by a user query. */
internal class IntentReferences {
    private class Bank {
        val positive=arrayOfNulls<FloatArray>(LiveIntent.positive.size)
        val negative=arrayOfNulls<FloatArray>(LiveIntent.negative.size)
    }
    @Volatile private var bank=Bank()
    fun clear(){bank=Bank()}

    suspend fun score(words:String,encoder:SentenceEncoder):IntentScore {
        val slots=bank
        val job=currentCoroutineContext()
        job.ensureActive()
        val question=encoder.encode(words)
        fun best(samples:List<String>,slots:Array<FloatArray?>):Float =
            samples.indices.maxOf { i->
                job.ensureActive()
                val v=slots[i] ?: encoder.encode(samples[i]).also { slots[i]=it }
                Vectors.cosine(question,v)
            }
        return IntentScore(best(LiveIntent.positive,slots.positive),best(LiveIntent.negative,slots.negative))
    }
}
