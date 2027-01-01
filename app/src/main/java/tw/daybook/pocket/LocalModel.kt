package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import com.google.ai.edge.litertlm.*
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout

class LocalModel(private val app: Context, private val gpu: Boolean, private val audio: Boolean=false) : AutoCloseable {
    companion object {
        const val NAME = "gemma-4-E2B-it.litertlm"
        const val SIZE = 2588147712L
        const val SHA = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
        fun path(app: Context) = File(requireNotNull(app.getExternalFilesDir(null)), NAME)
    }
    private var engine: Engine? = null
    private val active = AtomicReference<Conversation?>()
    data class Result(val text: String, val firstMs: Long, val totalMs: Long,
                      val prefill: Int, val decoded: Int, val tokensPerSec: Double)

    fun start(benchmark:Boolean=false):Long=startWithThreads(null,benchmark)

    @OptIn(ExperimentalApi::class)
    internal fun startWithThreads(threads:Int?,benchmark:Boolean=false):Long {
        require(threads==null || threads in 1..8)
        if (engine != null) return 0
        val model = path(app)
        check(model.length() == SIZE) { "請先匯入已驗證的 Gemma 4 E2B" }
        ExperimentalFlags.enableBenchmark = benchmark
        Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
        val start = elapsedRealtime()
        val config = EngineConfig(modelPath = model.absolutePath,
            backend = if (gpu) Backend.GPU() else Backend.CPU(threadCount=threads),
            audioBackend = if (audio) Backend.CPU() else null,
            maxNumTokens = 2048, cacheDir = app.cacheDir.absolutePath)
        engine = Engine(config).also { it.initialize() }
        return elapsedRealtime() - start
    }

    suspend fun infer(prompt: String, onFirst: () -> Unit = {}): Result =
        generate(Contents.of(prompt),onFirst)

    internal suspend fun streamText(prompt:String, onChunk:suspend (String)->Unit):Result =
        generate(Contents.of(prompt),{},onChunk=onChunk)

    internal suspend fun transcribe(wav: ByteArray): String {
        require(audio && wav.size in 44..(Dictation.MAX_SAMPLES * 2 + 44))
        start()
        val input=Contents.of(Content.Text(Dictation.PROMPT),Content.AudioBytes(wav))
        return generate(input,{}).text
    }

    @OptIn(ExperimentalApi::class)
    private suspend fun generate(input: Contents, onFirst: () -> Unit, journal:Boolean=false,
                                 onChunk:suspend (String)->Unit={}): Result {
        val start = elapsedRealtime()
        var first = -1L
        val result = StringBuilder()
        val config = ConversationConfig(systemInstruction=if(journal) Contents.of(Taiwan.instruction) else null, samplerConfig = SamplerConfig(1, 0.95, 0.1, 42),
            maxOutputToken = 256, automaticToolCalling = false)
        requireNotNull(engine).createConversation(config).use { chat ->
            active.set(chat)
            try {
                withTimeout(90000) {
                    chat.sendMessageStream(input).collect { message ->
                        val text = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                        if (text.isNotEmpty() && first < 0) {
                            first = elapsedRealtime() - start
                            onFirst()
                        }
                        result.append(text)
                        if(text.isNotEmpty())onChunk(text)
                    }
                }
                val end = elapsedRealtime()
                val b = if (ExperimentalFlags.enableBenchmark) runCatching { chat.getBenchmarkInfo() }.getOrNull() else null
                return Result(result.toString().trim(), first, end - start, b?.lastPrefillTokenCount ?: 0,
                    b?.lastDecodeTokenCount ?: 0, b?.lastDecodeTokensPerSecond ?: 0.0)
            } catch(e:Exception){
                runCatching { chat.cancelProcess() }
                throw e
            } finally {
                active.set(null)
            }
        }
    }
    suspend fun summarize(input: String, update: (String) -> Unit): Draft = withTimeout(180000) {
        val parts = Prompts.parts(input)
        start()
        val notes = parts.mapIndexed { i, part ->
            update("整理第 ${i+1} / ${parts.size} 段")
            generate(Contents.of(Prompts.journal(part)),{},journal=true).text.also { require(it.isNotBlank()) }
        }
        var round = notes
        while (round.size > 1) {
            update("核對前後的決定")
            round = round.chunked(3).map { group ->
                if (group.size == 1) group.first()
                else {
                    val text = group.joinToString("\n\n")
                    require(text.length <= 1400)
                    generate(Contents.of(Prompts.merge(text)),{},journal=true).text.also { require(it.isNotBlank()) }
                }
            }
        }
        Taiwan.draft(Draft.parse(round.single()))
    }
    fun cancel() { runCatching { active.get()?.cancelProcess() } }
    override fun close() { engine?.close(); engine = null }
}
