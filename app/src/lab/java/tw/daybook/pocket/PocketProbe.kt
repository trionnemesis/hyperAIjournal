package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDate
import java.util.Base64
import org.json.JSONObject

/** Only synthetic notes. The lab variant cannot access the network or production's signing key. */
internal object PocketProbe {
    suspend fun run(app:Context,step:(String,JSONObject)->Unit){
        check(Space.entries.map{it.title}==listOf("記下來","聊一聊","回顧一下"))
        if(DeviceIdentity.available){
            val decoder=Base64.getUrlDecoder()
            val pub=KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decoder.decode(DeviceIdentity.publicKey())))
            val proof=DeviceIdentity.sign("offline-offer")
            val bytes=listOf("daybook-live-v1",DeviceIdentity.origin,proof.time,proof.nonce,GatewayProof.hash("offline-offer"))
                .joinToString("\n").toByteArray()
            check(Signature.getInstance("SHA256withRSA").run{initVerify(pub);update(bytes);verify(decoder.decode(proof.signature))})
            step("keystore",JSONObject().put("verified",true))
        }
        val today=LocalDate.of(2027,1,2)
        fun note(age:Long,summary:String):MemoryNote {
            val e=Entry(today.minusDays(age).atTime(8,0),Origin.TEXT,"NEVER_INCLUDE")
            return MemoryNote.parse(e.filename,e.markdown(Draft(summary,""),true))!!
        }
        val old=note(150,"公園散步，走了兩公里。")
        val recent=note(1,"公園散步，走了三公里。")
        val middle=note(30,"公園散步，停下來看花。")
        val forgotten=note(20,"公園散步，排除。")
        val shelf=Cards(hidden=setOf(forgotten.id)).filter(MemoryShelf(listOf(old,recent,forgotten),emptySet()))
        val year=checkNotNull(PocketAgent.review(today,shelf).plan)
        check(year.days==365 && forgotten !in year.items)
        val full=shelf.copy(notes=shelf.notes+middle)
        val plan=checkNotNull(PocketAgent.review(today,full).plan)
        check(plan.days==90 && old !in plan.items && plan.items.size==2)
        val start=elapsedRealtime()
        val review=PersonalRunner(app).execute(plan){}
        check(review.pair.first==middle && review.pair.second==recent)
        check("NEVER_INCLUDE" !in review.markdown("") && plan.matches(today,full) && !plan.matches(today,shelf))
        step("agent",JSONObject().put("selected",plan.days).put("extended",year.days)
            .put("sources",review.memories.size).put("accepted",review.accepted).put("elapsed",elapsedRealtime()-start))
    }
}
