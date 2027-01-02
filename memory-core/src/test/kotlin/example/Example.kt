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
    val session = MemorySession<WorkOrder>({ 100L }, { LocalDate.of(2027, 1, 2) },
        { SessionScope("example-team", Mode.LIVE) })
    var record = WorkOrder(7, 1, "更換風扇濾網")
    val backup = mutableMapOf(7 to WorkOrder(7, 3, "檢查水泵指示燈"))
    val alternate = args.singleOrNull() == "alternate"
    val source: suspend (Int) -> WorkOrder? =
        if (alternate) { id -> backup[id] } else { id -> record.takeIf { it.id == id } }
    val registry = handover(source)
    val turn = session.begin(Utterance(1, "本班要做什麼？")) ?: return
    val result = registry.dispatch(session, turn) { input, _ -> input.words }
    println(result.trace)
    val order = checkNotNull(result.value)
    val preview = checkNotNull(session.preview(turn))
    println("預覽「${preview.text}」。輸入 yes 模擬同意，edit 模擬資料改版，其餘取消。")
    val choice = readlnOrNull()
    if (choice == "edit") {
        if (alternate) backup[7] = order.copy(version = 4) else record = order.copy(version = 2)
    }
    val delivery = when (choice) {
        "yes", "edit" -> session.authorize(preview) { source(order.id)?.evidence() }
        else -> {
            session.cancel(preview)
            null
        }
    }
    if (delivery != null) {
        check(delivery.text == preview.text)
        session.receipt(delivery.id, received = true)
    }
    session.close()
    println(session.stats)
}
