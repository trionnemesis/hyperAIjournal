package tw.daybook.pocket

import android.content.Context
import java.time.LocalDate
import org.json.JSONObject

internal object CardProbe {
    fun run(app:Context,mode:String,report:(String,JSONObject)->Unit){
        val store=CardStore(app,"synthetic90")
        val first="藍色風箏在星期五"
        val second="更正，綠色風箏在星期天"
        val entry=Entry(LocalDate.of(2027,1,2).atTime(12,0),Origin.TEXT,"",
            java.util.UUID.fromString("e02d1abd-fb5b-4d45-9f14-12eaed092e14"))
        val note=MemoryNote.parse(entry.filename,entry.markdown(Draft(first,""),false))!!
        val shelf=MemoryShelf(listOf(note),emptySet())
        val initial=store.read()
        check(CardStore(app,"syntheticOther").read().rows.isEmpty())
        when(mode){
            "save90"->{
                check(initial==Cards())
                store.update{it.save(null,Kind.PLAN,first,note.id)}
            }
            "edit90"->{
                val old=initial.rows.single()
                check(old.body==first && old.version==1)
                val edited=store.update{it.save(old,Kind.PLAN,second)}
                check(edited.current(old)==null && edited.filter(shelf).notes.isEmpty())
                check(runCatching{store.update{it.forget(old)}}.isFailure)
            }
            "forget90"->{
                val current=initial.rows.single()
                check(current.version==2 && initial.current(current)==second)
                check(store.update{it.forget(current)}.current(current)==null)
            }
            "verify90"->{
                check(initial.rows.isEmpty() && initial.filter(shelf).notes.isEmpty())
                check(runCatching{store.update{it.save(null,Kind.FACT,first,note.id)}}.isFailure)
            }
            else->error("mode")
        }
        val file=app.noBackupFilesDir.listFiles()!!.single{it.name.startsWith("cards-")}
        val raw=file.readBytes().decodeToString()
        check(first !in raw && second !in raw && note.id.toString() !in raw)
        val final=store.read()
        report(mode,JSONObject().put("rows",final.rows.size).put("hidden",final.hidden.size)
            .put("version",final.rows.firstOrNull()?.version?:0).put("process",android.os.Process.myPid()))
    }
}
