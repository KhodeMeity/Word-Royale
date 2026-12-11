package com.battleroyale.wordgrid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BoardHashTest {

    /** Self-contained pseudo-words, so the golden values below do not change when the asset files do. */
    private val synthetic: GridGenerator.Dictionary by lazy {
        val rnd = Random(123)
        val targets = List(4000) { val len = 4 + rnd.nextInt(5); String(CharArray(len) { 'A' + rnd.nextInt(26) }) }
        GridGenerator.buildDictionary(targets, targets)
    }

    private fun hashOf(r: GridGenerator.Result, rows: Int, cols: Int) = GridGenerator.boardHash(rows, cols, r.cells, r.words)

    @Test fun sameInputsGiveSameHash() {
        val a = GridGenerator.generate(synthetic, 10, 10, 77L)
        val b = GridGenerator.generate(synthetic, 10, 10, 77L)
        assertEquals(hashOf(a, 10, 10), hashOf(b, 10, 10))
    }

    @Test fun differentSeedsGiveDifferentHashes() {
        val hashes = (1L..20L).map { hashOf(GridGenerator.generate(synthetic, 10, 10, it), 10, 10) }.toSet()
        assertEquals(20, hashes.size)
    }

    @Test fun hashIsSensitiveToEveryPartOfTheBoard() {
        val r = GridGenerator.generate(synthetic, 8, 8, 5L)
        val base = GridGenerator.boardHash(8, 8, r.cells, r.words)

        // one cell letter
        val flipped = r.cells.toMutableList()
        flipped[10] = flipped[10].copy(char = if (flipped[10].char == 'A') 'B' else 'A')
        assertNotEquals(base, GridGenerator.boardHash(8, 8, flipped, r.words))

        // a word's cell list (same cells, different order)
        val w0 = r.words[0]
        val reordered = listOf(w0.copy(cells = w0.cells.reversed())) + r.words.drop(1)
        assertNotEquals(base, GridGenerator.boardHash(8, 8, r.cells, reordered))

        // a word missing
        assertNotEquals(base, GridGenerator.boardHash(8, 8, r.cells, r.words.drop(1)))

        // dimensions: the same 64 cells read as 4x16
        assertNotEquals(base, GridGenerator.boardHash(4, 16, r.cells, r.words))
    }

    @Test fun hashIgnoresProgressOfTheGame() {
        val r = GridGenerator.generate(synthetic, 8, 8, 5L)
        val base = GridGenerator.boardHash(8, 8, r.cells, r.words)
        val played = r.words.mapIndexed { i, w -> if (i == 0) w.copy(foundBy = "p1", foundCells = w.cells) else w }
        assertEquals(base, GridGenerator.boardHash(8, 8, r.cells, played))
    }

    @Test fun hashFitsUnsigned32Bits() {
        val h = hashOf(GridGenerator.generate(synthetic, 6, 6, 1L), 6, 6)
        assertTrue(h in 0L..0xFFFF_FFFFL)
    }

    /**
     * Regression pin: the board for a fixed seed must never change by accident (letter weights, RNG use,
     * word order). If you change the generator ON PURPOSE, update these values - and note that old and new
     * app versions can no longer play together (the START boardHash check will refuse the match).
     */
    @Test fun goldenBoardHashes() {
        assertEquals(GOLDEN_6, hashOf(GridGenerator.generate(synthetic, 6, 6, 2024L), 6, 6))
        assertEquals(GOLDEN_14, hashOf(GridGenerator.generate(synthetic, 14, 14, 2024L), 14, 14))
    }

    private companion object {
        const val GOLDEN_6 = 621082956L
        const val GOLDEN_14 = 4977408L
    }
}
