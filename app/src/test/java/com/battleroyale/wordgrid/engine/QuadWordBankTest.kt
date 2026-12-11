package com.battleroyale.wordgrid.engine

import com.battleroyale.wordgrid.engine.quad.QuadWordBank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QuadWordBankTest {

    private fun fake(len: Int, n: Int): List<String> =
        List(n) { i -> String(CharArray(len) { pos -> 'A' + ((i / Math.pow(26.0, pos.toDouble()).toInt()) % 26) }) }

    private fun expectRejected(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun shippedListHasAtMostAThousandWords() {
        val raw = listOf("words4", "words5", "words6").sumOf { QuadTestAssets.list(it).size }
        assertTrue("quad_words.json has $raw entries", raw <= QuadWordBank.MAX_WORDS)
        assertEquals(raw, QuadTestAssets.bank.size)           // no duplicates were silently merged
    }

    @Test fun shippedWordsAreCleanAndRealWords() {
        val valid = TestAssets.valid.map { it.uppercase() }.toHashSet()
        for (len in 4..6) {
            val words = QuadTestAssets.bank.words(len)
            assertTrue("words$len is too small", words.size >= QuadWordBank.MIN_PER_LENGTH)
            for (w in words) {
                assertEquals(len, w.length)
                assertTrue("$w must be A-Z", w.all { it in 'A'..'Z' })
                assertTrue("$w is not in valid.json", w in valid)
            }
        }
    }

    @Test fun wordsAreSortedSoFileOrderDoesNotMatter() {
        val shuffled = QuadWordBank.of(
            QuadTestAssets.list("words4").reversed(), QuadTestAssets.list("words5").reversed(), QuadTestAssets.list("words6").reversed()
        )
        for (len in 4..6) assertEquals(QuadTestAssets.bank.words(len), shuffled.words(len))
    }

    @Test fun normalisesCaseWhitespaceAndDuplicates() {
        val bank = QuadWordBank.of(fake(4, 40) + " " + fake(4, 5).map { it.lowercase() }, fake(5, 40), fake(6, 40))
        assertEquals(40, bank.words(4).size)
        assertEquals(120, bank.size)
    }

    @Test fun rejectsAWordInTheWrongList() {
        expectRejected { QuadWordBank.of(fake(4, 40) + "FIVES", fake(5, 40), fake(6, 40)) }
    }

    @Test fun rejectsNonLetters() {
        expectRejected { QuadWordBank.of(fake(4, 40) + "AB-D", fake(5, 40), fake(6, 40)) }
    }

    @Test fun rejectsAListThatIsTooShort() {
        expectRejected { QuadWordBank.of(fake(4, 10), fake(5, 40), fake(6, 40)) }
    }

    @Test fun rejectsMoreThanAThousandWords() {
        expectRejected { QuadWordBank.of(fake(4, 400), fake(5, 400), fake(6, 201)) }
        assertFalse(QuadWordBank.of(fake(4, 400), fake(5, 400), fake(6, 200)).size > QuadWordBank.MAX_WORDS)
    }
}
