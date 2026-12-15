package com.altraplayer.mobile.ui.queue

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueSelectionTest {

    /** Replays [moves] the way the player does (remove at from, insert at to). */
    private fun <T> replay(order: List<T>, moves: List<Pair<Int, Int>>): List<T> {
        val work = order.toMutableList()
        moves.forEach { (from, to) -> work.add(to, work.removeAt(from)) }
        return work
    }

    private fun <T> check(order: List<T>, r: QueueRearrangement<T>, expected: List<T>) {
        assertEquals(expected, r.result)
        assertEquals(expected, replay(order, r.moves))
    }

    @Test fun playNextMovesSelectionAfterCurrent() {
        val q = listOf("a", "b", "c", "d", "e", "f")
        val r = playNextRearrangement(q, setOf("a", "e", "f"), current = "c")
        check(q, r, listOf("b", "c", "a", "e", "f", "d"))
    }

    @Test fun playNextLeavesSelectedCurrentInPlace() {
        val q = listOf("a", "b", "c", "d", "e")
        val r = playNextRearrangement(q, setOf("b", "e"), current = "b")
        check(q, r, listOf("a", "b", "e", "c", "d"))
    }

    @Test fun playNextAlreadyInPlaceIsNoMoves() {
        val q = listOf("a", "b", "c", "d")
        val r = playNextRearrangement(q, setOf("b", "c"), current = "a")
        check(q, r, q)
        assertEquals(emptyList<Pair<Int, Int>>(), r.moves)
    }

    @Test fun groupDropDownward() {
        val original = listOf("a", "b", "c", "d", "e", "f")
        // "b" dragged below "e"; "d" is also selected.
        val local = listOf("a", "c", "d", "e", "b", "f")
        val r = groupDropRearrangement(original, local, setOf("b", "d"), dragged = "b")
        check(original, r, listOf("a", "c", "e", "b", "d", "f"))
    }

    @Test fun groupDropToTop() {
        val original = listOf("a", "b", "c", "d", "e")
        val local = listOf("e", "a", "b", "c", "d")
        val r = groupDropRearrangement(original, local, setOf("c", "e"), dragged = "e")
        check(original, r, listOf("c", "e", "a", "b", "d"))
    }

    @Test fun groupDropToBottom() {
        val original = listOf("a", "b", "c", "d", "e")
        val local = listOf("b", "c", "d", "e", "a")
        val r = groupDropRearrangement(original, local, setOf("a", "c"), dragged = "a")
        check(original, r, listOf("b", "d", "e", "a", "c"))
    }

    @Test fun removalRunsAreContiguousAndLastFirst() {
        assertEquals(listOf(7 to 8, 3 to 6, 0 to 1), removalRuns(listOf(4, 0, 3, 5, 7)))
        assertEquals(emptyList<Pair<Int, Int>>(), removalRuns(emptyList()))
    }
}
