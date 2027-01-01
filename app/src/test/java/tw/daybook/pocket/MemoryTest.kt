package tw.daybook.pocket

import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class MemoryTest {
    private val today=LocalDate.of(2027,1,1)
    private fun item(days:Long, summary:String, plan:String="", origin:Origin=Origin.TEXT, hour:Int=12):Pair<String,String> {
        val note=Entry(today.minusDays(days).atTime(hour,0),origin,"不該被找到的私密錄音原文",UUID.randomUUID())
        return note.filename to note.markdown(Draft(summary,plan),true)
    }

    @Test fun onlyRecognizedNotesAndSectionsAreSearchable() {
        val first=item(2,"晚餐後去河堤散步。","買牛奶",Origin.LIVE)
        val files=mapOf(first,item(0,"河堤的白鷺鷥",origin=Origin.DICTATION),item(1,"河堤",origin=Origin.DEMO),
            item(2,"河堤",origin=Origin.PARTIAL),"unrelated.md" to first.second, "2027-01-01-拾日反思.md" to "河堤")
        var opens=0
        val shelf=MemoryShelf.read(files.keys) { name -> opens++;files.getValue(name).toByteArray() }
        assertEquals(4,opens)
        assertEquals(2,shelf.notes.size)
        assertEquals(2,shelf.excluded)
        assertTrue(today in shelf.reflected)
        val search=NoteSearch(shelf.notes)
        assertEquals(2,search.find("河堤").size)
        assertEquals(first.first,search.find("牛奶").single().file)
        assertTrue(search.find("私密錄音").isEmpty())
        assertEquals(1,search.find("河堤",today.minusDays(1),today).size)
        assertEquals(1,search.find("2026-12-30 河堤").size)
        assertTrue(search.find("不可能命中").isEmpty())
    }

    @Test fun freshReadForgetsDeletedFilesAndRespectsCjkAndLatin() {
        val files=mutableMapOf(item(5,"練習 Kotlin，去了臺北"),item(1,"下午在台北車站散步"),item(0,"讀完一本小説"))
        fun find(q:String)=NoteSearch(MemoryShelf.read(files.keys){files[it]?.toByteArray()}.notes).find(q)
        assertEquals(2,find("台北").size)
        assertEquals(1,find("ＫＯＴＬＩＮ").size)
        assertEquals(today,find("").first().day)
        files.remove(find("kotlin").single().file)
        assertTrue(find("kotlin").isEmpty())
        assertTrue(find("!!!").isEmpty())
    }

    @Test fun rejectMalformedIdSizePathAndDuplicateMetadata() {
        val (file,md)=item(0,"瑜伽")
        assertNull(MemoryNote.parse("../$file",md))
        assertNull(MemoryNote.parse(file,md.replace("source: local","source: local\nsource: live")))
        assertNull(MemoryNote.parse(file,md.replace("entry_id: ","entry_id: 000")))
        assertNull(MemoryNote.parse(file,md.replace("date: 2027","date: 2026")))
        assertNull(MemoryNote.parse(file,md.replace("## 今天想留下的事","## 我的原文")))
        val huge=MemoryShelf.read(listOf(file)) { ByteArray(MemoryShelf.MAX_BYTES+1) }
        assertTrue(huge.notes.isEmpty())
        assertEquals(1,huge.skipped)
        assertEquals(1,MemoryShelf.read(listOf(file)) { null }.skipped)
    }

    @Test fun fieldDecodingAndRankingPreserveMeaning() {
        val exact=item(4,"在河堤散步 & 喝咖啡！[無連結]")
        val partial=item(0,"在河堤附近喝水，晚上散步")
        val notes=listOf(exact,partial).map { MemoryNote.parse(it.first,it.second)!! }
        val result=NoteSearch(notes).find("河堤散步")
        assertEquals(exact.first,result.first().file)
        assertEquals("在河堤散步 & 喝咖啡！[無連結]",result.first().summary)
        assertEquals(1,NoteSearch(notes).find("喝咖啡").size)
    }

    @Test fun boundedLatestSelectionAndFreshness() {
        val files=(0..MemoryShelf.MAX_FILES).associate { item(it.toLong(),"散步是今天的重點") }
        val shelf=MemoryShelf.read(files.keys.reversed()){files[it]?.toByteArray()}
        assertTrue(shelf.limited)
        assertEquals(MemoryShelf.MAX_FILES,shelf.notes.size)
        assertEquals(today,shelf.notes.first().day)
        assertEquals(MemoryShelf.MAX_FILES,shelf.notes.distinctBy{it.file}.size)
        assertEquals(20,NoteSearch(shelf.notes).find("散步").size)
    }
    @Test fun inputMethodSpacingDoesNotHideLatinNames() {
        val (file,md)=item(0,"整理 RiverAlbum 的照片。")
        val search=NoteSearch(listOf(MemoryNote.parse(file,md)!!))
        assertEquals(1,search.find("river Album").size)
        assertEquals(1,search.find("riveralbum").size)
    }
}
