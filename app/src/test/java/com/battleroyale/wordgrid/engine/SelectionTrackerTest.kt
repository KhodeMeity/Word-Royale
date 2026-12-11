package com.battleroyale.wordgrid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SelectionTrackerTest {

    private val cols = 6
    private val rows = 6

    /** Centre of cell (x, y) in grid units. */
    private fun c(x: Int, y: Int) = x + 0.5f to y + 0.5f

    private fun tracker() = SelectionTracker(rows, cols)

    private fun SelectionTracker.downAt(p: Pair<Float, Float>) = down(p.first, p.second)
    private fun SelectionTracker.moveTo(p: Pair<Float, Float>) = move(p.first, p.second)

    private fun assertConnectedNoDuplicates(sel: List<Int>) {
        assertEquals("duplicates in $sel", sel.size, sel.toSet().size)
        for (i in 1 until sel.size) {
            assertTrue("non-adjacent step ${sel[i - 1]} -> ${sel[i]} in $sel", WordValidator.areAdjacent(sel[i - 1], sel[i], cols))
        }
    }

    // (a) diagonal drag (0,0) -> (3,3): connected path of 7 cells, no duplicates
    @Test fun diagonalDragProducesConnectedPathOfSevenCells() {
        val t = tracker()
        t.downAt(c(0, 0))
        t.moveTo(c(3, 3))
        val sel = t.selected
        assertEquals(7, sel.size)
        assertEquals(0, sel.first())
        assertEquals(3 * cols + 3, sel.last())
        assertConnectedNoDuplicates(sel)
    }

    @Test fun diagonalDragWorksInEveryDirection() {
        val cases = listOf(
            c(3, 3) to c(0, 0), c(5, 0) to c(2, 3), c(0, 5) to c(3, 2), c(5, 5) to c(1, 1)
        )
        for ((from, to) in cases) {
            val t = tracker()
            t.downAt(from)
            t.moveTo(to)
            val steps = kotlin.math.abs(to.first - from.first).toInt()   // diagonal steps; each adds a bridge + a cell
            assertEquals("from $from to $to -> ${t.selected}", 2 * steps + 1, t.selected.size)
            assertConnectedNoDuplicates(t.selected)
            assertEquals(from.second.toInt() * cols + from.first.toInt(), t.selected.first())
            assertEquals(to.second.toInt() * cols + to.first.toInt(), t.selected.last())
        }
    }

    @Test fun diagonalDragSplitIntoManySmallMovesGivesSamePath() {
        val t = tracker()
        t.downAt(c(0, 0))
        var x = 0.5f
        while (x < 3.5f) { x += 0.07f; t.move(minOf(x, 3.5f), minOf(x, 3.5f)) }
        assertEquals(7, t.selected.size)
        assertConnectedNoDuplicates(t.selected)
    }

    // (b) the orthogonal staircase R, D, R, D is unchanged
    @Test fun staircaseDragStillGivesOrthogonalPath() {
        val t = tracker()
        t.downAt(c(0, 0))
        t.moveTo(c(1, 0))
        t.moveTo(c(1, 1))
        t.moveTo(c(2, 1))
        t.moveTo(c(2, 2))
        assertEquals(listOf(0, 1, 7, 8, 14), t.selected)
    }

    // (c) dragging back over the previous cell pops it
    @Test fun draggingBackOverPreviousCellPops() {
        val t = tracker()
        t.downAt(c(0, 0))
        t.moveTo(c(1, 0))
        t.moveTo(c(2, 0))
        assertEquals(listOf(0, 1, 2), t.selected)
        t.moveTo(c(1, 0))
        assertEquals(listOf(0, 1), t.selected)
        t.moveTo(c(0, 0))
        assertEquals(listOf(0), t.selected)
    }

    @Test fun draggingBackOverBridgeCellPops() {
        val t = tracker()
        t.downAt(c(0, 0))
        t.moveTo(c(1, 1))          // diagonal: [0, bridge, 7]
        assertEquals(3, t.selected.size)
        val bridge = t.selected[1]
        t.moveTo(c(bridge % cols, bridge / cols))   // finger returns to the bridge cell
        assertEquals(listOf(0, bridge), t.selected)
    }

    // (d) jitter on a cell border adds no cells
    @Test fun jitterOnCellBorderAddsNothing() {
        val t = tracker()
        t.downAt(c(0, 0))
        val rnd = Random(7)
        repeat(300) {
            // x within +-0.03 of the border between cells 0 and 1, y near the cell centre line
            t.move(1.0f + (rnd.nextFloat() - 0.5f) * 0.06f, 0.5f + (rnd.nextFloat() - 0.5f) * 0.3f)
        }
        assertEquals(listOf(0), t.selected)
    }

    @Test fun jitterOnCellCornerAddsNothing() {
        val t = tracker()
        t.downAt(c(0, 0))
        val rnd = Random(11)
        repeat(300) {
            t.move(1.0f + (rnd.nextFloat() - 0.5f) * 0.2f, 1.0f + (rnd.nextFloat() - 0.5f) * 0.2f)
        }
        assertEquals(listOf(0), t.selected)
    }

    // Bridge choice: the common neighbour closest to where the finger just was
    @Test fun bridgePrefersCellNearestPreviousFingerPosition() {
        val viaTop = tracker()
        viaTop.down(0.5f, 0.5f)
        viaTop.move(1.3f, 0.95f)      // skirts cell 1 (1,0) without entering its core
        viaTop.move(1.6f, 1.4f)       // enters the core of (1,1)
        assertEquals(listOf(0, 1, 7), viaTop.selected)

        val viaLeft = tracker()
        viaLeft.down(0.5f, 0.5f)
        viaLeft.move(0.95f, 1.3f)     // skirts cell 6 (0,1)
        viaLeft.move(1.4f, 1.6f)
        assertEquals(listOf(0, 6, 7), viaLeft.selected)
    }

    // If neither common neighbour is free, the diagonal touch is ignored
    @Test fun diagonalTouchIgnoredWhenBothBridgesAreTaken() {
        val t = tracker()
        // path 8,14,13,12,6,0,1,7 : ends on 7 = (1,1) and already uses (1,0)=1 and (2,1)=8
        val path = listOf(8, 14, 13, 12, 6, 0, 1, 7)
        t.downAt(c(path[0] % cols, path[0] / cols))
        for (i in 1 until path.size) t.moveTo(c(path[i] % cols, path[i] / cols))
        assertEquals(path, t.selected)
        t.moveTo(c(2, 0))             // (2,0) is diagonal to 7, both common neighbours (1 and 8) are selected
        assertEquals(path, t.selected)
    }

    // One source of truth for the core radius: the default IS the radius the canvas now uses
    @Test fun defaultCoreRadiusIsTheSharedConstant() {
        assertEquals(0.46f, SelectionTracker.CORE_RADIUS, 0f)
        // 0.45 cells from the centre counts with the default radius, 0.47 does not
        val inside = SelectionTracker(rows, cols); inside.down(0.5f + 0.45f, 0.5f)
        val outside = SelectionTracker(rows, cols); outside.down(0.5f + 0.47f, 0.5f)
        assertEquals(listOf(0), inside.selected)
        assertEquals(emptyList<Int>(), outside.selected)
    }

    // Never a non-adjacent step, whatever the finger does
    @Test fun randomFingerPathsAlwaysStayConnectedWithoutDuplicates() {
        val rnd = Random(2024)
        repeat(300) {
            val t = tracker()
            t.down(rnd.nextFloat() * cols, rnd.nextFloat() * rows)
            repeat(40) { t.move(rnd.nextFloat() * cols, rnd.nextFloat() * rows) }
            assertConnectedNoDuplicates(t.selected)
        }
    }
}
