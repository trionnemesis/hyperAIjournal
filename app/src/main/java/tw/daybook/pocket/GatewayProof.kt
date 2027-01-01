package tw.daybook.pocket

import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64

/** Domain separation and SDP binding match gateway/private.mjs. No credentials go to the WebView. */
internal object GatewayProof {
    private val domain=Regex("""https://daybook-[0-9a-f]{12}\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.workers\.dev""")
    private val random=SecureRandom()
    private val encoder=Base64.getUrlEncoder().withoutPadding()
    class Proof(val time:Long,val nonce:String,val digest:String,val signature:String)
    fun accepts(origin:String)=domain.matches(origin)
    fun encode(bytes:ByteArray):String=encoder.encodeToString(bytes)
    fun hash(s:String):String=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHexString()
    fun issue(origin:String,sdp:String,key:PrivateKey,time:Long=System.currentTimeMillis()):Proof {
        require(accepts(origin) && sdp.length in 1..65536)
        val nonce=encode(ByteArray(16).also(random::nextBytes))
        val digest=hash(sdp)
        val message=listOf("daybook-live-v1",origin,time,nonce,digest).joinToString("\n")
        val signature=Signature.getInstance("SHA256withRSA").run {
            initSign(key)
            update(message.toByteArray())
            encode(sign())
        }
        return Proof(time,nonce,digest,signature)
    }
}
