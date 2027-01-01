package tw.daybook.pocket

import android.app.Activity
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.*
import java.io.File
import org.json.JSONObject

/** Shell-only, synthetic test data. Never accept user text or a path from an Intent. */
class ProbeActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val label = TextView(this).apply { gravity = android.view.Gravity.CENTER; textSize = 19f }
        setContentView(label)
        val gpu = intent.getBooleanExtra("gpu", false)
        val backend = if (gpu) "GPU" else "CPU"
        val log = File(filesDir, "probe-$backend.jsonl").apply { writeText("") }
        val power = getSystemService(PowerManager::class.java)
        fun progress(status: String, data: JSONObject = JSONObject()) {
            log.appendText(data.put("stage", status).put("backend", backend)
                .put("thermal",power.currentThermalStatus).toString() + "\n")
            runOnUiThread { label.text = getString(R.string.probe_status,backend,status) }
        }
        scope.launch {
            try {
                progress("準備模型")
                LocalModel(applicationContext, gpu).use { model ->
                    val loadMs = model.start(benchmark = true)
                    progress("模型載入", JSONObject().put("loadMs",loadMs))
                    if (intent.getBooleanExtra("cases",false)) {
                        val scenarios = linkedMapOf(
                            "moment" to "傍晚散步看到一隻貓躲在屋簷下，我很喜歡那片暖黃的光。今天沒有要做的事。",
                            "correction" to "明天下午三點和設計師討論，啊不對，最後確認是明天下午四點。地點還沒決定。",
                            "suspended" to "我想每天去跑步，但這件事還沒有決定。先暫停計畫，這週不跑步，也沒有要提前起床。",
                            "long" to ("今天我原本決定下週每天晨跑。"+ "走回家的時候，我繞到公園，天色漸漸暗了。我坐在長椅上看天空和路燈，安靜地想了很多事情。".repeat(13) + "最後我取消晨跑計畫，改成每天晚上讀十分鐘的書，明天才開始。")
                        )
                        for ((id,source) in scenarios) {
                            check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                            val time = android.os.SystemClock.elapsedRealtime()
                            val draft = model.summarize(source) {}
                            progress(id,JSONObject().put("summary",draft.summary).put("plan",draft.plan)
                                .put("elapsedMs",android.os.SystemClock.elapsedRealtime()-time))
                        }
                    } else repeat(3) { i ->
                        ensureActive()
                        check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                        val r = model.infer(Prompts.journal(Prompts.SAMPLE))
                        progress("測試 ${i+1}/3", JSONObject().put("firstMs", r.firstMs)
                            .put("totalMs",r.totalMs).put("prefill",r.prefill).put("decoded",r.decoded)
                            .put("tokSec",r.tokensPerSec.takeIf { it.isFinite() }).put("text",r.text)
                            .put("pssKiB",android.os.Debug.getPss()))
                    }
                }
                progress("完成")
            } catch (e: Throwable) {
                progress("失敗", JSONObject().put("error",e.toString().take(450)))
            }
        }
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
