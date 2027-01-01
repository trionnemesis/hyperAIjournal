package tw.daybook.pocket

import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class MandarinTest {
    private fun sample():ByteArray {
        val pcm=ShortArray(16000){i->(i*31%2800-1400).toShort()}
        return Dictation.wave(pcm,pcm.size)
    }
    private fun words():ByteArray = listOf("src/main/assets/zipformer/tokens.txt",
        "app/src/main/assets/zipformer/tokens.txt").map {File(it)}.first(File::isFile).readBytes()

    @Test fun melMatchesIndependentDftAtBothEdgesAndInterior(){
        val x=MandarinFeatures.extract(sample())
        assertEquals(8000,x.size)
        fun frame(i:Int,vararg expected:Double) {
            listOf(0,1,17,62,79).forEachIndexed {j,k->assertEquals(expected[j],x[80*i+k].toDouble(),.0002)}
        }
        frame(0,-7.598567,-6.58498,-4.0490265,-3.1391494,-2.671616)
        frame(20,-11.247026,-14.963997,-3.269109,-2.8152106,-2.3581226)
        frame(99,-8.8100815,-7.7858543,-3.7006342,-2.8514285,-2.4683623)
        assertTrue(x.all {it.isFinite()})
        val padded=MandarinFeatures.extract(sample(),ClipPadding.STANDARD)
        assertEquals(140*80,padded.size)
        assertArrayEquals(x.copyOfRange(2*80,98*80),padded.copyOfRange(18*80,114*80),0f)
        assertTrue(padded.take(80).all{it< -15f} && padded.takeLast(80).all{it< -15f})
        val shifted=MandarinFeatures.extract(sample(),ClipPadding.SHIFTED)
        assertArrayEquals(x.copyOfRange(2*80,98*80),shifted.copyOfRange(12*80,108*80),0f)
    }
    @Test fun singleBoundedRescueOnlyForIncompleteBytes(){
        val calls=mutableListOf<ClipPadding>()
        fun trial(n:Int)=ClipPadding.read {padding->
            calls.add(padding)
            if(calls.size<n)throw ByteCtc.Incomplete()
            "完成"
        }
        for(n in 1..3){
            calls.clear()
            assertEquals("完成",trial(n))
            assertEquals(n,calls.size)
        }
        assertEquals(listOf(ClipPadding.STANDARD,ClipPadding.SHIFTED,ClipPadding.RESCUE),calls)
        val third=MandarinFeatures.extract(sample(),ClipPadding.RESCUE)
        val input=MandarinFeatures.extract(sample())
        assertEquals(140*80,third.size)
        assertArrayEquals(input.copyOfRange(2*80,98*80),third.copyOfRange(21*80,117*80),0f)
        calls.clear()
        assertThrows(ByteCtc.Incomplete::class.java){trial(4)}
        assertEquals(3,calls.size)
        calls.clear()
        assertThrows(CancellationException::class.java){ClipPadding.read {calls.add(it);throw CancellationException()}}
        assertThrows(IllegalArgumentException::class.java){ClipPadding.read {calls.add(it);throw IllegalArgumentException()}}
        assertEquals(listOf(ClipPadding.STANDARD,ClipPadding.STANDARD),calls)
    }
    @Test fun malformedPcmOrCancellationStopsBeforeDecode(){
        for(bytes in listOf(ByteArray(1),ByteArray(44000),sample().copyOf(5000),sample().apply{this[22]=2},
            sample().apply{this[24]=3})){
            assertThrows(IllegalArgumentException::class.java){MandarinFeatures.extract(bytes)}
        }
        assertThrows(CancellationException::class.java){MandarinFeatures.extract(sample()){throw CancellationException()}}
    }
    @Test fun ctcMergesAdjacentRepeatsPreservingBlankSeparatedCharacters(){
        val decoder=ByteCtc(words())
        fun matrix(vararg ids:Int)=FloatBuffer.wrap(FloatArray(ids.size*1000){i->if(ids[i/1000]==i%1000)1f else -2f})
        assertEquals("我我的",decoder.decode(matrix(14,14,0,14,3,3,4),6))
        assertThrows(IllegalArgumentException::class.java){decoder.decode(matrix(0,0,0),3)}
        assertThrows(IllegalArgumentException::class.java){decoder.decode(matrix(2,14),2)}
        assertThrows(ByteCtc.Incomplete::class.java){decoder.decode(matrix(5,0,14),3)}
        assertThrows(IllegalArgumentException::class.java){decoder.decode(matrix(0),2)}
        assertThrows(IllegalArgumentException::class.java){decoder.decode(matrix(3).put(0,Float.NaN),1)}
        assertThrows(IllegalArgumentException::class.java){ByteCtc(words().apply{this[7]=8})}
    }
}
