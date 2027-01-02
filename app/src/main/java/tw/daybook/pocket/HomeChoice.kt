package tw.daybook.pocket

import tw.daybook.memory.ShortcutTally

/** Stable order for the local v1 histogram. No cloud, writes, scheduling, or microphones. */
internal enum class LocalShortcut(val title: String) {
    SEARCH("搜尋日記"), GRAPH("主題關聯"), PERSONAL("跨日回顧"),
    DAY("每日反思"), WEEK("每週反思"), MONTH("每月反思")
}

internal class HomeChoice private constructor(val shown: LocalShortcut, private val tally: ShortcutTally?) {
    val learning get() = tally != null

    fun open(item: LocalShortcut): HomeChoice {
        val next = tally?.record(item.ordinal) ?: return this
        return HomeChoice(LocalShortcut.entries[next.selected], next)
    }

    fun encode(): String? = when {
        tally != null -> "auto.${tally.selected}." + tally.totals.joinToString(".")
        shown == LocalShortcut.SEARCH -> null
        else -> "fixed.${shown.name}"
    }

    companion object {
        fun learn() = HomeChoice(LocalShortcut.SEARCH, ShortcutTally.empty(LocalShortcut.entries.size))
        fun pin(item: LocalShortcut) = HomeChoice(item, null)

        fun restore(value: String?): HomeChoice {
            val initial = pin(LocalShortcut.SEARCH)
            if (value == null || value.length > 40) return initial
            val fields = value.split('.')
            if (fields.size == 2 && fields[0] == "fixed") {
                return pin(LocalShortcut.entries.find { it.name == fields[1] } ?: return initial)
            }
            if (fields.size != LocalShortcut.entries.size + 2 || fields[0] != "auto") return initial
            val tally = try {
                ShortcutTally.restore(fields[1].toInt(), fields.drop(2).map(String::toInt))
            } catch (_: IllegalArgumentException) { return initial }
            return HomeChoice(LocalShortcut.entries[tally.selected], tally)
        }
    }
}
