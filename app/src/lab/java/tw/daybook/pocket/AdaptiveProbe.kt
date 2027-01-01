package tw.daybook.pocket
import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import android.os.SystemClock.elapsedRealtime

internal object AdaptiveProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        val day=LocalDate.of(2027,1,2)
        val old=Cards().save(null,Kind.PREFERENCE,"我喜歡藍色風箏。",privacy=Privacy.NORMAL)
        val c=old.rows.single()
        val state=old.save(null,Kind.PLAN,"風箏活動已結束",until=day).save(null,Kind.FACT,"風箏的地址",privacy=Privacy.LOCAL)
        check(Adaptive.recommend(state.rows,"我喜歡什麼顏色的風箏？",day)==listOf(c))
        val pw="synthetic-local-check".toCharArray()
        val blob=Portable.seal(state,pw)
        val store=CardStore(app,"backup100-"+java.util.UUID.randomUUID())
        val restored=Portable.open(blob,pw)
        check(store.update{it.restore(restored)}==state)
        check(store.read()==state)
        check(runCatching{store.update{it.restore(restored)}}.isFailure)
        blob[blob.lastIndex]=(blob.last().toInt() xor 1).toByte()
        check(runCatching{Portable.open(blob,pw)}.isFailure)
        check(Adaptive.recommend(state.rows,"我喜欢什么颜色的风 筝？",day)==listOf(c))
        step("governance",JSONObject().put("recommended",1).put("restored",3))
        val start=elapsedRealtime()
        ModelFile.verify(app)
        LocalModel(app,false).use{ engine->
            engine.start()
            val choice=Adaptive.propose("我現在改喜歡綠色風箏，不再喜歡藍色風箏。",state.rows,day){engine.infer(it).text}
            step("candidate",JSONObject().put("valid",choice!=null).put("conflict",choice?.related==c)
                .put("modelConflict",choice?.modelConflict).put("elapsed",elapsedRealtime()-start))
            check(choice?.related==c && !choice.outdated)
            val expired=Adaptive.propose("上週的風箏展已經結束，原本的參觀計畫已取消。",state.rows,day){engine.infer(it).text}
            step("expiry",JSONObject().put("detected",expired?.outdated==true).put("modelExpired",expired?.modelExpired))
            check(expired?.outdated==true)
        }
    }
}
