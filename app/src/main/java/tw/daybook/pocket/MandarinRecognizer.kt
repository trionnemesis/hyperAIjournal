package tw.daybook.pocket

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.icu.text.Transliterator
import java.io.DataInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlinx.coroutines.*

/** Short Mandarin questions. No recognizer service, downloadable code or acoustic profile. */
internal class MandarinRecognizer(private val app:Context) {
    companion object {
        private const val SHA="32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8"
        private const val SIZE=62666860
    }
    private val models=SpeechSession {
        val env=OrtEnvironment.getEnvironment().also {it.setTelemetry(false)}
        load(env)
    }
    private val decoder by lazy {ByteCtc(app.assets.open("zipformer/tokens.txt").use {it.readBytes()})}
    private val traditional by lazy {Transliterator.getInstance("Hans-Hant")}
    private val reviewer:MandarinReview? by lazy {
        try{
            val simple=Transliterator.getInstance("Hant-Hans")
            val lex=MeloLexicon(app.assets.open("melo/lexicon.bin").use {it.readBytes()})
            MandarinReview(lex){simple.transliterate(it)}
        }catch(_:Exception){null}
    }
    suspend fun prepare()=models.borrow {decoder;traditional;reviewer;Unit}
    fun suggest(raw:String,plan:RecallQuery,notes:List<MemoryNote>,active:()->Unit)=
        reviewer?.suggest(raw,plan,notes,active)
    fun detach()=models.detach()
    private var current:OrtSession.RunOptions?=null
    @Synchronized private fun active(run:OrtSession.RunOptions?){current=run}
    @Synchronized fun cancel(){runCatching {current?.setTerminate(true)}}

    private fun load(env:OrtEnvironment):OrtSession {
        val data=ByteArray(SIZE)
        DataInputStream(app.assets.open("zipformer/model.int8.onnx")).use {
            it.readFully(data)
            check(it.read()==-1 && EncoderAssets.sha(data)==SHA)
        }
        return OrtSession.SessionOptions().use {o->
            o.setIntraOpNumThreads(2)
            o.setInterOpNumThreads(1)
            // A short clip pays the graph startup cost only once. Avoid repeated optimization.
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            env.createSession(data,o)
        }
    }
    suspend fun reading(wav:ByteArray):VoiceReading=withTimeout(30000){
        val job=currentCoroutineContext()
        val env=OrtEnvironment.getEnvironment().also {it.setTelemetry(false)}
        job.ensureActive()
        var rescue=false
        var recovered=false
        var options=emptyList<String>()
        val text=models.borrow {model->
            fun infer(padding:ClipPadding):String {
                job.ensureActive()
                rescue=padding==ClipPadding.RESCUE
                val features=MandarinFeatures.extract(wav,padding){job.ensureActive()}
                val frames=features.size.toLong()/MandarinFeatures.DIM
                return try{
                    val shape=longArrayOf(1,frames,MandarinFeatures.DIM.toLong())
                    OnnxTensor.createTensor(env,FloatBuffer.wrap(features),shape).use {x->
                        OnnxTensor.createTensor(env,LongBuffer.wrap(longArrayOf(frames)),longArrayOf(1)).use {n->
                            OrtSession.RunOptions().use {run->
                                active(run)
                                try{
                                    job.ensureActive()
                                    model.run(mapOf("x" to x,"x_lens" to n),run).use {result->
                                        job.ensureActive()
                                        val logits=result[0] as OnnxTensor
                                        val size=(result[1] as OnnxTensor).longBuffer[0]
                                        val dims=logits.info.shape
                                        check(dims.size==3 && dims[0]==1L && dims[2]==ByteCtc.DIM.toLong() &&
                                            size in 1L..dims[1] && dims[1]<=700)
                                        val scores=logits.floatBuffer
                                        try{
                                            val result=decoder.decode(scores.duplicate(),size.toInt())
                                            options=decoder.nearby(scores,size.toInt())
                                            result
                                        }
                                        catch(e:ByteCtc.Incomplete){
                                            if(padding!=ClipPadding.SHIFTED)throw e
                                            decoder.recover(scores,size.toInt()).also {recovered=true}
                                        }
                                    }
                                }finally{active(null)}
                            }
                        }
                    }
                }finally{features.fill(0f)}
            }
            // Only if both alignments and the bounded UTF-8 repair fail, try one last
            // strict alignment at +30 ms. Never splice transcripts, always flag a rescue.
            ClipPadding.read(::infer)
        }
        job.ensureActive()
        val raw=SpeechText.question(traditional.transliterate(text))
        (reviewer?.check(raw,options.map {traditional.transliterate(it).trim()}) ?: VoiceReading(raw)).copy(recovered=recovered || rescue,rescue=rescue)
    }
}
