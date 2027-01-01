package tw.daybook.pocket

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.json.JSONObject

/** No questions or model text are exported. Runs only with fixed inputs under DUMP. */
internal object StreamTuning {
    private suspend fun proof(app:Context,kind:Int):Long {
        val start=elapsedRealtime()
        val md=MessageDigest.getInstance("SHA-256")
        val file=LocalModel.path(app)
        check(file.length()==LocalModel.SIZE)
        var count=0L
        if(kind==3){
            val actual=ModelDigest.read(file,LocalModel.SIZE)
            check(actual.joinToString(""){"%02x".format(it)}==LocalModel.SHA)
            return elapsedRealtime()-start
        }
        if(kind==0){
            file.inputStream().use {source->
                val b=ByteArray(256*1024)
                while(true){
                    currentCoroutineContext().ensureActive()
                    val n=source.read(b)
                    if(n<0)break
                    check(n>0)
                    md.update(b,0,n);count+=n
                }
            }
        }else{
            file.inputStream().channel.use {ch->
                val b=ByteBuffer.allocateDirect(if(kind==1)262144 else 1048576)
                while(true){
                    currentCoroutineContext().ensureActive()
                    b.clear()
                    val n=ch.read(b)
                    if(n<0)break
                    check(n>0)
                    b.flip()
                    md.update(b);count+=n
                }
            }
        }
        check(count==LocalModel.SIZE && md.digest().joinToString(""){"%02x".format(it)}==LocalModel.SHA)
        return elapsedRealtime()-start
    }
    suspend fun run(app:Context,report:(String,JSONObject)->Unit){
        for(k in listOf(0,2,3,1,1,3,2,0)){
            report("digest",JSONObject().put("kind",k).put("ms",proof(app,k)))
        }
        ModelFile.verify(app)
        val shelf=StreamCases.memory(0)
        val question=StreamCases.phrase(0)
        val memo=VectorMemo()
        val query=RecallAgent.plan(question,StreamCases.day,null)
        val hits=HybridIndex(shelf.notes,memo){BgeEncoder(app)}.use {
            it.search(query.topic,query.from,query.through,limit=6,promptPrefix=true,scope=PassageScope.SUMMARY)
        }
        for(n in listOf(0,4,6,3,3,6,4,0)){
            LocalModel(app,false).use {local->
                val load=local.startWithThreads(n.takeIf {it>0})
                repeat(2){j->
                    val begin=elapsedRealtime()
                    var first=0L
                    var chunk=0L
                    val result=RecallAgent.stream(question,StreamCases.day,null,{_,_->hits},{if(first==0L)first=elapsedRealtime()-begin}){prompt,feed->
                        local.streamText(prompt){delta->
                            if(chunk==0L)chunk=elapsedRealtime()-begin
                            feed(delta)
                        }.text
                    }
                    report("speed",JSONObject().put("threads",n).put("run",j).put("loadMs",load)
                        .put("firstMs",chunk).put("firstRowMs",first).put("elapsedMs",elapsedRealtime()-begin)
                        .put("correct",StreamCases.correct(0,result)))
                }
            }
        }
    }
}
