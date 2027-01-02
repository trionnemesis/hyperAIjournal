package tw.daybook.pocket

import tw.daybook.memory.*

/** Interpret a copy of one user's words. The transcript, disclosure and API input stay verbatim. */
internal object SpokenIntent {
    private val hesitation=Regex("^(?:欸+|哎+|呃+|嗯+|那個|就是|其實)+")
    private val gap=Regex("^(我)?(?:有點|突然|一時|有一點)?(記不太起來|記不起來|記不得|不太記得|想不太起來|記不太清楚|記不太清|想不起來?|記不清楚?|忘了|忘記|不記得)")
    private val own=Regex("^(?:我|自己|本人)?(?:的)?(?:最愛|最?喜歡|偏好|慣用|習慣|愛[聽吃喝看]|平常|平時|通常|最?常[去吃聽看選點買用喝搭穿帶騎]|上[次回](?:寫|記|筆記)|之前(?:寫|記|做)|以前(?:寫|記)).{2,48}$")
    private val thirdParty=Regex("大家|他們|她們|別人|鄰居|同事|朋友|爸|媽|家人|小孩|阿公|阿嬤|哥哥|姐姐|弟弟|妹妹|同學|[他她牠](?:的|最|平常|慣用|喜歡|常)")
    private val generalTopic=Regex("原理|由來|出處|拼法|歷史|典故|意思|定義|英文|公式|公轉|作者|作法|做法|食譜|怎麼[做煮泡]|為什麼|平均壽命|世界上|沸點|小數點|怎麼唸")
    private val action=Regex("^(?:我)?(?:忘記|忘了)(?:今天)?(?:要)?(?:帶|買|拿|穿|吃|交|關|開)")
    private val future=Regex("建議|推薦一|該買|應該|我要不要|明天|下個月|下週|天氣預報")
    private val indirectLead=Regex("^(?:我)?(?:想知道|好奇|想了解|想回想)")
    private val diaryContext=Regex("日記|上次|昨天|今天|[上本這]週|紀錄|記錄|待辦|下一步")
    private val again=Regex("^(?:這週|今天|最近|週末|這幾天)?我(?:最近|今天|有點|週末|這週)?(?:又想去|想再去|打算再去|計畫再去|想再來|想再|打算再)([一-鿿a-z]{2,16}?)(?:了|耶|啊)?$")
    private val notAPrompt=Regex("不|別|提醒|[嗎呢誰哪怎何麼]|密|查|找|但是|還是|可能|取消|分享|假如|如果|日記|聽我說|建議|之前|忘記")
    private val stationery=Regex("筆記本|筆記型電腦")

    class Frame(val input:LiveIntent.Input,val original:String,val cue:MemoryCue,
                val topic:String?=null)
    private val blocked=Frame(LiveIntent.Input(IntentSignal.BLOCKED),"",MemoryCue.NONE)

    fun inspect(words:String,previous:LiveSuggestion?):Frame {
        if(words.length !in 2..160 || words.any { it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt() })
            return blocked
        val raw=LiveIntent.normalize(words)
        if(LiveIntent.unsafe(words,raw))return blocked
        val q=raw.replaceFirst(hesitation,"")
        val m=gap.find(q)
        val rest=m?.let{q.substring(it.range.last+1)}.orEmpty()
        // A missing subject is sufficient only when the rest names the speaker.
        val gapWithOwner=m!=null && (m.groupValues[1]=="我" || rest.startsWith("我") || rest.startsWith("自己"))
        val question=if(gapWithOwner) {
            val verb=when(m.groupValues[2]) {
                "忘記","忘了"->m.groupValues[2]
                "不記得"->"不記得"
                else->"想不起來"
            }
            "我"+verb+rest
        }else q
        if(LiveIntent.unsafe(words,question))return blocked
        val indirect=m!=null || indirectLead.containsMatchIn(q)
        if((indirect && (thirdParty.containsMatchIn(q) || generalTopic.containsMatchIn(q))) ||
            action.containsMatchIn(question) || future.containsMatchIn(q) && !q.contains("日記"))return blocked
        if(again.matches(q) && (notAPrompt.containsMatchIn(q) || '?' in words || '？' in words))return blocked
        val parsed=LiveIntent.inspect(question,previous)
        if(parsed.signal==IntentSignal.BLOCKED){
            val context=if(parsed.suggestion==TaskCue.BLOCKED && !notAPrompt.containsMatchIn(q) &&
                !thirdParty.containsMatchIn(q) && !generalTopic.containsMatchIn(q) &&
                !words.contains('?') && !words.contains('？'))again.matchEntire(q)?.groupValues?.get(1) else null
            return Frame(parsed,raw,MemoryCue.NONE,context?.let { CardRanking.focus(it) }?.takeIf {it.length>=2})
        }
        val cue=when{
            parsed.signal!=IntentSignal.INDIRECT->MemoryCue.NONE
            gapWithOwner && own.matches(rest)->MemoryCue.SELF_RECALL
            LiveIntent.personalCue(question)->MemoryCue.PERSONAL
            else->MemoryCue.NONE
        }
        // A notebook in a preference is a physical item, not an instruction to open the diary.
        val adjusted=if(parsed.request?.journal==true && !parsed.request.follow && stationery.containsMatchIn(question) &&
            !diaryContext.containsMatchIn(question))
            LiveIntent.Input(parsed.signal,question,LiveIntent.Request(question,false))
        else parsed
        return Frame(adjusted,raw,cue)
    }

    suspend fun route(frame:Frame,context:RoutingContext,memo:IntentReferences,
                      open:()->SentenceEncoder):LiveIntent.Choice {
        val input=frame.input
        val path=SemanticRouter.route(input.signal,context,frame.cue) {
            LiveIntent.classify(frame.original,memo,open)
        }
        val suggestion=if(path==RecallPath.CLARIFY || path==RecallPath.REVIEW_DECISION)
            TaskCue.UNCLEAR else input.suggestion
        return LiveIntent.Choice(path,input.request.takeIf{path.maySearch},suggestion)
    }

    /** Pausing must not expand an unanswered or declined reminder into a list of cards. */
    fun maySuggestPaused(words:String):Boolean {
        val q=LiveIntent.normalize(words)
        if(LiveIntent.unsafe(words,q) || again.matches(q.replaceFirst(hesitation,"")))return false
        return inspect(words,null).input.suggestion !in setOf(TaskCue.LISTEN,TaskCue.DRAFT)
    }

    fun localOption(words:String):LiveSkill? {
        val frame=inspect(words,null)
        val request=frame.input.request ?: return null
        if(frame.input.signal!=IntentSignal.INDIRECT || frame.cue==MemoryCue.NONE || request.follow)return null
        return LiveIntent.localSkill(request)
    }
}
