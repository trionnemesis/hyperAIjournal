package tw.daybook.pocket

/** Fixed vocabulary for UI and this call's anonymous counters. Never store wire values. */
internal enum class DecisionReason(val title:String){
    ACCEPTED("已採用分類"), UNCLEAR("問題需要補充"), LOW_CONFIDENCE("分類信心不足"),
    LOW_PROBABILITY("選項機率不足"), REFUSAL("服務拒答"), MODEL("模型不符"),
    SCHEMA("回覆格式不符"), DISTRIBUTION("機率分布異常"), FORMAT("回覆無法解析"),
    LIMITED("服務限流"), CREDENTIAL("分類服務未授權"), PROVIDER("上游服務異常"),
    TRANSPORT("上游連線失敗"), TIMEOUT("分類逾時"), CANCELLED("這次請求已失效"),
    LEGACY("舊版服務缺少診斷"), INVALID("診斷不符"), DEVICE("手機無法連線"),
    EXPIRED("通話授權失效"), GATEWAY("連線服務未接受請求")
}

internal class DecisionAnswer private constructor(val intent:String?,val reason:DecisionReason) {
    fun explanation():String=when(reason) {
        DecisionReason.UNCLEAR->"問題需要補充，請加上主題或時間。"
        DecisionReason.LOW_CONFIDENCE,DecisionReason.LOW_PROBABILITY->
            "${reason.title}，請說得更具體，或只查手機。"
        DecisionReason.ACCEPTED->when(intent) {
            "listen"->"建議恢復送音，繼續聊。"
            "draft"->"可按結束並整理日記，先看草稿。"
            "recall"->"正在本機搜尋，尚未分享。"
            else->"沒有執行操作。"
        }
        else->"${reason.title}，未自動重試。可改用手機搜尋。"
    }
    companion object {
        private val failures=mapOf(
            "low_confidence" to DecisionReason.LOW_CONFIDENCE,
            "low_probability" to DecisionReason.LOW_PROBABILITY,
            "refusal" to DecisionReason.REFUSAL, "bad_model" to DecisionReason.MODEL,
            "bad_schema" to DecisionReason.SCHEMA, "bad_distribution" to DecisionReason.DISTRIBUTION,
            "bad_json" to DecisionReason.FORMAT, "http_429" to DecisionReason.LIMITED,
            "http_401" to DecisionReason.CREDENTIAL, "http_403" to DecisionReason.CREDENTIAL,
            "http_failure" to DecisionReason.PROVIDER, "transport" to DecisionReason.TRANSPORT
        )
        fun parse(intent:String?,code:String?):DecisionAnswer {
            val reason=when {
                code==null->DecisionReason.LEGACY
                code=="accepted" && intent=="clarify"->DecisionReason.UNCLEAR
                code=="accepted" && intent in setOf("draft","listen","recall","none")->DecisionReason.ACCEPTED
                code=="cancelled" && intent=="none"->DecisionReason.CANCELLED
                code=="timeout" && intent=="none"->DecisionReason.TIMEOUT
                intent=="clarify"->failures[code] ?: DecisionReason.INVALID
                else->DecisionReason.INVALID
            }
            return DecisionAnswer(intent.takeIf {reason==DecisionReason.ACCEPTED},reason)
        }
        fun failed(error:Exception):DecisionAnswer {
            val cause=when(error){
                is GatewayFailure->when(error.status){
                    401,403->DecisionReason.EXPIRED
                    429->DecisionReason.LIMITED
                    else->DecisionReason.GATEWAY
                }
                is java.net.SocketTimeoutException->DecisionReason.TIMEOUT
                is java.io.IOException->DecisionReason.DEVICE
                else->DecisionReason.INVALID
            }
            return DecisionAnswer(null,cause)
        }
    }
}

/** Bind the shortcut to the turn that requested a pause. This can only open a preview. */
internal class PausePreview(private val input:LiveUtterance,private val at:Long){
    fun matches(latest:LiveUtterance?,editor:String,now:Long):Boolean =
        at>=0 && now>=at && now-at<LiveSuggestion.limits.workMs &&
        latest==input && input.speaker==tw.daybook.memory.Speaker.USER &&
        input.words==editor && input.words.length in 2..160 &&
        !LiveIntent.protectedText(input.words)
}
