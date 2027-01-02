package example

import java.time.LocalDate
import tw.daybook.memory.*

data class WorkOrder(val id: Int, val version: Int, val task: String) {
    fun evidence() = Evidence(id to version, task, Access.GENERAL)
}

// 只替換資料提供者，Skill、核心、授權與回執都能沿用。
fun handover(read: suspend (Int) -> WorkOrder?): ToolRegistry<String, WorkOrder> {
    val lookup = ReadTool<Int, WorkOrder>("order.lookup", { it > 0 }) { id, _ ->
        read(id)?.takeIf { it.id == id }?.let { Proposal(it, it.evidence()) }
    }
    val task = AgentSkill<String, WorkOrder>("order.current") { question ->
        if (question == "本班要做什麼？") lookup.request(7) else null
    }
    return ToolRegistry(listOf(lookup), listOf(task), mapOf(task.id to setOf(lookup.id)))
}

suspend fun main(args: Array<String>) {
    // 虛構工單、固定時鐘與模擬回執，全程無連線。
    val denied = args.contains("disabled")
    val policy = if (denied) PolicyEngine() else PolicyEngine(
        mapOf("order.current" to setOf("order.lookup")), maxReads = 4, maxDeliveries = 1)
    val flow = WorkflowEngine<WorkOrder>({ 100L }, { LocalDate.of(2027, 1, 2) },
        { SessionScope("example-team", Mode.LIVE) }, policy)
    var record = WorkOrder(7, 1, "更換風扇濾網")
    val backup = mutableMapOf(7 to WorkOrder(7, 3, "檢查水泵指示燈"))
    val alternate = args.contains("alternate")
    val source: suspend (Int) -> WorkOrder? =
        if (alternate) { id -> backup[id] } else { id -> record.takeIf { it.id == id } }
    val registry = handover(source)
    val turn = flow.begin(Utterance(1, "本班要做什麼？")) ?: return
    val result = flow.dispatch(registry, turn) { input, _ -> input.words }
    println(result.trace)
    if (denied) {
        check(result.trace.outcome == Outcome.DENIED && flow.snapshot().reads == 0)
        flow.close()
        println(flow.stats)
        return
    }
    val order = checkNotNull(result.value)
    val preview = checkNotNull(flow.preview(turn))
    println("預覽「${preview.text}」。輸入 yes 模擬同意，edit 模擬資料改版，其餘取消。")
    val choice = readlnOrNull()
    if (choice == "edit") {
        if (alternate) backup[7] = order.copy(version = 4) else record = order.copy(version = 2)
    }
    val sent = when (choice) {
        "yes", "edit" -> flow.confirm(preview, { source(order.id)?.evidence() }) { delivery ->
            // 用虛構接收端驗證單筆內容。換成自己的傳輸介面後，須等真實回執。
            delivery.text == preview.text
        }
        else -> {
            flow.cancel(preview)
            null
        }
    }
    if (sent != null) check(flow.receipt(sent.id, received = true))
    flow.close()
    val report = flow.snapshot()
    println("reads=${report.reads} checks=${report.checks} blocked=${report.blocked}")
    println(report.stats)
}
