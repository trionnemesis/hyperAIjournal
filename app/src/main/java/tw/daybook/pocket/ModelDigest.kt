package tw.daybook.pocket

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Sequential SHA-256, pipelined reads. Two buffers have exclusive owners, never hash
 * out of order, and never publish a partial digest after cancellation or short reads. */
internal object ModelDigest {
    suspend fun read(file:File,expected:Long):ByteArray=withContext(Dispatchers.IO) {
        require(expected>0 && file.length()==expected)
        val digest=MessageDigest.getInstance("SHA-256")
        val spare=Channel<ByteBuffer>(2)
        val filled=Channel<ByteBuffer>(2)
        repeat(2){spare.send(ByteBuffer.allocateDirect(1024*1024))}
        val reader=launch {
            try {
                file.inputStream().channel.use {source->
                    while(true){
                        ensureActive()
                        val block=spare.receive()
                        block.clear()
                        val n=source.read(block)
                        if(n<0)break
                        require(n>0)
                        block.flip()
                        filled.send(block)
                    }
                }
            }finally{filled.close()}
        }
        var total=0L
        for(block in filled){
            ensureActive()
            total+=block.remaining()
            require(total<=expected)
            digest.update(block)
            spare.send(block)
        }
        reader.join()
        ensureActive()
        require(total==expected)
        digest.digest()
    }
}
