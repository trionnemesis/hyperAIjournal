package tw.daybook.pocket

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tw.daybook.memory.*

class PersonalizationTest {
    private val lex=listOf("src/main/assets/","app/src/main/assets/").map {File(it+"melo/lexicon.bin")}.first(File::isFile)
    private val sounds=Sounds(MeloLexicon(lex.readBytes()))
    // Without the model an indirect question stays out. The device run uses the real encoder.
    private val evaluation=PersonalEvaluation(sounds){error("no model in JVM tests")}

    @Test fun onlyAShortSameSoundEditBecomesALesson(){
        val got=evaluation.lessons()
        val rows=PersonalCases.edits
        println("lessons "+got.withIndex().filter {it.value!=rows[it.index].first}.map {it.index})
        assertEquals(0,rows.indices.count {!rows[it].first && got[it]})
        assertTrue(rows.indices.count {rows[it].first && got[it]}>=9)
    }
    @Test fun frozenReplayWithoutModel()=runBlocking {
        val a=evaluation.learned(PersonalCases.learned)
        val b=evaluation.learned(PersonalCases.quiet)
        fun show(name:String,rows:List<PersonalEvaluation.Row>)=println(name+rows.withIndex().joinToString(" "){(i,r)->
            "$i:${r.expected}/${r.before}>${r.after}${if(r.active)"a" else "t"}${if(r.asked)"?" else ""}"})
        show("learned ",a);show("quiet ",b)
        println("asked "+evaluation.asked(PersonalCases.unseen)+" silent "+evaluation.asked(PersonalCases.silent))
        for(r in b){
            assertFalse(r.before==r.expected && r.after!=r.expected)
            assertFalse(r.expected==null && r.before==-1 && r.after!=-1)
        }
        assertTrue(a.none {it.before==it.expected && it.after!=it.expected})
    }
}
