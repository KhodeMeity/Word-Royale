package com.battleroyale.wordgrid.engine

import com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuadRulesTest {

    private val bank = QuadTestAssets.bank
    private val me = "p0"

    private fun startState(seed: Long): GameState {
        val boards = QuadBoardGenerator.generateRound(bank, seed)
        return GameState(
            rows = 5, cols = 5, cells = boards[0].cells, words = boards[0].words,
            players = listOf(Player(me, "Me", 0xFF4FC3F7L)),
            mode = GameMode.ENDLESS, phase = GamePhase.PLAYING, seed = seed,
            style = GameStyle.QUAD, boardIndex = 0, boards = boards
        )
    }

    private fun eval(s: GameState, path: List<Int>) =
        WordValidator.evaluate(path, s.cells, s.words, s.cols, emptySet(), strictPaths = true)

    @Test fun forwardAlongTheWordsOwnPathScores() {
        val s = startState(1L)
        for (w in s.words) assertEquals(MatchResult.Found(w), eval(s, w.cells))
    }

    @Test fun walkingTheSameCellsBackwardsNeverScores() {
        val s = startState(2L)
        for (w in s.words) {
            val r = eval(s, w.cells.reversed())
            assertTrue("${w.text} backwards gave $r", r is MatchResult.Backwards)
            assertEquals(w.text, (r as MatchResult.Backwards).text)
            assertNull(WordValidator.claimPath(s, emptySet(), me, w.cells.reversed()))
        }
    }

    @Test fun aPartOrAnExtensionOfAWordIsNotAWord() {
        val s = startState(3L)
        val w = s.words.first { it.length >= 5 }
        assertTrue(eval(s, w.cells.dropLast(1)) is MatchResult.NotAWord || eval(s, w.cells.dropLast(1)) == MatchResult.None)
        assertNull(WordValidator.claimPath(s, emptySet(), me, w.cells.dropLast(1)))
        assertNull(WordValidator.claimPath(s, emptySet(), me, w.cells.drop(1).let { if (it.size >= 4) it else emptyList() }))
    }

    @Test fun aClaimWithTheRightLettersOnAnotherPathIsRefused() {
        val s = startState(4L)
        val w = s.words.first()
        // Same word id and letters, but not the word's own cells: the strict rule refuses it.
        val other = w.cells.reversed()
        assertNull(WordValidator.claim(s, w.id, me, other))
        assertNotNull(WordValidator.claim(s, w.id, me, w.cells))
    }

    @Test fun noDictionaryWordsScore() {
        val s = startState(5L)
        // Even if the dictionary contained every word, Royal Twist never awards "extra" words.
        val everything = (4..6).flatMap { bank.words(it) }.toSet()
        for (w in s.words) {
            val r = WordValidator.evaluate(w.cells.reversed(), s.cells, s.words, s.cols, everything, strictPaths = true)
            assertFalse(r is MatchResult.FoundExtra)
        }
    }

    @Test fun clearingABoardMovesOnToTheNextOne() {
        var s = startState(6L)
        val firstBoardWords = s.words
        val secondBoardWords = s.boards[1].words
        var claimedWord: PlacedWord? = null
        for ((i, w) in firstBoardWords.withIndex()) {
            val (next, word) = WordValidator.claimPath(s, emptySet(), me, w.cells)!!
            assertEquals(w.text, word.text)          // the claimed word, even when this claim cleared the board
            assertEquals(me, word.foundBy)
            claimedWord = word
            s = next
            if (i < 4) {
                assertEquals(0, s.boardIndex)
                assertEquals(GamePhase.PLAYING, s.phase)
            }
        }
        assertEquals(1, s.boardIndex)
        assertEquals(GamePhase.PLAYING, s.phase)
        assertEquals(secondBoardWords, s.words)
        assertEquals(s.boards[1].cells, s.cells)
        assertTrue(s.words.all { it.foundBy == null })
        assertEquals(5, s.remainingWordCount)
        assertEquals(firstBoardWords.map { it.copy(foundBy = me, foundCells = it.cells) }, s.boards[0].words)
        assertNotNull(claimedWord)
        assertEquals(firstBoardWords.sumOf { ScoringEngine.scoreForLength(it.length) }, s.players[0].score)
        assertEquals(1, s.boardsCleared)
    }

    @Test fun theRoundEndsWhenTheLastBoardIsCleared() {
        var s = startState(7L)
        var claims = 0
        while (s.phase == GamePhase.PLAYING) {
            val w = s.words.first { it.foundBy == null }
            s = WordValidator.claimPath(s, emptySet(), me, w.cells)!!.first
            claims++
            assertTrue(claims <= 20)
        }
        assertEquals(20, claims)
        assertEquals(GamePhase.FINISHED, s.phase)
        assertEquals(3, s.boardIndex)
        assertEquals(4, s.boardsCleared)
        assertEquals(20, s.allWords.size)
        assertTrue(s.allWords.all { it.foundBy == me })
        assertEquals(20, s.players[0].wordsFound)
    }

    @Test fun anAlreadyFoundWordIsReportedAndNotScoredTwice() {
        var s = startState(8L)
        val w = s.words.first()
        s = WordValidator.claimPath(s, emptySet(), me, w.cells)!!.first
        assertEquals(MatchResult.AlreadyFound(w.text), eval(s, w.cells))
        assertNull(WordValidator.claimPath(s, emptySet(), me, w.cells))
    }

    @Test fun royaleBoardsAreUnaffectedByTheStrictRule() {
        // A normal game never uses strict paths: a word may be traced along any touching path that spells it.
        val royale = GridGenerator.generate(TestAssets.dictionary, 8, 8, 11L)
        val state = GameState(
            rows = 8, cols = 8, cells = royale.cells, words = royale.words,
            players = listOf(Player(me, "Me", 0xFF4FC3F7L)), mode = GameMode.ENDLESS, phase = GamePhase.PLAYING
        )
        assertEquals(GameStyle.ROYALE, state.style)
        val w = state.words.first()
        assertEquals(MatchResult.Found(w), WordValidator.evaluate(w.cells, state.cells, state.words, 8, TestAssets.dictionary.valid))
        val claimed = WordValidator.claim(state, w.id, me, w.cells)
        assertNotNull(claimed)
        assertEquals(0, claimed!!.boardIndex)
        assertEquals(1, claimed.boardCount)
    }

    @Test fun engineStartsAQuadRoundAndKeepsItInSync() = runBlocking {
        val engine = GameEngine()
        val players = listOf(Player(me, "Me", 0xFF4FC3F7L), Player("p1", "Bot", 0xFFFF7043L))
        engine.startQuadGame(bank, GameConfig(5, 5, GameMode.ENDLESS, 0, GameStyle.QUAD), players, 77L)
        val s0 = engine.state.value
        assertEquals(GameStyle.QUAD, s0.style)
        assertEquals(4, s0.boardCount)
        assertEquals(GamePhase.PLAYING, s0.phase)
        assertEquals(5, s0.rows); assertEquals(5, s0.cols); assertEquals(25, s0.cells.size)

        val first = s0.words[0]
        assertTrue(engine.evaluate(first.cells.reversed()) is MatchResult.Backwards)
        assertEquals(MatchResult.Found(first), engine.evaluate(first.cells))

        // clear board 1 through claimWord (what the bots use): the claimed word comes back, the board advances
        var last: GameEngine.Claimed? = null
        for (w in s0.words) last = engine.claimWord(w.id, "p1")
        assertEquals(s0.words.last().text, last!!.word.text)
        assertEquals(1, engine.state.value.boardIndex)
        assertEquals(1, engine.state.value.boardsCleared)

        // a host and a client that start from the same seed build the same round
        val other = GameEngine()
        other.startQuadGame(bank, GameConfig(5, 5, GameMode.ENDLESS, 0, GameStyle.QUAD), players, 77L)
        assertEquals(QuadBoardGenerator.roundHash(s0.boards), QuadBoardGenerator.roundHash(other.state.value.boards))
    }
}
