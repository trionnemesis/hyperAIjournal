package tw.daybook.pocket
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PersistentTest {
    private val source=UUID.randomUUID()
    private val original=Cards().save(null,Kind.PREFERENCE,"舊習慣",source)
    private val first=original.rows.single()
    @Test fun revisionAndForget(){
        val edited=original.save(first,Kind.PLAN,"新的安排")
        assertNull(edited.current(first))
        assertEquals(2,edited.rows.single().version)
        assertEquals("新的安排",edited.current(edited.rows.single()))
        assertTrue(source in edited.hidden)
        assertThrows(IllegalStateException::class.java){edited.forget(first)}
        assertThrows(IllegalStateException::class.java){edited.save(first,Kind.PLAN,"舊的")}
        val gone=edited.forget(edited.rows.single())
        assertTrue(gone.rows.isEmpty())
        assertTrue(source in gone.hidden)
        assertThrows(IllegalStateException::class.java){gone.save(null,Kind.PLAN,"舊習慣",source)}
    }
    @Test fun invalidText(){
        for(s in listOf(""," ","a\nb","a\u202eb","x".repeat(121),"\uD800"))
            assertThrows(IllegalArgumentException::class.java){Cards().save(null,Kind.PLAN,s)}
    }
    @Test fun noImplicitDuplicates(){
        assertThrows(IllegalStateException::class.java){original.save(null,Kind.PLAN,"另一張",source)}
        assertTrue(original.forget(first).hidden.contains(source))
        val typed=Cards().save(null,Kind.PLAN,"散步")
        assertTrue(typed.forget(typed.rows.single()).hidden.isEmpty())
    }
}
