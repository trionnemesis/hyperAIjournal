package tw.daybook.pocket

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Times are relative to the beginning of this Live session, not the device clock. */
data class Fragment(val id: String, val user: Boolean, val start: Long, val end: Long, val delta: String)

class Transcript {
    private val events = LinkedHashMap<String, Fragment>()
    private var length = 0
    fun add(f: Fragment) {
        require(f.id.length in 1..160 && f.start in 0..f.end && f.end <= 600_000)
        if (events.containsKey(f.id)) return
        require(events.size < 8000 && f.delta.length <= 4096 && length + f.delta.length <= 32000)
        events[f.id] = f
        length += f.delta.length
    }
    private fun speaker(user: Boolean) = buildString {
        var last = -1L
        for (part in events.values.filter { it.user == user }.sortedBy { it.start }) {
            if (last >= 0 && part.start - last >= 1800) append('\n')
            append(part.delta)
            last = maxOf(last, part.end)
        }
    }
    /** Reconstruct only the latest turn. Keep the full transcript unchanged for drafting. */
    internal fun latestUser():LiveUtterance? {
        val parts=events.values.filter { it.user }.sortedBy { it.start }
        if(parts.isEmpty())return null
        val reply=events.values.filter { !it.user && it.start<parts.last().start }.maxOfOrNull { it.start }
        var first=parts.lastIndex
        while(first>0){
            val before=parts[first-1]
            val after=parts[first]
            val ended=before.delta.trimEnd().lastOrNull()?.let { it=='？' || it=='?' }==true
            if(after.start-before.end>=1300 || (reply!=null && reply>=before.end && reply<after.start) ||
                (ended && after.delta.any(Char::isLetterOrDigit)))break
            first--
        }
        val raw=parts.subList(first,parts.size).joinToString("") { it.delta }
        val words=raw.trim().trimEnd('。','！','!','？','?','，',',','、',' ').trim()
        return LiveUtterance(parts[first].start,words,through=parts.last().start)
    }
    fun mine() = speaker(true)
    fun theirs() = speaker(false)
}

data class Draft(val summary: String, val plan: String) {
    companion object {
        private val label = Regex("""^(?:摘要|日記)[：:]\s*""")
        private val action = Regex("""(?m)^\s*(?:下一步|接下來)[：:]\s*""")
        fun parse(raw: String): Draft {
            val clean = raw.replace("**","").trim().replaceFirst(label, "")
            val parts = clean.split(action, limit = 2)
            val summary = parts.first().trim()
            require(summary.isNotEmpty() && summary.length <= 2400)
            val plan = parts.getOrNull(1)?.trim().orEmpty()
            return Draft(summary, if (plan.trim('。',' ','「','」') == "無") "" else plan)
        }
    }
}

enum class Origin(val slug: String, val label: String) {
    TEXT("local", "文字筆記"), DEMO("demo","示範對話"), LIVE("live","Live 語音"),
    PARTIAL("partial","未完整的 Live 字幕"), DICTATION("dictation","離線口述")
}

data class Entry(val date: LocalDateTime, val source: Origin, val original: String,
                 val id: UUID = UUID.randomUUID()) {
    private val day = date.toLocalDate().toString()
    private val time = date.format(DateTimeFormatter.ofPattern("HHmmss"))
    val filename = "$day-$time-拾日-" + id.toString().take(8) + ".md"

    // No model-generated markup, inline HTML or YAML fields. Keep all user text inert.
    companion object {
        internal fun quote(value: String): String = value.lines().joinToString("\n") { line ->
            "> " + buildString {
                for (c in line) when {
                    c in "&<>![]()#*_~\\|{}=+-:^$%" || c.code == 96 -> append("&#").append(c.code).append(';')
                    !c.isISOControl() -> append(c)
                    c == '\t' -> append("    ")
                }
            }
        }
    }

    fun markdown(draft: Draft, includeOriginal: Boolean): String {
        require(draft.summary.isNotBlank())
        return buildString {
            appendLine("---")
            appendLine("date: $day")
            appendLine("created: \"${date.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}\"")
            appendLine("source: ${source.slug}")
            appendLine("entry_id: $id")
            appendLine("tags: [拾日, 日記]")
            appendLine("---")
            appendLine()
            appendLine("# 拾日 · $day")
            appendLine()
            appendLine("日記索引 [[$day]] · ${source.label}")
            appendLine()
            appendLine("## 今天想留下的事")
            appendLine()
            appendLine(quote(draft.summary))
            if (draft.plan.isNotBlank()) {
                appendLine()
                appendLine("## 下一步")
                appendLine()
                appendLine(quote(draft.plan))
            }
            if (includeOriginal) {
                appendLine()
                appendLine("## 我的原文")
                appendLine()
                appendLine(quote(original))
            }
        }
    }
}
