package com.altraplayer.mobile.ui.queue

/**
 * Pure helpers for the play queue's multi-select actions. The queue is edited on the player one
 * move at a time, so these turn "put this block of items here" into the list of
 * `moveMediaItem(from, to)` steps that gets there (each step: remove at `from`, then insert so the
 * item ends up at `to`), plus the resulting order for the screen's local copy.
 */

/** The moves that turn [order] into the final order, and that final order. */
data class QueueRearrangement<T>(val moves: List<Pair<Int, Int>>, val result: List<T>)

/**
 * Gathers [block] (items of [order], in the order given) into one contiguous run placed right
 * after the first [restBefore] items of [order] that are not in the block. Everything outside the
 * block keeps its relative order. Items must be distinct (the queue screen passes row uids).
 * Costs at most one move per block item.
 */
fun <T> gatherBlock(order: List<T>, block: List<T>, restBefore: Int): QueueRearrangement<T> {
    val inBlock = block.toHashSet()
    val work = order.toMutableList()
    val moves = mutableListOf<Pair<Int, Int>>()
    block.forEachIndexed { m, item ->
        val from = work.indexOf(item)
        if (from < 0) return@forEachIndexed
        work.removeAt(from)
        // Just past the restBefore-th item that stays put; already-placed block items follow it.
        var start = 0
        if (restBefore > 0) {
            var seen = 0
            for (i in work.indices) {
                if (work[i] !in inBlock) {
                    seen++
                    if (seen == restBefore) { start = i + 1; break }
                }
            }
            if (seen < restBefore) start = work.size - m
        }
        val to = (start + m).coerceAtMost(work.size)
        work.add(to, item)
        if (to != from) moves += from to to
    }
    return QueueRearrangement(moves, work)
}

/**
 * "Play next" for the selected items: the [selected] ones, in queue order, go right after
 * [current] (the playing item). The playing item itself is left where it is even if selected.
 */
fun <T> playNextRearrangement(order: List<T>, selected: Set<T>, current: T?): QueueRearrangement<T> {
    val block = order.filter { it in selected && it != current }
    val rest = order.filter { it !in selected || it == current }
    val restBefore = if (current == null) 0 else rest.indexOf(current) + 1
    return gatherBlock(order, block, restBefore)
}

/**
 * The end of a group drag: [dragged] has been dropped at its place in [order] (the screen's local
 * list, where only it moved). The other [selected] items join it there, all in [original] queue
 * order. The moves returned apply to [original], the order the player still has.
 */
fun <T> groupDropRearrangement(original: List<T>, order: List<T>, selected: Set<T>, dragged: T): QueueRearrangement<T> {
    val block = original.filter { it in selected }
    // How many unselected items end up above the dropped one.
    val restBefore = order.subList(0, order.indexOf(dragged).coerceAtLeast(0)).count { it !in selected }
    return gatherBlock(original, block, restBefore)
}

/** [indices] as contiguous `[from, toExclusive)` runs, last run first, so removing them in turn never shifts a later one. */
fun removalRuns(indices: Collection<Int>): List<Pair<Int, Int>> {
    val sorted = indices.toSortedSet().toList()
    val runs = mutableListOf<Pair<Int, Int>>()
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
        runs += sorted[i] to sorted[j] + 1
        i = j + 1
    }
    return runs.asReversed()
}
