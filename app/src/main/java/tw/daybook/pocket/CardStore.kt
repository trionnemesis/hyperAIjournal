package tw.daybook.pocket

import android.content.Context

/** Caller runs on IO. Per-folder files, a private non-exportable app key and authenticated format. */
internal class CardStore(context:Context,folder:String){
    private companion object { val lock=Any() }
    private val file=SealedFile(context,"cards",folder,1_500_000L)
    private fun load()=file.read(CardCodec::decode) ?: Cards()
    fun read()=synchronized(lock){load()}
    fun update(change:(Cards)->Cards):Cards=synchronized(lock){
        val next=change(load())
        file.write(CardCodec.encode(next))
        check(load()==next)
        next
    }
}
