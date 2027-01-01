package tw.daybook.pocket

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class GatewayProofTest {
    private val base="https://daybook-0123456789ab.example.workers.dev"
    @Test fun onlyFixedTlsOrigin(){
        assertTrue(GatewayProof.accepts(base))
        for(bad in listOf("",base+"/",base+":8443",base+"?a=1",base+".evil.example",base.replace("https","http"),
            base.replace("example","@example"),"https://127.0.0.1",base.replace("example","example.test")))
            assertFalse(GatewayProof.accepts(bad))
    }
    @Test fun proofBoundToSdpAndDevice(){
        val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        val a=GatewayProof.issue(base,"sdp",pair.private,1000)
        val b=GatewayProof.issue(base,"sdp",pair.private,1000)
        assertNotEquals(a.nonce,b.nonce)
        assertEquals(22,a.nonce.length)
        assertEquals(342,a.signature.length)
        fun check(body:String)=Signature.getInstance("SHA256withRSA").run{
            initVerify(pair.public)
            update(body.toByteArray())
            verify(Base64.getUrlDecoder().decode(a.signature))
        }
        val message=listOf("daybook-live-v1",base,1000,a.nonce,GatewayProof.hash("sdp")).joinToString("\n")
        assertTrue(check(message))
        assertFalse(check(message+"x"))
        assertFalse(check(message.replace("1000","1001")))
        assertThrows(IllegalArgumentException::class.java){GatewayProof.issue(base+".evil","sdp",pair.private,1000)}
    }
}
