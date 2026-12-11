package com.battleroyale.wordgrid.engine

import com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator
import com.battleroyale.wordgrid.engine.quad.QuadWordBank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QuadBoardGeneratorTest {

    private val bank = QuadTestAssets.bank
    private val side = QuadBoardGenerator.SIDE

    private fun adjacent(a: Int, b: Int) = Math.abs(a % side - b % side) + Math.abs(a / side - b / side) == 1

    /** Every rule of one Royal Twist board. */
    private fun checkBoard(b: BoardData) {
        assertEquals(25, b.cells.size)
        assertEquals(5, b.words.size)
        assertEquals(25, b.words.sumOf { it.length })
        assertTrue(b.words.all { it.length in 4..6 && it.planted })

        // zero filler: the words' paths cover every cell exactly once
        val covered = b.words.flatMap { it.cells }
        assertEquals(25, covered.size)
        assertEquals((0 until 25).toList(), covered.sorted())

        for ((i, w) in b.words.withIndex()) {
            assertEquals("w_$i", w.id)
            assertEquals(w.length, w.cells.size)
            assertEquals(w.text, w.cells.map { b.cells[it].char }.joinToString(""))   // letters sit on the path
            for (k in 1 until w.cells.size) assertTrue("path of ${w.text} is not orthogonal", adjacent(w.cells[k - 1], w.cells[k]))
        }
        for ((i, c) in b.cells.withIndex()) {
            assertEquals(i, c.index); assertEquals(i % side, c.x); assertEquals(i / side, c.y)
            assertTrue(c.char in 'A'..'Z')
        }
    }

    /** Self-avoiding left/right/up/down paths that spell [word] (independent of the generator's own check). */
    private fun traces(b: BoardData, word: String): Int {
        val seen = BooleanArray(25)
        var n = 0
        fun go(cell: Int, i: Int) {
            if (i == word.length - 1) { n++; return }
            for (j in 0 until 25) {
                if (!seen[j] && adjacent(cell, j) && b.cells[j].char == word[i + 1]) { seen[j] = true; go(j, i + 1); seen[j] = false }
            }
        }
        for (s in 0 until 25) if (b.cells[s].char == word[0]) { seen[s] = true; go(s, 0); seen[s] = false }
        return n
    }

    @Test fun everyRoundHasFourValidBoards() {
        for (seed in 1L..60L) {
            val round = QuadBoardGenerator.generateRound(bank, seed)
            assertEquals(4, round.size)
            round.forEach { checkBoard(it) }
        }
    }

    @Test fun noWordRepeatsWithinARound() {
        for (seed in 1L..60L) {
            val texts = QuadBoardGenerator.generateRound(bank, seed).flatMap { b -> b.words.map { it.text } }
            assertEquals(20, texts.size)
            assertEquals("seed $seed repeated a word", 20, texts.toSet().size)
        }
    }

    @Test fun wordsComeFromTheBankOnly() {
        val all = (4..6).flatMap { bank.words(it) }.toHashSet()
        for (seed in 100L..130L) {
            QuadBoardGenerator.generateRound(bank, seed).forEach { b -> assertTrue(b.words.all { it.text in all }) }
        }
    }

    @Test fun lengthsAreAlwaysOneOfTheThreePatterns() {
        val patterns = QuadBoardGenerator.LENGTH_PATTERNS.map { it.sorted() }.toSet()
        val seen = HashSet<List<Int>>()
        for (seed in 1L..80L) {
            QuadBoardGenerator.generateRound(bank, seed).forEach { b ->
                val lens = b.words.map { it.length }.sorted()
                assertTrue("unexpected lengths $lens", lens in patterns)
                seen.add(lens)
            }
        }
        assertEquals("all three length mixes should show up", patterns, seen)
    }

    @Test fun everyWordHasExactlyOneReadingOnItsBoard() {
        for (seed in 1L..40L) {
            QuadBoardGenerator.generateRound(bank, seed).forEach { b ->
                for (w in b.words) assertEquals("${w.text} (seed $seed) can be traced elsewhere", 1, traces(b, w.text))
            }
        }
    }

    @Test fun wordsTwistInsteadOfRunningStraight() {
        // The strict snaking rules apply to (almost) every board: no word is a straight line of 4+ cells,
        // and none runs more than 3 cells straight in a row.
        var boards = 0
        var strict = 0
        for (seed in 1L..40L) {
            QuadBoardGenerator.generateRound(bank, seed).forEach { b ->
                boards++
                val ok = b.words.all { w ->
                    var longest = 1
                    var run = 1
                    for (k in 2 until w.cells.size) {
                        val d1 = w.cells[k - 1] - w.cells[k - 2]
                        val d2 = w.cells[k] - w.cells[k - 1]
                        run = if (d1 == d2) run + 1 else 1
                        longest = maxOf(longest, run)
                    }
                    longest + 1 <= 3 && w.cells.size >= 4
                }
                if (ok) strict++
            }
        }
        assertTrue("only $strict / $boards boards follow the snaking rules", strict * 100 >= boards * 95)
    }

    @Test fun sameSeedGivesTheSameRound() {
        val a = QuadBoardGenerator.generateRound(bank, 4242L)
        val b = QuadBoardGenerator.generateRound(bank, 4242L)
        assertEquals(a, b)
        assertEquals(QuadBoardGenerator.roundHash(a), QuadBoardGenerator.roundHash(b))
    }

    @Test fun differentSeedsGiveDifferentRounds() {
        val hashes = (1L..30L).map { QuadBoardGenerator.roundHash(QuadBoardGenerator.generateRound(bank, it)) }.toSet()
        assertEquals(30, hashes.size)
    }

    @Test fun roundHashIgnoresProgressButSeesTheBoards() {
        val round = QuadBoardGenerator.generateRound(bank, 9L)
        val base = QuadBoardGenerator.roundHash(round)
        val played = round.mapIndexed { i, b ->
            if (i == 0) b.copy(words = b.words.mapIndexed { k, w -> if (k == 0) w.copy(foundBy = "p0", foundCells = w.cells) else w }) else b
        }
        assertEquals(base, QuadBoardGenerator.roundHash(played))
        assertNotEquals(base, QuadBoardGenerator.roundHash(round.reversed()))
        assertNotEquals(base, QuadBoardGenerator.roundHash(round.drop(1)))
    }

    @Test fun worksWithTheSmallestAllowedBank() {
        // Minimum pool per length (30), made of unrelated pseudo-words: boards must still come out valid.
        val rnd = Random(5)
        fun pool(len: Int): List<String> {
            val out = LinkedHashSet<String>()
            while (out.size < 30) out.add(String(CharArray(len) { 'A' + rnd.nextInt(26) }))
            return out.toList()
        }
        val tiny = QuadWordBank.of(pool(4), pool(5), pool(6))
        for (seed in 1L..10L) QuadBoardGenerator.generateRound(tiny, seed).forEach { checkBoard(it) }
    }

    @Test fun serpentineFallbackIsAlwaysAValidPartition() {
        for (seed in 0L..40L) {
            val rng = Random(seed)
            val lens = QuadBoardGenerator.LENGTH_PATTERNS[(seed % 3).toInt()].shuffled(rng)
            val shape = QuadBoardGenerator.serpentine(lens, rng)
            assertEquals(lens, shape.map { it.size })
            assertEquals((0 until 25).toList(), shape.flatMap { it.toList() }.sorted())
            for (p in shape) for (k in 1 until p.size) assertTrue(adjacent(p[k - 1], p[k]))
        }
    }

    @Test fun relaxedLevelsAlwaysFindAPartition() {
        for (level in 1..2) for (seed in 0L..50L) {
            val rng = Random(seed)
            val lens = QuadBoardGenerator.LENGTH_PATTERNS[(seed % 3).toInt()].shuffled(rng)
            val shape = QuadBoardGenerator.partition(lens, rng, level)
            assertNotNull("level $level seed $seed", shape)
            assertEquals((0 until 25).toList(), shape!!.flatMap { it.toList() }.sorted())
        }
    }
}
