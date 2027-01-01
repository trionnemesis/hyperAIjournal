package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EncoderTest {
    @Test fun bertSegmentsChineseAndUsesGreedyWordPiecesWithoutExecutingSpecialTokens(){
        val pieces=BertPieces(listOf("[PAD]","[UNK]","[CLS]","[SEP]","今","天","ai","##lab","a","##i","!"))
        assertArrayEquals(longArrayOf(2,4,5,6,7,10,3),pieces.ids("今天 ailab !"))
        assertArrayEquals(longArrayOf(2,1,3),pieces.ids("ailabs"))
        assertEquals(1,pieces.ids("[CLS]今天").count { it==2L })
        assertArrayEquals(longArrayOf(2,4,5,3),pieces.ids("今\u0000天"))
        assertEquals(512,pieces.ids("天".repeat(900)).size)
        assertEquals(3L,pieces.ids("天".repeat(900)).last())
    }
    @Test fun shippedAssetsMatchPinnedVersion(){
        val dir=listOf(File("src/main/assets/bge"),File("app/src/main/assets/bge")).first {it.isDirectory}
        val vocab=File(dir,"vocab.txt").readBytes()
        assertEquals(EncoderAssets.VOCAB_SHA,EncoderAssets.sha(vocab))
        assertEquals(EncoderAssets.MODEL_SHA,EncoderAssets.sha(File(dir,"bge-q8.onnx").readBytes()))
        val pieces=BertPieces(vocab.decodeToString().lineSequence().toList())
        val ids=pieces.ids("圖書館")
        assertEquals(5,ids.size)
        assertEquals(101L,ids.first())
        assertEquals(102L,ids.last())
        // U+2028 is a token in this vocabulary. It is not a line delimiter.
        assertArrayEquals(longArrayOf(101,2769,102),pieces.ids("我"))
        assertFalse(ids.contains(100L))
    }
    @Test fun vectorMathRejectsInvalidData(){
        val vector=Vectors.normalize(floatArrayOf(3f,4f))
        assertEquals(1f,Vectors.cosine(vector,vector),0.0001f)
        assertEquals(0f,Vectors.cosine(vector,floatArrayOf(-.8f,.6f)),0.0001f)
        assertThrows(IllegalArgumentException::class.java){Vectors.normalize(floatArrayOf(0f))}
        assertThrows(IllegalArgumentException::class.java){Vectors.normalize(floatArrayOf(Float.NaN))}
        assertThrows(IllegalArgumentException::class.java){Vectors.cosine(vector,floatArrayOf(0f))}
    }
}
