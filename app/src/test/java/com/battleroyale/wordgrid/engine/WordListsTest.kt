package com.battleroyale.wordgrid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WordListsTest {

    private val blocked = setOf("WHORE", "KILL", "DRUG", "HELL", "MURDER", "SEXUAL", "PENIS", "VODKA")
    private val inflections = listOf("WORDS", "BOOKS", "PLAYED", "GOING", "BARK", "CARS")

    /** A single row of cells spelling [word]. */
    private fun row(word: String) = word.mapIndexed { i, ch -> Cell(i, i, 0, ch) }

    private fun evaluate(word: String, dict: Set<String>): MatchResult =
        WordValidator.evaluate(word.indices.toList(), row(word), emptyList(), word.length, dict)

    // ---------------------------------------------------------------- the shipped assets

    @Test fun assetsAreConsistent() {
        val t = TestAssets.targets
        val v = TestAssets.valid.toSet()
        assertTrue("targets.json should be a decent pool", t.size > 5000)
        assertTrue("valid.json should be large", v.size > 50_000)
        assertTrue("every target must also score", v.containsAll(t))
        assertTrue("targets are 4-8 letters A-Z", t.all { it.length in 4..8 && it.all { c -> c in 'A'..'Z' } })
        assertTrue("valid words are 4+ letters A-Z", v.all { it.length >= 4 && it.all { c -> c in 'A'..'Z' } })
        assertEquals("no duplicates in targets", t.size, t.toSet().size)
    }

    @Test fun unsuitableWordsAreNotTargets() {
        val t = TestAssets.targets.toSet()
        for (w in blocked) assertFalse("$w must not be a hidden-word candidate", w in t)
    }

    @Test fun inflectedWordsScore() {
        val dict = TestAssets.dictionary.valid
        for (w in inflections) {
            assertEquals(w, MatchResult.FoundExtra(w), evaluate(w, dict))
        }
    }

    @Test fun blockedWordsStillScoreWhenTraced() {
        // valid.json is the scoring list: only targets.json is filtered
        val dict = TestAssets.dictionary.valid
        assertTrue("KILL" in dict && "HELL" in dict)
    }

    // ---------------------------------------------------------------- "Not a word" vs "Backwards"

    @Test fun notAWordIsDistinctFromBackwards() {
        val dict = setOf("WORD", "BOOKS")
        assertEquals(MatchResult.NotAWord("XQZV"), evaluate("XQZV", dict))
        assertEquals(MatchResult.Backwards("WORD"), evaluate("DROW", dict))
        assertEquals(MatchResult.Backwards("BOOKS"), evaluate("SKOOB", dict))
        assertEquals(MatchResult.FoundExtra("WORD"), evaluate("WORD", dict))
    }

    @Test fun shortOrBrokenSelectionsAreNotReportedAsNotAWord() {
        val dict = setOf("WORD")
        assertEquals(MatchResult.None, evaluate("XQZ", dict))                       // under 4 cells
        val cells = row("XQZVW")
        assertEquals(MatchResult.None, WordValidator.evaluate(listOf(0, 1, 3, 4), cells, emptyList(), 5, dict)) // gap in the path
        assertEquals(MatchResult.None, WordValidator.evaluate(listOf(0, 1, 0, 1), cells, emptyList(), 5, dict)) // revisits a cell
    }

    @Test fun claimPathRejectsNotAWord() {
        val state = GameState(
            rows = 1, cols = 4, cells = row("XQZV"), players = listOf(Player("p0", "A", 0xFF000000L)),
            phase = GamePhase.PLAYING
        )
        assertEquals(null, WordValidator.claimPath(state, setOf("WORD"), "p0", listOf(0, 1, 2, 3)))
    }

    // ---------------------------------------------------------------- generator uses the two lists correctly

    @Test fun hiddenWordsComeFromTargetsOnly() {
        val targets = TestAssets.targets.toSet()
        for ((size, seed) in listOf(6 to 1L, 8 to 2L, 12 to 3L, 20 to 4L, 20 to 5L, 30 to 6L)) {
            val r = GridGenerator.generate(TestAssets.dictionary, size, size, seed)
            assertTrue("no hidden words at $size/$seed", r.words.isNotEmpty())
            for (w in r.words) assertTrue("${w.text} is not a target", w.text in targets)
            for (w in r.words) assertTrue(w.text in TestAssets.dictionary.valid)
        }
    }

    @Test fun noStraightLineWordOfAnyKindFromFillerLetters() {
        val valid = TestAssets.valid.map { it.uppercase() }.toSet()   // independent of the generator's own set
        for ((size, seed) in listOf(6 to 11L, 8 to 12L, 12 to 13L, 20 to 14L, 25 to 15L)) {
            val r = GridGenerator.generate(TestAssets.dictionary, size, size, seed)
            assertTrue("fell back to the emergency layout at $size/$seed", r.relax < 3)
            val isTarget = BooleanArray(size * size)
            for (w in r.words) for (c in w.cells) isTarget[c] = true
            val lines = ArrayList<IntArray>()
            for (i in 0 until size) {
                lines.add(IntArray(size) { i * size + it })      // row i
                lines.add(IntArray(size) { it * size + i })      // column i
            }
            for (line in lines) for (dir in 0..1) {
                val cells = if (dir == 0) line else line.reversedArray()
                val s = String(CharArray(size) { r.cells[cells[it]].char })
                for (a in 0..size - 4) for (b in a + 4..minOf(size, a + 15)) {
                    if (s.substring(a, b) in valid) {
                        val inWord = cells.slice(a until b)
                        assertTrue("accidental word ${s.substring(a, b)} at $size/$seed uses filler cells", inWord.all { isTarget[it] })
                    }
                }
            }
        }
    }

    @Test fun boardDoesNotDependOnWordFileOrder() {
        val a = GridGenerator.generate(TestAssets.dictionary, 12, 12, 99L)
        val shuffled = GridGenerator.buildDictionary(
            TestAssets.targets.shuffled(Random(1)), TestAssets.valid.shuffled(Random(2))
        )
        val b = GridGenerator.generate(shuffled, 12, 12, 99L)
        assertEquals(a.cells.map { it.char }, b.cells.map { it.char })
        assertEquals(a.words.map { it.text to it.cells }, b.words.map { it.text to it.cells })
    }

    @Test fun validAlwaysContainsTheTargets() {
        val d = GridGenerator.buildDictionary(listOf("lamp", "Tree", "no", "toolong9x", "abcdefghi"), listOf("PLAYED"))
        assertTrue(d.valid.containsAll(listOf("LAMP", "TREE", "PLAYED")))
        assertEquals(setOf("LAMP", "TREE"), d.byLen[4]!!.toSet())
        assertFalse("too short" , "NO" in d.valid)
    }
}
