package tw.daybook.pocket

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

class RoutingTest {
    private val live = RoutingContext(semantic=true,allowDecisionReview=true)
    private val day = LocalDate.of(2027, 1, 2)

    @Test fun routeCountsCarryOnlyCategoriesAndCurrentCallTotals() {
        val paths=CallPaths()
        val empty=paths.summary(0)
        for(p in listOf(RecallPath.RULE,RecallPath.FOLLOW,RecallPath.REVIEW_DECISION,RecallPath.SEMANTIC))
            paths.visit(p)
        val shown=paths.summary(1)
        for(label in listOf("規則 1","追問 1","語意 1","建議核對 1","付費分類請求 1"))assertTrue(label,label in shown)
        assertNotEquals(empty,shown)
        assertEquals(empty,CallPaths().summary(0))
    }

    @Test fun sensitiveQuestionsAreExcludedEvenWhenTypedAfterASafeSuggestion() {
        for(s in listOf("身分證號碼","地址與住址","我的密碼","我的卡號","我的醫療紀錄",
            "我的 API_KEY","手機驗證碼","a@b.c","請查 １２３４５６７８","我家電話")){
            assertTrue(s,LiveIntent.protectedText(s))
        }
        assertFalse(LiveIntent.protectedText("幫我想想那件事"))
    }

    @Test fun vetoPrecedesRecallAndEvenTheOfferToPay() = runBlocking {
        for (q in listOf("不要找我的風箏", "幫我想想那件事，我的密碼", "查一下我的信用卡",
            "我想知道我的驗證碼", "我想知道我的電話號碼", "我想知道我的 API Key", "我忘了帶東西",
            "還有別的嗎", "上週呢", "明天天氣好嗎", "這裡有\n兩行")) {
            val result=LiveIntent.route(q,null,live,IntentReferences()) { error("no inference") }
            assertEquals(q,RecallPath.SKIP,result.path)
            assertNull(result.request)
        }
    }

    @Test fun otherPeoplePreferencesNeverReadMyData()=runBlocking {
        for(q in listOf("我好奇別人喜歡的顏色","我想知道其他人最喜歡的花","我想知道他們慣用的詞")){
            val result=LiveIntent.route(q,null,live,IntentReferences()){error("should stop before inference")}
            assertEquals(RecallPath.SKIP,result.path)
        }
        assertEquals(RecallPath.RULE,LiveIntent.route("上週我有跟大家去跑步嗎",null,live,IntentReferences()){
            error("not indirect")
        }.path)
    }

    @Test fun ambiguityIsAnOfferOnlyAndNeverEscalatesWithNoPermission()=runBlocking {
        for(q in listOf("幫我想想那件事。","那件事呢？","可以幫我想一下那件事嗎")) {
            val choice=LiveIntent.route(q,null,live,IntentReferences()) { error("not needed") }
            assertEquals(q,RecallPath.REVIEW_DECISION,choice.path)
            assertNull(choice.request)
            val offline=LiveIntent.route(q,null,RoutingContext(),IntentReferences()) { error("not needed") }
            assertEquals(RecallPath.CLARIFY,offline.path)
        }
    }

    @Test fun cachesOnlyTheFixedReferencePhrasesAndNeverTheQuestion()=runBlocking {
        val q="我想不起來風箏的顏色"
        val memo=IntentReferences()
        val encoded=mutableListOf<String>()
        val model=SentenceEncoder {
            encoded+=it
            if(it in LiveIntent.negative)floatArrayOf(0f,1f) else floatArrayOf(1f,0f)
        }
        repeat(3){
            assertEquals(RecallPath.SEMANTIC,LiveIntent.route(q,null,live,memo){model}.path)
        }
        assertEquals(3,encoded.count{it==q})
        assertEquals(19,encoded.size)
        memo.clear()
        LiveIntent.route(q,null,live,memo){model}
        assertEquals(36,encoded.size)
        assertEquals(RecallPath.CLARIFY,LiveIntent.route(q,null,live.copy(semantic=false),memo){
            error("power constrained")
        }.path)
        assertEquals(RecallPath.CLARIFY,LiveIntent.route(q,null,live,memo){
            throw IllegalStateException("local error")
        }.path)
    }

    @Test fun automaticRoutingStillPassesThroughTheRegistryAndRevalidation()=runBlocking {
        val cards=Cards().save(null,Kind.PREFERENCE,"我喜歡黃色風箏",privacy=Privacy.NORMAL)
            .save(null,Kind.PREFERENCE,"我喜歡藍色風箏",privacy=Privacy.NORMAL)
        var reads=0
        val paths=mutableListOf<RecallPath>()
        val agent=LiveMemoryAgent({reads++;cards},{error("no vault")}){error("no embeddings")}
        val f=WorkflowEngine<LiveSuggestion>({0L},{day},{SessionScope("fiction",Mode.LIVE)},
            LiveHarness.policy(setOf(LiveSkill.CARDS),true))
        var now=0L
        suspend fun run(q:String):LiveSuggestion? {
            val t=f.begin(Utterance(++now,q))!!
            return agent.dispatch(f,t,day,0L,routing=live,onRoute={paths.add(it)}).value
        }
        assertNull(run("幫我想想那件事"))
        assertEquals(0,reads)
        assertNotNull(run("我喜歡什麼顏色的風箏"))
        assertNotNull(run("還有別的嗎"))
        assertNull(run("幫我找昨天的走路日記"))
        assertEquals(listOf(RecallPath.REVIEW_DECISION,RecallPath.RULE,RecallPath.FOLLOW,RecallPath.RULE),paths)
        assertEquals(2,reads)
        assertEquals(Stats(),f.stats)
        assertEquals(2,f.snapshot().reads)
    }
}
