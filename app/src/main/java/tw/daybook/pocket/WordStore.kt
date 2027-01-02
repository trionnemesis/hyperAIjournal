package tw.daybook.pocket

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tw.daybook.memory.LearnedTerm
import tw.daybook.memory.PersonalVocabulary
import tw.daybook.memory.ShadowEvaluation
import tw.daybook.memory.TermState

internal object WordCodec {
    fun encode(words:PersonalVocabulary):ByteArray {
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use {out->with(out){
            writeInt(1);writeBoolean(words.automatic);writeInt(words.terms.size)
            for(t in words.terms){
                writeUTF(t.heard);writeUTF(t.meant)
                writeInt(t.confirmed);writeInt(t.rejected);writeUTF(t.state.name)
            }
        }}
        return buffer.toByteArray()
    }
    fun decode(data:ByteArray)=DataInputStream(data.inputStream()).use {stream->with(stream){
        require(readInt()==1)
        val automatic=readBoolean()
        val terms=List(readInt().also {require(it in 0..PersonalVocabulary.LIMIT)}){
            LearnedTerm(readUTF(),readUTF(),readInt(),readInt(),TermState.valueOf(readUTF()))
        }
        require(read()==-1)
        PersonalVocabulary.restore(terms,automatic)
    }}
}

/** Caller runs on IO. Same protection and folder scope as cards, never part of a backup. */
internal class WordStore(context:Context,folder:String){
    private companion object { val lock=Any() }
    private val file=SealedFile(context,"words",folder,65_536L)
    private fun load()=file.read(WordCodec::decode) ?: PersonalVocabulary.EMPTY
    fun read()=synchronized(lock){load()}
    /** A damaged file never blocks an ordinary search. Writing still fails until it is cleared. */
    fun readOrEmpty()=try{read()}catch(_:Exception){PersonalVocabulary.EMPTY}
    fun update(change:(PersonalVocabulary)->PersonalVocabulary):PersonalVocabulary=synchronized(lock){
        val old=load()
        val next=change(old)
        if(next==old)return next
        file.write(WordCodec.encode(next))
        check(load()==next)
        next
    }
    fun clear()=synchronized(lock){file.delete()}
}

/** Replay uses only sources that an automatic search may already read. */
internal object WordLearning {
    fun replay(pair:SoundPair,cards:Cards,shelf:MemoryShelf?,day:LocalDate):Boolean {
        val rows=cards.rows.filter {it.privacy==Privacy.NORMAL && it.shareable(day)}
        val first=ShadowEvaluation.replay(rows.map {Sounds.plain(it.body)},pair.heard,pair.meant){ q->
            CardRanking.rank(rows,q,day).map(rows::indexOf)
        }
        val notes=shelf?.let {cards.liveShelf(it,day).notes.filter {n->n.day<=day}}.orEmpty()
        val search=NoteSearch(notes)
        val place=notes.withIndex().associate {it.value to it.index}
        val second=ShadowEvaluation.replay(notes.map {NoteSearch.normalize(it.text)},pair.heard,pair.meant){ q->
            search.find(q,limit=3).map(place::getValue)
        }
        val measured=listOf(first,second).filter {it.delta!=null}
        return measured.any {it.passed} && measured.all {it.delta!!.safe}
    }

    /** Record one explicit statement about a word. The result never grants access to a source. */
    suspend fun confirm(app:Context,vault:Vault,folder:android.net.Uri,pair:SoundPair):LearnedTerm {
        val cards=CardStore(app,folder.toString()).read()
        val passed=replay(pair,cards,vault.memory(folder),LocalDate.now())
        currentCoroutineContext().ensureActive()
        if(vault.tree!=folder)throw Vault.Changed()
        return WordStore(app,folder.toString()).update {it.confirm(pair.heard,pair.meant,passed)}.find(pair.heard)!!
    }
    fun describe(term:LearnedTerm)=when(term.state){
        TermState.ACTIVE->"記住了。下次聽成「${term.heard}」會直接找「${term.meant}」。"
        TermState.PAUSED->"已停用這個詞。"
        TermState.TRIAL->if(term.confirmed<PersonalVocabulary.CONFIRMATIONS)
            "記住了。下次聽成「${term.heard}」會先問你。" else "和現有記錄有衝突，之後仍會先問你。"
    }
}
