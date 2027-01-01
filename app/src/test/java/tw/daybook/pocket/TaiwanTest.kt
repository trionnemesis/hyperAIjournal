package tw.daybook.pocket
import org.junit.Test
import org.junit.Assert.assertEquals
class TaiwanTest {
    @Test fun localizedDraftOnly() {
        val raw=Draft("長期護理服務的軟件和网络，「软件」","聯繫護工，查看文件夾")
        val result=Taiwan.draft(raw)
        assertEquals("長期照顧服務的軟體和網路，「软件」",result.summary)
        assertEquals("聯繫護工，查看資料夾",result.plan)
        assertEquals(result,Taiwan.draft(result))
        assertEquals("https://example.org/软件",Taiwan.convert("https://example.org/软件"))
    }
}
