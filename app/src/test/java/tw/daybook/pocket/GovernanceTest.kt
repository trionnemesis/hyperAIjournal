package tw.daybook.pocket
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking

class GovernanceTest {
    private val day=LocalDate.of(2027,1,2)
    private val a=Confirmed(UUID.randomUUID(),1,Kind.PREFERENCE,"我喜歡綠色風箏",UUID.randomUUID(),1,Privacy.NORMAL,day.plusDays(1))
    @Test fun eligibility(){
        val local=a.copy(privacy=Privacy.LOCAL)
        val manual=a.copy(privacy=Privacy.MANUAL)
        assertTrue(a.shareable(day))
        assertFalse(a.shareable(day.plusDays(1)))
        assertFalse(local.shareable(day))
        assertTrue(manual.shareable(day))
        assertTrue(Adaptive.recommend(listOf(local,manual),"風箏",day).isEmpty())
        assertEquals(listOf(a),Adaptive.recommend(listOf(a),"我喜歡什麼顏色的風箏",day))
        assertTrue(Adaptive.recommend(listOf(a),"我喜歡什麼茶",day).isEmpty())
        assertTrue(Adaptive.recommend(listOf(a),"風箏",day.plusDays(1)).isEmpty())
    }
    @Test fun partialCaption(){
        assertEquals(listOf(a),Adaptive.recommend(listOf(a),"風 箏",day))
        assertTrue(Adaptive.recommend(listOf(a),"喜 歡",day).isEmpty())
    }
    @Test fun modelMustCite()=runBlocking{
        val r=Adaptive.propose("我不喜歡綠色風箏了。",listOf(a),day){"1,1,1,2"}!!
        assertEquals(a,r.related)
        assertEquals("我不喜歡綠色風箏了。",r.text)
        assertTrue(r.outdated)
        assertNull(Adaptive.propose("原句",listOf(a),day){"9,1,1,0"})
        assertNull(Adaptive.propose("原句",listOf(a),day){"1,1,0,0\n其他"})
    }
    @Test fun backup(){
        val state=Cards(listOf(a),setOf(UUID.randomUUID()))
        val pw="synthetic-phrase-123".toCharArray()
        val b=Portable.seal(state,pw)
        assertFalse(b.decodeToString().contains(a.body))
        assertEquals(state,Portable.open(b,pw))
        assertThrows(Exception::class.java){Portable.open(b,"wrong-password".toCharArray())}
        b[b.lastIndex]=(b.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java){Portable.open(b,pw)}
        assertThrows(Exception::class.java){Portable.open(b.take(12).toByteArray(),pw)}
        assertThrows(Exception::class.java){state.restore(Cards())}
        assertThrows(Exception::class.java){Cards(hidden=state.hidden).restore(state)}
    }
    @Test fun migration(){
        val old=CardCodec.decode(CardCodec.encode(Cards(listOf(a)),1)).rows.single()
        assertEquals(Privacy.MANUAL,old.privacy)
        assertNull(old.until)
        assertEquals(a.body,old.body)
    }
}
