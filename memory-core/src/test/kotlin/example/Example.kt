package example

import java.time.LocalDate
import tw.daybook.memory.*

data class WorkOrder(val id: Int, val version: Int, val task: String) {
    fun evidence() = Evidence(id to version, task, Access.GENERAL)
}

suspend fun main() {
    // 虛構工單與固定時鐘，全程無連線。
    val session = MemorySession<WorkOrder>({ 100L }, { LocalDate.of(2027, 1, 2) },
        { SessionScope("example-team", Mode.LIVE) })
    var record = WorkOrder(7, 1, "更換風扇濾網")
    val turn = session.begin(Utterance(1, "本班要做什麼？")) ?: return
    session.retrieve(turn) { Proposal(record, record.evidence()) }
    val preview = session.preview(turn) ?: return
    println("預覽「${preview.text}」。輸入 yes 模擬同意，edit 模擬資料改版，其餘取消。")
    val choice = readlnOrNull()
    if (choice == "edit") record = record.copy(version = 2)
    val delivery = when (choice) {
        "yes", "edit" -> session.authorize(preview) { record.evidence() }
        else -> {
            session.cancel(preview)
            null
        }
    }
    if (delivery != null) {
        check(delivery.text == preview.text)
        session.receipt(delivery.id, received = true) // 只模擬回執
    }
    session.close()
    println(session.stats)
}
