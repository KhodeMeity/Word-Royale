package com.battleroyale.wordgrid.engine

import com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator
import com.battleroyale.wordgrid.engine.quad.QuadWordBank
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Single source of truth for one game. Pure Kotlin (no android.* imports). */
class GameEngine {

    private val _state = MutableStateFlow(GameState())
    val state: StateFlow<GameState> = _state.asStateFlow()

    private val lock = Any()
    private var timerJob: Job? = null

    /** Upper-case valid words (4+ letters, inflections included): any of them, traced forward, scores. */
    @Volatile
    private var dictSet: Set<String> = emptySet()

    /** Generates the board off the main thread, then publishes a PLAYING state. */
    suspend fun startGame(dictionary: GridGenerator.Dictionary, config: GameConfig, players: List<Player>, seed: Long) {
        val result = withContext(Dispatchers.Default) {
            GridGenerator.generate(dictionary, config.rows, config.cols, seed)
        }
        dictSet = dictionary.valid
        synchronized(lock) {
            timerJob?.cancel()
            _state.value = GameState(
                rows = config.rows,
                cols = config.cols,
                cells = result.cells,
                words = result.words,
                players = players.map { it.copy(score = 0, wordsFound = 0) },
                mode = config.mode,
                durationSec = config.durationSec,
                remainingSec = if (config.mode == GameMode.TIMED) config.durationSec else 0,
                phase = GamePhase.PLAYING,
                seed = seed
            )
        }
    }

    /**
     * Royal Twist: generates the whole round (four 5x5 boards, no filler letters) off the main thread and
     * publishes a PLAYING state showing the first board. Only the words of each board score (no dictionary).
     */
    suspend fun startQuadGame(bank: QuadWordBank, config: GameConfig, players: List<Player>, seed: Long) {
        val boards = withContext(Dispatchers.Default) { QuadBoardGenerator.generateRound(bank, seed) }
        dictSet = emptySet()
        synchronized(lock) {
            timerJob?.cancel()
            val first = boards.first()
            _state.value = GameState(
                rows = QuadBoardGenerator.SIDE,
                cols = QuadBoardGenerator.SIDE,
                cells = first.cells,
                words = first.words,
                players = players.map { it.copy(score = 0, wordsFound = 0) },
                mode = config.mode,
                durationSec = config.durationSec,
                remainingSec = if (config.mode == GameMode.TIMED) config.durationSec else 0,
                phase = GamePhase.PLAYING,
                seed = seed,
                style = GameStyle.QUAD,
                boardIndex = 0,
                boards = boards
            )
        }
    }

    /** Runs the countdown (TIMED only). Call on the authority (solo / host). */
    fun startTimer(scope: CoroutineScope) {
        timerJob?.cancel()
        val s = _state.value
        if (s.mode != GameMode.TIMED || s.phase != GamePhase.PLAYING) return
        timerJob = scope.launch {
            while (true) {
                delay(1000)
                val cur = _state.value
                if (cur.phase != GamePhase.PLAYING) break
                val next = cur.remainingSec - 1
                if (next <= 0) {
                    setRemaining(0)
                    finish()
                    break
                } else {
                    setRemaining(next)
                }
            }
        }
    }

    /** What the selection spells (forward / backwards / nothing), without changing state. */
    fun evaluate(selected: List<Int>): MatchResult {
        val s = _state.value
        if (s.phase != GamePhase.PLAYING) return MatchResult.None
        return WordValidator.evaluate(selected, s.cells, s.words, s.cols, dictSet, strictPaths = s.style == GameStyle.QUAD)
    }

    /** Applies a claim. Returns false if it was invalid (unknown, already claimed, game not running). */
    fun claim(wordId: String, playerId: String, path: List<Int>? = null, allowFinished: Boolean = false): Boolean {
        synchronized(lock) {
            val next = WordValidator.claim(_state.value, wordId, playerId, path, allowFinished) ?: return false
            _state.value = next
            if (next.phase == GamePhase.FINISHED) timerJob?.cancel()
            return true
        }
    }

    /** Like [claim] but also returns the claimed word (it is no longer in the state when the claim cleared a Royal Twist board). */
    fun claimWord(wordId: String, playerId: String, path: List<Int>? = null): Claimed? {
        synchronized(lock) {
            val (next, word) = WordValidator.claimWord(_state.value, wordId, playerId, path) ?: return null
            _state.value = next
            if (next.phase == GamePhase.FINISHED) timerJob?.cancel()
            return Claimed(word, next)
        }
    }

    /** A successful claim: the word, and the game state exactly as it was right after this claim. */
    class Claimed(val word: PlacedWord, val state: GameState)

    /**
     * Claims whatever [path] spells (hidden word or any dictionary word). Returns the claimed word plus
     * the post-claim state snapshot (taken under the lock, so it never contains a later claim), or null
     * if the path is not a valid new word. [allowFinished]: also apply it after the round ended locally.
     */
    fun claimPath(playerId: String, path: List<Int>, allowFinished: Boolean = false): Claimed? {
        synchronized(lock) {
            val (next, word) = WordValidator.claimPath(_state.value, dictSet, playerId, path, allowFinished) ?: return null
            _state.value = next
            if (next.phase == GamePhase.FINISHED) timerJob?.cancel()
            return Claimed(word, next)
        }
    }

    /** Overwrites scores with the host's authoritative values. */
    fun applyPlayers(players: List<Player>) {
        synchronized(lock) { _state.value = _state.value.copy(players = players) }
    }

    fun setRemaining(sec: Int) {
        synchronized(lock) { _state.value = _state.value.copy(remainingSec = sec.coerceAtLeast(0)) }
    }

    fun finish() {
        synchronized(lock) {
            timerJob?.cancel()
            val s = _state.value
            if (s.phase == GamePhase.PLAYING) _state.value = s.copy(phase = GamePhase.FINISHED)
        }
    }

    fun reset() {
        synchronized(lock) {
            timerJob?.cancel()
            _state.value = GameState()
        }
    }
}
