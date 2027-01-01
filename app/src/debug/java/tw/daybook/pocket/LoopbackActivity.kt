package tw.daybook.pocket

import android.app.Activity
import android.os.Bundle
import android.widget.*
import android.view.WindowManager
import java.io.File
import java.time.LocalDateTime
import kotlinx.coroutines.*
import org.json.JSONObject

class LoopbackActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var link: LiveLink? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val host = FrameLayout(this)
        val status = TextView(this).apply { gravity = android.view.Gravity.CENTER; textSize = 20f }
        host.addView(status)
        setContentView(host)
        val log = File(filesDir, "loopback.jsonl").apply { writeText("") }
        fun step(tag: String, data: JSONObject = JSONObject()) {
            status.text = getString(R.string.loop_status,tag)
            log.appendText(data.put("stage",tag).toString()+"\n")
        }
        step("WebRTC")
        val transcript = Transcript()
        val start = android.os.SystemClock.elapsedRealtime()
        link = LiveLink(host, "00000000", {
            step("started")
            host.postDelayed({ link?.stop() },1100)
        }, { transcript.add(it); step("fragment") }, { reason, confirmed ->
            step("end", JSONObject().put("reason",reason).put("confirmed",confirmed))
            scope.launch {
                try {
                    val mine = transcript.mine()
                    check(confirmed && reason=="close_requested")
                    check(mine.startsWith("今天下班") && mine.contains("七天") && !mine.contains("馬拉松"))
                    check("馬拉松" in transcript.theirs() && mine.split("拍日出").size==2)
                    step("summarizing")
                    val draft = withContext(Dispatchers.IO) {
                        LocalModel(applicationContext,false).use { it.summarize(mine) {} }
                    }
                    val note = Entry(LocalDateTime.now(),Origin.DEMO,mine)
                    val markdown = note.markdown(draft,true)
                    check(!markdown.contains("馬拉松") && "七天" in draft.summary)
                    val result = File(filesDir,"synthetic.md")
                    result.writeText(markdown)
                    check(result.readText() == markdown)
                    step("PASS",JSONObject().put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start)
                        .put("summary",draft.summary).put("plan",draft.plan))
                } catch(e:Exception) { step("FAIL",JSONObject().put("error",e.javaClass.simpleName)) }
            }
        }, localFixture=true)
        link?.connect()
    }
    override fun onDestroy() { scope.cancel(); link?.abort(); super.onDestroy() }
}
