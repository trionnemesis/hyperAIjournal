package tw.daybook.pocket

import android.content.Context
import android.icu.text.Transliterator
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import java.io.DataInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlinx.coroutines.*

/** Single local speaker. No binder to a system voice engine and no online fallback. */
internal class MeloSynth(context:Context,threads:Int=4,
    optimization:OrtSession.SessionOptions.OptLevel=OrtSession.SessionOptions.OptLevel.NO_OPT
):AutoCloseable {
    companion object {
        const val RATE=44100
        const val HASH="f085f5079e05f039b800aeb542f5253c26a303211b0c6465d0d9387977855a63"
    }
    private val env=OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }
    private val lex=MeloLexicon(context.assets.open("melo/lexicon.bin").use {it.readBytes()})
    private val simplified=Transliterator.getInstance("Hant-Hans")
    private val session:OrtSession
    private val active=mutableSetOf<OrtSession.RunOptions>()
    init {
        val weights=ByteArray(53517430)
        DataInputStream(context.assets.open("melo/melo-q8.onnx")).use {
            it.readFully(weights)
            check(it.read()==-1 && EncoderAssets.sha(weights)==HASH)
        }
        session=OrtSession.SessionOptions().use {options->
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(optimization)
            env.createSession(weights,options)
        }
    }

    fun cancel()=synchronized(active){active.forEach {runCatching {it.setTerminate(true)}}}

    suspend fun synthesize(text:String,parallel:Boolean=true):ShortArray {
        val chunks=lex.chunks(simplified.transliterate(SpeechText.normalize(text)))
        val parts=arrayOfNulls<ShortArray>(chunks.size)
        val width=if(parallel)2 else 1
        var count=0
        try {
            // CPU calls share immutable weights. Distinct RunOptions, inputs and output slots.
            // A scope always joins both workers before clearing buffers or closing a session.
            for(start in chunks.indices step width){
                val end=minOf(start+width,chunks.size)
                coroutineScope {
                    for(index in start until end)launch(Dispatchers.Default) {
                        ensureActive()
                        parts[index]=generate(chunks[index])
                    }
                }
                for(index in start until end)count+=requireNotNull(parts[index]).size
                check(count<=RATE*70)
            }
            currentCoroutineContext().ensureActive()
            val result=ShortArray(count)
            var start=0
            for(buf in parts){requireNotNull(buf).copyInto(result,start);start+=buf.size}
            return result
        }finally{
            parts.forEach {it?.fill(0)}
            chunks.forEach {it.phones.fill(0);it.tones.fill(0)}
        }
    }
    private suspend fun generate(part:SpeechUnits):ShortArray {
        val tensors=linkedMapOf<String,OnnxTensor>()
        val n=part.phones.size.toLong()
        fun longs(name:String,value:LongArray,shape:LongArray=longArrayOf(1)) {
            tensors[name]=OnnxTensor.createTensor(env,LongBuffer.wrap(value),shape)
        }
        fun scalar(name:String,value:Float){
            tensors[name]=OnnxTensor.createTensor(env,FloatBuffer.wrap(floatArrayOf(value)),longArrayOf(1))
        }
        try {
            longs("x",part.phones,longArrayOf(1,n))
            longs("x_lengths",longArrayOf(n))
            longs("tones",part.tones,longArrayOf(1,n))
            longs("sid",longArrayOf(1))
            scalar("noise_scale",.5f)
            scalar("length_scale",1.09f)
            scalar("noise_scale_w",.31f)
            OrtSession.RunOptions().use {run->
                synchronized(active){active.add(run)}
                try{
                    currentCoroutineContext().ensureActive()
                    session.run(tensors,run).use {result->
                        val out=result[0] as OnnxTensor
                        val shape=out.info.shape
                        require(shape.size==3 && shape[0]==1L && shape[1]==1L && shape[2] in 1L..25L*RATE)
                        val audio=FloatArray(shape[2].toInt())
                        try {
                            out.floatBuffer.get(audio)
                            return SpeechText.pcm(audio)
                        } finally {audio.fill(0f)}
                    }
                }catch(e:OrtException){
                    // setTerminate(true) interrupts an in-flight native run. Only translate the
                    // failure if this worker was already cancelled. Propagate genuine ORT errors.
                    currentCoroutineContext().ensureActive()
                    throw e
                }finally{synchronized(active){active.remove(run)}}
            }
        }finally{tensors.values.forEach {it.close()}}
    }
    override fun close()=session.close()
}
