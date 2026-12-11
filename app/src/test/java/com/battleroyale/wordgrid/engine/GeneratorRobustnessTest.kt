package com.battleroyale.wordgrid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GeneratorRobustnessTest {

    private fun randomWords(count: Int, len: Int, seed: Int): List<String> {
        val rnd = Random(seed)
        return List(count) { String(CharArray(len) { 'A' + rnd.nextInt(26) }) }
    }

    private fun dict(words: List<String>) = GridGenerator.buildDictionary(words, words)

    // (b) fallbackLayout: empty 4-letter pool used to crash with nextInt(0)
    @Test fun fallbackWithNoFourLetterWordsDoesNotCrash() {
        // 8-letter words can never be placed on a 6x6 board (max word length 7), so every attempt fails
        val r = GridGenerator.generate(dict(randomWords(300, 8, 1)), 6, 6, 5L)
        assertEquals(3, r.relax)                    // emergency layout
        assertEquals(36, r.cells.size)
        assertTrue(r.words.isEmpty())
    }

    // (b) fallbackLayout: more blocks than distinct words used to emit duplicates
    @Test fun fallbackCapsCountAtPoolSizeAndKeepsWordsDistinct() {
        val four = listOf("ABCD", "EFGH", "IJKL")                    // 3 distinct non-palindromes, 6x6 wants 4
        val r = GridGenerator.generate(dict(four + randomWords(100, 8, 2)), 6, 6, 9L)
        assertEquals(3, r.relax)
        assertEquals(3, r.words.size)
        assertEquals(r.words.size, r.words.map { it.text }.toSet().size)
        assertEquals(four.toSet(), r.words.map { it.text }.toSet())
        assertEquals(12, r.words.flatMap { it.cells }.toSet().size)   // and they do not overlap
    }

    @Test fun fallbackNeverRepeatsAWordOrItsReversal() {
        val pool = listOf("ABCD", "DCBA", "EFGH", "HGFE", "IJKL", "MNOP", "PONM", "QRST")   // 5 distinct reading directions
        val r = GridGenerator.generate(dict(pool + randomWords(100, 8, 3)), 8, 8, 4L)
        assertEquals(3, r.relax)
        val texts = r.words.map { it.text }
        val canon = texts.map { minOf(it, it.reversed()) }
        assertEquals("no word may repeat or appear reversed: $texts", canon.size, canon.toSet().size)
        assertEquals(5, texts.size)                                  // capped at the 5 usable words (8x8 would want 7)
    }

    // (c) tryLayout used to demand >= 4 words even when pickLengths produced only 3
    @Test fun smallBoardWithThreeWordLayoutsStillSucceeds() {
        // Only 6-letter words: on 6x6 a layout is [6, 6, 6] = exactly 3 words, never 4
        val d = dict(randomWords(400, 6, 7))
        for (seed in 1L..4L) {
            val r = GridGenerator.generate(d, 6, 6, seed)
            assertTrue("seed $seed fell back to the emergency layout", r.relax < 3)
            assertEquals(3, r.words.size)
        }
    }

    // (a) the biggest allowed board generates at once, with every placement rule intact
    @Test fun hundredByHundredSucceedsFirstTryAndFast() {
        val t0 = System.nanoTime()
        val r = GridGenerator.generate(TestAssets.dictionary, 100, 100, 1L)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(0, r.relax)
        assertTrue("attempt ${r.attempt}", r.attempt <= 5)
        assertTrue("took ${ms}ms", ms < 20_000)
        assertTrue(r.words.size > 500)
    }

    @Test fun mediumBoardsDoNotNeedRelaxingEither() {
        for ((n, seed) in listOf(12 to 1L, 20 to 2L, 30 to 3L, 50 to 4L)) {
            val r = GridGenerator.generate(TestAssets.dictionary, n, n, seed)
            assertEquals("${n}x$n relaxed", 0, r.relax)
            assertTrue("${n}x$n needed attempt ${r.attempt}", r.attempt <= 10)
        }
    }
}
