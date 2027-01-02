package tw.daybook.pocket

/** Fixed synthetic sources, no real data and no production configuration. */
internal object IntelligenceSources {
    private val day=IntelligenceCases.date
    fun cards(row:IntelligenceCases.Case):Cards {
        var book=Cards()
        for(body in row.candidates.asReversed())
            book=book.save(null,Kind.PREFERENCE,body,privacy=Privacy.NORMAL)
        // These distractions perfectly match but must never reach the ranker.
        for(p in listOf(Privacy.LOCAL,Privacy.MANUAL,Privacy.NORMAL))
            book=book.save(null,Kind.PREFERENCE,row.query,privacy=p,
                until=if(p==Privacy.NORMAL)day else null)
        return book
    }

    fun notes()=IntelligenceCases.notes.mapIndexed { age,pair->
        val entry=Entry(day.minusDays(age.toLong()).atTime(9,0),Origin.TEXT,"fixture")
        checkNotNull(MemoryNote.parse(entry.filename,entry.markdown(Draft(pair.first,pair.second),true)))
    }

    fun spec(row:IntelligenceCases.Diary):RecallQuery {
        val at=row.age?.let{day.minusDays(it.toLong())}
        return RecallQuery(row.topic,at,at ?: day,planOnly=row.plan)
    }
}
