package tw.daybook.pocket

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.icu.text.Transliterator
import java.nio.LongBuffer
import java.text.Normalizer

/** No file imports or URL parameters. The APK supplies a fixed model and tokenizer. */
internal class BgeEncoder(app:Context):SentenceEncoder {
    private val env=OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }
    private val pieces:BertPieces
    private val session:OrtSession
    private val simplify=runCatching { Transliterator.getInstance("Hant-Hans") }.getOrNull()
    val hasSimplifier get()=simplify!=null
    init {
        fun asset(file:String,digest:String):ByteArray {
            val bytes=app.assets.open("bge/$file").use { it.readBytes() }
            check(EncoderAssets.sha(bytes)==digest)
            return bytes
        }
        val words=asset("vocab.txt",EncoderAssets.VOCAB_SHA).decodeToString().lineSequence()
            .filter { it.isNotEmpty() }.toList()
        check(words.size==21128)
        pieces=BertPieces(words)
        val weights=asset("bge-q8.onnx",EncoderAssets.MODEL_SHA)
        session=OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            env.createSession(weights,options)
        }
    }
    override fun encode(text:String):FloatArray {
        val norm=Normalizer.normalize(text,Normalizer.Form.NFKC)
        val ids=pieces.ids(simplify?.transliterate(norm) ?: norm)
        require(ids.size in 3..512)
        val shape=longArrayOf(1,ids.size.toLong())
        val tensors=mutableMapOf<String,OnnxTensor>()
        try {
            for(name in session.inputNames) {
                val data=when(name) {
                    "input_ids" -> ids
                    "attention_mask" -> LongArray(ids.size){1L}
                    "token_type_ids" -> LongArray(ids.size)
                    else -> error("Unsupported encoder input")
                }
                tensors[name]=OnnxTensor.createTensor(env,LongBuffer.wrap(data),shape)
            }
            session.run(tensors).use { result ->
                val output=(result[0] as OnnxTensor)
                val size=output.info.shape
                check(size.size==3 && size[0]==1L && size[1]==ids.size.toLong() &&
                    size[2]==EncoderAssets.DIM.toLong())
                val first=FloatArray(EncoderAssets.DIM)
                output.floatBuffer.get(first)
                return Vectors.normalize(first)
            }
        } finally {
            tensors.values.forEach { it.close() }
            ids.fill(0)
        }
    }
    override fun close() {session.close()}
}
