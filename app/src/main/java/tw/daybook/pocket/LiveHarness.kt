package tw.daybook.pocket

import tw.daybook.memory.PolicyEngine
import tw.daybook.memory.RecallPath
import tw.daybook.memory.WorkflowTask
import tw.daybook.memory.StopReason
import tw.daybook.memory.WorkflowReport
import tw.daybook.memory.ShadowOutcome

/** A call takes a snapshot of the scopes the user saw at startup. */
internal object LiveHarness {
    const val READ_LIMIT=48
    const val SHARE_LIMIT=12
    const val QUICK_BUTTON="同意付費並開始 Live"
    const val SHARE_BUTTON="同意分享一次"
    const val REPORT="查看本通處理紀錄"

    fun quickAllowed(space:Space,text:String,registered:Boolean,modelPresent:Boolean)=
        space==Space.WRITE && text.isEmpty() && registered && modelPresent

    fun disclosure(skills:Set<LiveSkill>):String {
        val choices=LiveSkill.entries.filter{it in skills}.joinToString("、"){it.title}
        val search=if(choices.isEmpty())"不會自動搜尋。" else "自動找$choices。"
        val display=if(LiveSkill.CARDS in skills)"一般卡直接顯示，" else ""
        return "原音送至 OpenAI，按時間計費，最多 5 分鐘。\n$search${display}逐筆同意才分享。"
    }

    fun policy(skills:Set<LiveSkill>,quick:Boolean):PolicyEngine {
        val direct=if(quick && LiveSkill.CARDS in skills)setOf(LiveSkill.CARDS.tool) else emptySet()
        return PolicyEngine(skills.associate{it.id to setOf(it.tool)},READ_LIMIT,SHARE_LIMIT,
            manual=true,privateSelection=true,inlineTools=direct)
    }

    fun explain(stop:StopReason?)=when(stop){
        StopReason.PERMISSION->"這次超出允許範圍，沒有分享。"
        StopReason.READ_LIMIT->"本通已達自動搜尋上限，仍可暫停後手動選取。"
        StopReason.SHARE_LIMIT->"本通已達記憶分享上限。"
        StopReason.PROTECTED->"這筆內容受到保護，沒有分享。"
        StopReason.EXPIRED,StopReason.STALE->"來源或授權已變動，請重新查詢。"
        StopReason.INVALID,StopReason.AMBIGUOUS->"無法確認搜尋範圍，請換個說法。"
        StopReason.CANCELLED->"先前的工作已取消。"
        StopReason.FAILURE->"處理未完成，請核對分享狀態。"
        StopReason.WORK_TIMEOUT->"手機處理逾時。"
        StopReason.RECEIPT_TIMEOUT,StopReason.UNCONFIRMED->"尚未確認是否收到，請勿重複分享。"
        StopReason.NO_MATCH->"沒有符合的推薦。"
        null->""
    }

    fun totals(report:WorkflowReport)=with(report){
        "手機讀取 $reads 次，找到 $offers 筆，分享前核對 $checks 次。"
    }

    fun describe(report:WorkflowReport)=with(report){
        buildString {
            appendLine(totals(report))
            append("搜尋共 $lookupMs 毫秒，核對共 $verifyMs 毫秒。\n")
            append("已擋下 $blocked 次，中止 $cancelled 次，逾時 $timeouts 次，失敗 $failures 次。")
            if(lastStop!=null)append("\n最近一次未完成的步驟　"+explain(lastStop))
            append("\n僅計本通手機處理，離開草稿後清除。")
        }
    }
}

/** Local to a single call. No words, scores or externally supplied identifiers. */
internal class CallPaths {
    private val counts=IntArray(RecallPath.entries.size)
    private val tasks=IntArray(WorkflowTask.entries.size)
    private var manualReads=0
    private val shadow=tw.daybook.memory.ShadowTally()
    private var applied=0
    private var asked=0
    private var corrected=0
    fun corrected(){corrected++}
    fun words(trace:WordTrace){
        trace.shadow?.let(shadow::record)
        if(trace.applied!=null)applied++
    }
    fun asked(){asked++}
    fun assisted(){manualReads++}
    private val diagnostics=IntArray(DecisionReason.entries.size)
    fun visit(task:WorkflowTask){tasks[task.ordinal]++}
    fun record(result:DecisionReason){diagnostics[result.ordinal]++}
    private operator fun get(task:WorkflowTask)=tasks[task.ordinal]
    fun visit(path:RecallPath){counts[path.ordinal]++}
    private operator fun get(path:RecallPath)=counts[path.ordinal]
    fun summary(attempts:Int,reminders:Int=0,shown:Int=0):String = buildString {
        append("意圖分流　規則 ${get(RecallPath.RULE)}、追問 ${get(RecallPath.FOLLOW)}、語意 ${get(RecallPath.SEMANTIC)}。\n")
        append("略過 ${get(RecallPath.SKIP)}、請補充 ${get(RecallPath.CLARIFY)}、建議核對 ${get(RecallPath.REVIEW_DECISION)}。\n")
        appendLine("選擇工作　一般卡 ${get(WorkflowTask.FACT)}、摘要 ${get(WorkflowTask.SUMMARY)}、下一步 ${get(WorkflowTask.PLAN)}。")
        appendLine("傾聽 ${get(WorkflowTask.LISTEN)}、提醒草稿 ${get(WorkflowTask.DRAFT)}、釐清 ${get(WorkflowTask.CLARIFY)}、停止 ${get(WorkflowTask.STOP)}。")
        appendLine("主動補查 $manualReads 次。")
        appendLine("情境提醒　嘗試 $reminders 次、顯示 $shown 次。")
        appendLine("個人詞彙　套用 $applied 次、詢問 $asked 次、更正後重查 $corrected 次。")
        appendLine("影子比對　${shadow.total} 次，補回 ${shadow[ShadowOutcome.RECOVERED]}、改變 ${shadow[ShadowOutcome.CHANGED]}、遺失 ${shadow[ShadowOutcome.LOST]}。")
        append("付費分類請求 $attempts 次。")
        val reasons=DecisionReason.entries.filter{diagnostics[it.ordinal]>0}
        if(reasons.isNotEmpty())append("\n分類結果　"+reasons.joinToString("、"){"${it.title} ${diagnostics[it.ordinal]}"})
        if(attempts>diagnostics.sum())append("\n未取得有效回覆 ${attempts-diagnostics.sum()} 次。")
    }
}
