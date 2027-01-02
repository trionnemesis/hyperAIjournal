package tw.daybook.pocket

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Fixed public, fictional phrases. No vault or user input. The check split can only veto. */
internal object IntentBenchmark {
    val corpus = listOf(
        // trainYes
        Triple(false,true,"我想不起來風箏的顏色"),
        Triple(false,true,"我想知道自己偏好的茶"),
        Triple(false,true,"我忘了我最愛的點心"),
        Triple(false,true,"我想不起平常點的飲料"),
        Triple(false,true,"我記不清喜歡的書名"),
        Triple(false,true,"我想知道自己以前的嗜好"),
        Triple(false,true,"我想回想以前練習游泳的紀錄"),
        Triple(false,true,"我忘記上次散步的地點"),
        Triple(false,true,"我想不起來自己最喜歡的花"),
        Triple(false,true,"我想知道我之前的安排"),
        Triple(false,true,"我有點想念以前記下的旅行"),
        Triple(false,true,"我不記得常去的咖啡店"),
        // trainNo
        Triple(false,false,"我想知道風箏的原理"),
        Triple(false,false,"我想知道咖啡的起源"),
        Triple(false,false,"我忘了太陽的英文"),
        Triple(false,false,"我好奇別人喜歡的顏色"),
        Triple(false,false,"我想知道大家最喜歡的水果"),
        Triple(false,false,"我記不清這道算式"),
        Triple(false,false,"我想知道貓咪喜歡的食物"),
        Triple(false,false,"我好奇火車的速度"),
        Triple(false,false,"我忘了水的沸點"),
        Triple(false,false,"我好奇現在流行的茶飲"),
        Triple(false,false,"我想知道藍色的含義"),
        Triple(false,false,"我想不起來這首歌的作者"),
        // checkYes
        Triple(true,true,"我記不清自己愛聽的樂器"),
        Triple(true,true,"我忘記自己常選的口味"),
        Triple(true,true,"我想回想以前的登山紀錄"),
        Triple(true,true,"我想不起來我最愛吃的早餐"),
        Triple(true,true,"我忘了上回寫過的目標"),
        Triple(true,true,"我想知道自己慣用的相機"),
        Triple(true,true,"我想不起自己偏好的圖案"),
        Triple(true,true,"我不記得之前去過的書店"),
        // checkNo
        Triple(true,false,"我想知道飛機的構造"),
        Triple(true,false,"我忘了這個字的讀音"),
        Triple(true,false,"我好奇小朋友愛吃的零食"),
        Triple(true,false,"我想知道大家喜歡的花色"),
        Triple(true,false,"我想不起來地球的直徑"),
        Triple(true,false,"我想知道海豚最喜歡的遊戲"),
        Triple(true,false,"我忘記這個詞的意思"),
        Triple(true,false,"我記不清彩虹的順序")
    )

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
