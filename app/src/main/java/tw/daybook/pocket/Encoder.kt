package tw.daybook.pocket

import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.sqrt

internal object EncoderAssets {
    const val DIM=512
    const val MODEL_SHA="15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc"
    const val VOCAB_SHA="45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"
    fun sha(bytes:ByteArray):String {
        val digits="0123456789abcdef"
        return buildString(64) {
            MessageDigest.getInstance("SHA-256").digest(bytes).forEach {
                val b=it.toInt() and 255
                append(digits[b ushr 4]);append(digits[b and 15])
            }
        }
    }
}

/** BERT basic tokenization and greedy WordPiece for the pinned cased Chinese vocabulary. */
internal class BertPieces(terms:List<String>) {
    private val vocab=terms.withIndex().associate { it.value to it.index.toLong() }
    private val cls=vocab.getValue("[CLS]")
    private val sep=vocab.getValue("[SEP]")
    private val unk=vocab.getValue("[UNK]")
    private fun single(c:Int):Boolean {
        if(c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126 ||
            c in 0x3400..0x4dbf || c in 0x4e00..0x9fff || c in 0xf900..0xfaff ||
            c in 0x20000..0x2ceaf || c in 0x2f800..0x2fa1f) return true
        return when(Character.getType(c).toByte()) {
            Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.CONNECTOR_PUNCTUATION, Character.OTHER_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION -> true
            else -> false
        }
    }
    private fun breakWord(word:String,out:MutableList<Long>) {
        if(word.isEmpty()) return
        if(word.length>100){out.add(unk);return}
        val initial=out.size
        var start=0
        while(start<word.length) {
            var end=word.length
            var id:Long?=null
            while(end>start) {
                val key=if(start==0)word.substring(0,end) else "##"+word.substring(start,end)
                id=vocab[key]
                if(id!=null) break
                end--
            }
            if(id==null) {
                out.subList(initial,out.size).clear()
                out.add(unk)
                return
            }
            out.add(id)
            start=end
        }
    }
    fun ids(input:String):LongArray {
        val text=Normalizer.normalize(input,Normalizer.Form.NFC)
        val ids=mutableListOf(cls)
        val word=StringBuilder()
        fun flush() { if(word.isNotEmpty()){ breakWord(word.toString(),ids);word.setLength(0) } }
        var i=0
        while(i<text.length && ids.size<511) {
            val c=text.codePointAt(i)
            i+=Character.charCount(c)
            when {
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> flush()
                c==0xfffd || Character.isISOControl(c) || Character.getType(c)==Character.FORMAT.toInt() -> Unit
                single(c) -> { flush();ids.add(vocab[String(Character.toChars(c))] ?: unk) }
                else -> word.appendCodePoint(c)
            }
        }
        flush()
        if(ids.size>511) ids.subList(511,ids.size).clear()
        ids.add(sep)
        return ids.toLongArray()
    }
}

internal object Vectors {
    fun normalize(data:FloatArray):FloatArray {
        val norm=sqrt(data.sumOf { it.toDouble()*it })
        require(norm.isFinite() && norm>1e-10)
        return FloatArray(data.size) { (data[it]/norm).toFloat() }
    }
    /** Inputs are the unit vectors returned by SentenceEncoder. */
    fun cosine(a:FloatArray,b:FloatArray):Float {
        require(a.size==b.size && a.isNotEmpty())
        var dot=0.0
        for(i in a.indices) dot+=a[i].toDouble()*b[i]
        require(dot.isFinite())
        return dot.toFloat().coerceIn(-1f,1f)
    }
}

internal fun interface SentenceEncoder:AutoCloseable {
    fun encode(text:String):FloatArray
    override fun close() {}
}
