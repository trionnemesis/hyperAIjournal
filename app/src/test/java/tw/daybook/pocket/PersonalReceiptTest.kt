package tw.daybook.pocket

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Bind the 1.9 device receipt to its exact fictional text. Questions that need the model may stay out here. */
class PersonalReceiptTest {
    private val lex=listOf("src/main/assets/","app/src/main/assets/").map {File(it+"melo/lexicon.bin")}.first(File::isFile)
    private val sounds=Sounds(MeloLexicon(lex.readBytes()))
    private val rows=checkNotNull(javaClass.getResourceAsStream("/personal-190.txt")).bufferedReader()
        .use {it.readLines()}.filterNot {it.startsWith('#')}.map {it.split(' ')}

    @Test fun freezeEveryFictionalCase(){
        val corpus=with(PersonalCases){
            buildList {
                for(set in listOf(learned,quiet,blindLearned))for(r in set)
                    add((listOf(r.said,r.typed,r.query,r.expected.toString())+r.cards).joinToString("|"))
                for(set in listOf(unseen,silent,blindCold))for(r in set)
                    add((listOf(r.query,r.meant.toString())+r.cards).joinToString("|"))
                for((label,edit) in edits)add("$label|${edit.first}|${edit.second}")
            }.joinToString("\n")
        }
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(corpus.toByteArray(Charsets.UTF_8))
        assertEquals("bdb2e3fea556a395e5f744b1a667c2d07ab27f22a332fac0652a6a7497c68e63",java.util.HexFormat.of().formatHex(hash))
        assertEquals(84,rows.size)
    }
    @Test fun theSameRulesReproduceTheReceipt()=runBlocking {
        val evaluation=PersonalEvaluation(sounds){error("no model in JVM tests")}
        for((name,set) in listOf("learned" to PersonalCases.learned,"quiet" to PersonalCases.quiet,
            "blind" to PersonalCases.blindLearned)){
            val saved=rows.filter {it[0]=="W" && it[1]==name}
            evaluation.learned(set).forEachIndexed { i,r->
                assertEquals("$name $i",saved[i][6]=="1",r.active)
                assertTrue("$name $i",r.after==-1 || r.after==saved[i][5].toInt())
            }
        }
        for((name,set) in listOf("unseen" to PersonalCases.unseen,"silent" to PersonalCases.silent,
            "blind" to PersonalCases.blindCold)){
            val saved=rows.filter {it[0]=="A" && it[1]==name}
            evaluation.asked(set).forEachIndexed { i,r->assertTrue("$name $i",r==0 || r==saved[i][4].toInt()) }
        }
        assertEquals(rows.filter {it[0]=="E"}.map {it[4]=="1"},evaluation.lessons())
    }
}
