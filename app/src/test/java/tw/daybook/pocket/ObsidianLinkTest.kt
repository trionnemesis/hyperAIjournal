package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test

class ObsidianLinkTest {
    private val file = "2027-01-01-120102-拾日-abcd1234.md"
    private val folder = "Documents/Daybook-PoC"
    private val storage = "/storage/emulated/0"

    @Test fun rootOpensVaultAndNoteWithoutTheAbsolutePath() {
        val link = obsidianLink(folder, file, true, storage)
        assertEquals("obsidian://open?vault=Daybook-PoC&file=2027-01-01-120102-%E6%8B%BE%E6%97%A5-abcd1234", link)
        assertFalse(link!!.contains("path="))
    }

    @Test fun reservedCharactersAreDataNotNewParameters() {
        val link = obsidianLink("Documents/拾日 & file=abc+%", file, true, null)
        assertEquals("obsidian://open?vault=%E6%8B%BE%E6%97%A5%20%26%20file%3Dabc%2B%25&file=2027-01-01-120102-%E6%8B%BE%E6%97%A5-abcd1234",link)
    }

    @Test fun nestedFolderDoesNotAssumeItsOwnVaultName() {
        assertEquals("obsidian://open?path=%2Fstorage%2Femulated%2F0%2FDocuments%2FDaybook-PoC%2FJournal%2F2027-01-01-120102-%E6%8B%BE%E6%97%A5-abcd1234.md",
            obsidianLink("$folder/Journal",file,false,storage))
        assertNull(obsidianLink(folder, file, false, null))
    }

    @Test fun malformedDisplayNameCannotTargetAnotherNote() {
        for (name in listOf("", ".md", "../other.md", "sub/note.md", "sub\\note.md", "evil\n.md", "log.zip", "#hidden.md", "a^b.md")) {
            assertNull(obsidianLink(folder,name,true,storage))
        }
        for (badFolder in listOf("", "/Documents/test", "Docs/../Private", "Test//Sub", ".obsidian")) {
            assertNull(obsidianLink(badFolder,file,false,storage))
        }
    }
}
