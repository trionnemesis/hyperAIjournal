package tw.daybook.pocket

import android.content.Context
import android.icu.text.Transliterator
import android.os.SystemClock.elapsedRealtime
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Distance can be logged. The reference and hypothesis must remain in memory. */
internal object VoiceEval {
    fun plain(s:String)=s.filter {it.isLetterOrDigit()}
    fun edits(a:String,b:String):Int {
        val row=IntArray(b.length+1){it}
        for(i in a.indices){
            var prev=row[0]
            row[0]=i+1
            for(j in b.indices){
                val next=row[j+1]
                row[j+1]=minOf(next+1,row[j]+1,prev+if(a[i]==b[j])0 else 1)
                prev=next
            }
        }
        return row.last()
    }
}

/** Public human recordings only. Audio and transcripts never go in the output. */
internal object FleursProbe {
    private data class Split(val part:String,val count:Int,val bytes:Long,val sha:String)
    private val splits=listOf(
        Split("dev",32,8993275L,"043a7a4b84c99db90e6bf7439c62fc0c592c8294f0b6150a788847df37b075b3"),
        Split("extra",138,39915566L,"183925eceed9e5c30a6d3cde89267a4a24491a3ddf2234d1ef2a1c87f8c47369"),
        Split("test",64,18952584L,"587586f195f39f910b65db3e16d6bbf13d50950151379c2fa8077da8bb490862")
    )
    suspend fun run(app:Context,mode:String,report:(String,JSONObject)->Unit){
        val spec=splits.single {mode==it.part+"50"}
        val src=File(requireNotNull(app.getExternalFilesDir(null)),spec.part+".dbf")
        require(src.length()==spec.bytes)
        val packed=ByteArray(spec.bytes.toInt())
        DataInputStream(src.inputStream()).use {it.readFully(packed);require(it.read()==-1)}
        require(EncoderAssets.sha(packed)==spec.sha)
        val voice=PhoneVoice(app)
        val convert=Transliterator.getInstance("Hans-Hant")
        check(VoiceEval.edits("慢跑","慢跑")==0 && VoiceEval.edits("甲乙","甲丙丁")==2)
        try{
            DataInputStream(packed.inputStream()).use {input->
                check(input.readInt()==0x44424631 && input.readInt()==spec.count)
                repeat(spec.count){i->
                    currentCoroutineContext().ensureActive()
                    val n=input.readInt()
                    val len=input.readInt()
                    require(n in 32000..192000 && len in 3..480)
                    val ref=ByteArray(len).also {input.readFully(it)}
                    val target=VoiceEval.plain(convert.transliterate(ref.decodeToString(throwOnInvalidSequence=true)))
                    require(target.isNotEmpty())
                    val sound=ByteArray(n*2).also {input.readFully(it)}
                    val pcm=ShortArray(n)
                    ByteBuffer.wrap(sound).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                    val wav=try{Dictation.wave(pcm,n)}finally{pcm.fill(0);sound.fill(0);ref.fill(0)}
                    val start=elapsedRealtime()
                    val result=try{voice.reading(wav)}catch(_:ByteCtc.Incomplete){null}finally{wav.fill(0)}
                    val time=elapsedRealtime()-start
                    val original=if(result==null || result.recovered)"" else result.original
                    val reviewed=result?.draft.orEmpty()
                    report("clip",JSONObject().put("id",i).put("chars",target.length)
                        .put("samples",n).put("asrMs",time)
                        .put("rawOk",original.isNotEmpty()).put("ok",result!=null)
                        .put("repair",result?.recovered==true).put("changed",result?.changed==true)
                        .put("rawErrors",VoiceEval.edits(target,VoiceEval.plain(original)))
                        .put("rescue",result?.rescue==true).put("options",result?.options?.size ?: 0)
                        .put("bestOptionErrors",(result?.options.orEmpty()+reviewed).minOf{
                            VoiceEval.edits(target,VoiceEval.plain(it))})
                        .put("errors",VoiceEval.edits(target,VoiceEval.plain(reviewed))))
                }
                check(input.read()==-1)
            }
        }finally{
            packed.fill(0)
            voice.detach().forEach {it.close()}
        }
    }
}
