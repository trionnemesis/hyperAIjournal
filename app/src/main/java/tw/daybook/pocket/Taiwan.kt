package tw.daybook.pocket

internal object Taiwan {
    const val instruction="以台灣繁體中文寫日記，保留專名、引文、否定與數量。例：用软件查信息→用軟體查資訊；预约长期照护服务→預約長照服務。範例不列入日記。"
    private val terms=mapOf(
        "長期護理服務" to "長期照顧服務", "长期照护服务" to "長照服務",
        "居家养老服务" to "居家長照服務", "照护计划" to "照顧計畫",
        "软件" to "軟體", "軟件" to "軟體", "硬件" to "硬體",
        "網絡" to "網路", "网络" to "網路", "文件夹" to "資料夾",
        "文件夾" to "資料夾", "視頻" to "影片", "视频" to "影片",
        "打印機" to "印表機", "鼠標" to "滑鼠", "公交車" to "公車",
        "地铁" to "地鐵", "预约" to "預約", "信息安全" to "資訊安全"
    )
    private val pattern=Regex("""https?://\S+|「[^」]*」|『[^』]*』|"[^"]*"|“[^”]*”|""" +
        terms.keys.joinToString("|"){Regex.escape(it)})
    fun convert(text:String)=pattern.replace(text){terms[it.value] ?: it.value}
    fun draft(d:Draft)=Draft(convert(d.summary),convert(d.plan))
}
