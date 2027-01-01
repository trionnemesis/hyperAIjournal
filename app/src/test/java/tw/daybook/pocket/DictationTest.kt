package tw.daybook.pocket

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DictationTest {
    @Test fun wavIsMono16Bit16kWithExactSamplesAndHeader() {
        val pcm = ShortArray(16000) { if (it % 2 == 0) 2400 else -2400 }
        val bytes = Dictation.wave(pcm, 12000)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals("WAVEfmt ", String(bytes, 8, 8))
        assertEquals(24036, data.getInt(4))
        assertEquals(1, data.getShort(20).toInt())
        assertEquals(1, data.getShort(22).toInt())
        assertEquals(16000, data.getInt(24))
        assertEquals(16, data.getShort(34).toInt())
        assertEquals("data", String(bytes, 36, 4))
        assertEquals(24000, data.getInt(40))
        assertEquals(24044, bytes.size)
        assertEquals(-2400, data.getShort(46).toInt())
    }
    @Test fun noSilentSingleClickOrInvalidAudio() {
        val buf = ShortArray(16000)
        assertThrows(IllegalArgumentException::class.java) { Dictation.wave(buf, buf.size) }
        buf[500] = Short.MAX_VALUE
        assertThrows(IllegalArgumentException::class.java) { Dictation.wave(buf, buf.size) }
        assertThrows(IllegalArgumentException::class.java) { Dictation.wave(buf, 512) }
        assertThrows(IllegalArgumentException::class.java) { Dictation.wave(buf, buf.size+1) }
        assertThrows(IllegalArgumentException::class.java) { Dictation.wave(ShortArray(400001){3000},400001) }
    }
    @Test fun noTranscriptFabricatedOrSilentTruncation() {
        assertEquals("既有文字\n我想去圖書館。",Dictation.append("既有文字","  我想去圖書館。 "))
        assertThrows(IllegalArgumentException::class.java) { Dictation.append("x","") }
        assertThrows(IllegalArgumentException::class.java) { Dictation.append("x","[BLANK_AUDIO]") }
        assertThrows(IllegalArgumentException::class.java) { Dictation.append("x","<|audio|>") }
        assertThrows(IllegalArgumentException::class.java) { Dictation.append("一".repeat(5999),"再見") }
    }
}
