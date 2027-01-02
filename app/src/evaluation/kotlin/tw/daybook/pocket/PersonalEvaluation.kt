package tw.daybook.pocket

import tw.daybook.memory.*

/** One implementation for JVM and device. Results are ordinals and flags, never words. */
internal class PersonalEvaluation(private val sounds:Sounds,private val open:()->SentenceEncoder) {
    private val day=IntelligenceCases.date
    class Row(val expected:Int?,val before:Int,val after:Int,val reads:Int,val asked:Boolean,val active:Boolean)
    private fun book(cards:List<String>):Cards {
        var all=Cards()
        for(body in cards.asReversed())all=all.save(null,Kind.PREFERENCE,body,privacy=Privacy.NORMAL)
        return all
    }
    private class Answer(val index:Int,val reads:Int,val trace:WordTrace)
    private suspend fun ask(data:Cards,cards:List<String>,query:String,words:PersonalVocabulary,memo:IntentReferences):Answer {
        val flow=WorkflowEngine<LiveSuggestion>({0L},{day},{SessionScope("test",Mode.LIVE)},
            LiveHarness.policy(LiveSkill.defaults,true))
        val agent=LiveMemoryAgent({data},{MemoryShelf(emptyList(),emptySet())},{words},{sounds},open)
        val trace=WordTrace()
        val result=agent.dispatch(flow,flow.begin(Utterance(1,query))!!,day,0L,memo=memo,trace=trace)
        check(flow.stats.issued==0 && result.trace.calls in 0..1)
        flow.close()
        return Answer(result.value?.card?.let {cards.indexOf(it.body)} ?: -1,result.trace.calls,trace)
    }

    suspend fun learned(rows:List<PersonalCases.Learned>):List<Row> {
        val memo=IntentReferences()
        return rows.map { row->
            val data=book(row.cards)
            val pair=sounds.lesson(row.said,row.typed,data.rows.map {Sounds.plain(it.body)})
            val words=if(pair==null)PersonalVocabulary.EMPTY else {
                val passed=WordLearning.replay(pair,data,null,day)
                PersonalVocabulary.EMPTY.confirm(pair.heard,pair.meant,passed).confirm(pair.heard,pair.meant,passed)
            }
            val before=ask(data,row.cards,row.query,PersonalVocabulary.EMPTY,memo)
            val after=ask(data,row.cards,row.query,words,memo)
            Row(row.expected,before.index,after.index,after.reads,after.trace.option!=null,
                words.terms.any {it.state==TermState.ACTIVE})
        }
    }

    /** 1 asked about the right word, 0 stayed silent, -1 asked about another word. */
    suspend fun asked(rows:List<PersonalCases.Cold>):List<Int> {
        val memo=IntentReferences()
        return rows.map { row->
            val option=ask(book(row.cards),row.cards,row.query,PersonalVocabulary.EMPTY,memo).trace.option
            if(option==null)0 else if(option.meant==row.meant)1 else -1
        }
    }
    fun lessons()=PersonalCases.edits.map { (_,edit)->sounds.lesson(edit.first,edit.second)!=null }
}
