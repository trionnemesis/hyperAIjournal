package tw.daybook.pocket

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Fixed public, fictional phrases. No vault or user input. The check split can only veto. */
internal object IntentBenchmark {
    val corpus=Historical160.corpus

    suspend fun measure(app:Context, step:(String,JSONObject)->Unit) {
        check(corpus.map { it.third }.distinct().size==40)
        val memo=IntentReferences()
        BgeEncoder(app).use { encoder ->
            for((id,sample) in corpus.withIndex()){
                currentCoroutineContext().ensureActive()
                val (validation,recall,phrase)=sample
                val text=LiveIntent.normalize(phrase)
                val outside=LiveIntent.outsideScope(text)
                val signal=if(outside)tw.daybook.memory.IntentSignal.BLOCKED else tw.daybook.memory.IntentSignal.INDIRECT
                check(LiveIntent.inspect(phrase,null).signal==signal)
                val score=memo.score(text,encoder)
                check(phrase !in LiveIntent.positive && phrase !in LiveIntent.negative)
                step("basis",JSONObject().put("id",id).put("check",validation).put("label",recall).put("outside",outside)
                    .put("yes",score.yes.toString()).put("no",score.no.toString()))
            }
        }
    }
}
