package tw.daybook.pocket

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One screen, one in-flight user per model. Eviction never closes a running native call. */
internal class SpeechSession<T:AutoCloseable>(private val create:()->T) {
    private val exclusive=Mutex()
    private val guard=Any()
    private var idle:T?=null
    private var generation=0L

    suspend fun <R> borrow(use:suspend (T)->R):R {
        val epoch=synchronized(guard){generation}
        return exclusive.withLock {
            currentCoroutineContext().ensureActive()
            val model=synchronized(guard){
                check(epoch==generation)
                idle.also{idle=null}
            } ?: create()
            var reusable=false
            try{
                currentCoroutineContext().ensureActive()
                check(synchronized(guard){generation==epoch})
                val reply=use(model)
                currentCoroutineContext().ensureActive()
                reusable=true
                reply
            }finally{
                val keep=synchronized(guard){
                    (reusable && generation==epoch).also {if(it)idle=model}
                }
                if(!keep)model.close()
            }
        }
    }
    /** Detach on the caller thread. Retire any idle native resources on an IO worker. */
    fun detach():T?=synchronized(guard){
        generation++
        idle.also{idle=null}
    }
}
