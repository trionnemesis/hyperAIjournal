package tw.daybook.pocket

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ModelDigestTest {
    @Test fun digestCoversLastByteAcrossFullAndPartialBlocks()=runBlocking<Unit> {
        val tmp=File.createTempFile("daybook-proof",".bin")
        try{
            val bytes=ByteArray(3*1024*1024+37){(it*17+it/173).toByte()}
            tmp.writeBytes(bytes)
            val size=tmp.length()
            val expected=MessageDigest.getInstance("SHA-256").digest(bytes)
            withTimeout(5000){
                assertArrayEquals(expected,ModelDigest.read(tmp,size))
                bytes[bytes.lastIndex]++
                tmp.writeBytes(bytes)
                assertFalse(expected.contentEquals(ModelDigest.read(tmp,size)))
                for(wrong in listOf(size-1,size+1,0L)){
                    val error=runCatching {ModelDigest.read(tmp,wrong)}.exceptionOrNull()
                    assertTrue(error is IllegalArgumentException)
                }
            }
        }finally{tmp.delete()}
    }

    @Test fun cancelledDigestCannotDeliverAResult()=runBlocking<Unit>{
        val tmp=File.createTempFile("daybook-proof",".bin")
        try{
            tmp.writeBytes(ByteArray(2097152){42})
            var published=false
            val reader=launch(start=CoroutineStart.UNDISPATCHED){
                ModelDigest.read(tmp,tmp.length())
                published=true
            }
            withTimeout(5000){reader.cancelAndJoin()}
            assertFalse(published)
        }finally{tmp.delete()}
    }
}
