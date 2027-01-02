package tw.daybook.memory

/**
 * Bounded histogram over a fixed list of safe, host-owned numeric slots.
 * The host decides what counts as intentional navigation, opt-in and reset.
 */
class ShortcutTally private constructor(val selected: Int, private val counts: List<Int>) {
    val totals get() = counts.toList()

    fun record(index: Int): ShortcutTally {
        require(index in counts.indices)
        val decay = counts.sum() >= LIMIT
        val next = counts.map { if (decay) it / 2 else it }.toMutableList()
        next[index]++
        val winner = if (next[index] >= next[selected] + 2) index else selected
        return ShortcutTally(winner, next)
    }

    companion object {
        private const val LIMIT = 12
        fun empty(size: Int): ShortcutTally {
            require(size in 2..16)
            return ShortcutTally(0, List(size) { 0 })
        }
        fun restore(selected: Int, counts: List<Int>): ShortcutTally {
            val copy = counts.toList()
            require(copy.size in 2..16 && selected in copy.indices)
            require(copy.all { it in 0..LIMIT } && copy.sum() <= LIMIT)
            return ShortcutTally(selected, copy)
        }
    }
}
