package com.battleroyale.wordgrid.engine

import kotlin.math.abs
import kotlin.math.sign

sealed class MatchResult {
    /** The selection spells a hidden word forward. */
    data class Found(val word: PlacedWord) : MatchResult()

    /** The selection spells an ordinary dictionary word forward that nobody has claimed yet. */
    data class FoundExtra(val text: String) : MatchResult()

    /** The selection spells a word that was already claimed. */
    data class AlreadyFound(val text: String) : MatchResult()

    /** The selection spells a word (hidden or dictionary) from its last letter to its first. Never scores. */
    data class Backwards(val text: String) : MatchResult()

    /** A legal 4+ cell path that spells no word, forward or backwards. */
    data class NotAWord(val text: String) : MatchResult()

    object None : MatchResult()
}

object WordValidator {

    /** Selection / path directions as (dx, dy): left, right, up, down. No diagonals. */
    val DIRECTIONS: List<Pair<Int, Int>> = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    /** Neighbouring cells: same row or column, one step apart. */
    fun areAdjacent(a: Int, b: Int, cols: Int): Boolean {
        return abs(a % cols - b % cols) + abs(a / cols - b / cols) == 1
    }

    /**
     * Extends the selection by one touching cell, or backtracks.
     * - empty selection: starts on the target
     * - target == last or already selected: unchanged
     * - target == selected[size - 2]: pops the last cell (backtrack)
     * - otherwise appends if the target is the left/right/up/down neighbour of the last cell
     */
    fun extendSelection(selected: List<Int>, target: Int, total: Int, cols: Int): List<Int> {
        if (target !in 0 until total) return selected
        if (selected.isEmpty()) return listOf(target)
        val last = selected.last()
        if (target == last) return selected
        if (selected.size >= 2 && target == selected[selected.size - 2]) {
            return selected.subList(0, selected.size - 1).toList()
        }
        if (target in selected) return selected
        if (!areAdjacent(last, target, cols)) return selected
        return selected + target
    }

    /**
     * Walks the selection toward [target] one neighbouring cell at a time, so a fast finger that
     * skips cells between two touch events still yields a connected path.
     */
    fun moveSelection(selected: List<Int>, target: Int, total: Int, cols: Int): List<Int> {
        if (selected.isEmpty()) return extendSelection(selected, target, total, cols)
        var current = selected
        var guard = 0
        while (guard++ < 512) {
            val last = current.last()
            if (last == target) break
            val lx = last % cols
            val ly = last / cols
            val tx = target % cols
            val ty = target / cols
            val next = if (abs(tx - lx) >= abs(ty - ly)) (lx + (tx - lx).sign) + ly * cols
            else lx + (ly + (ty - ly).sign) * cols
            val updated = extendSelection(current, next, total, cols)
            if (updated == current) break
            current = updated
        }
        return current
    }

    /**
     * Any touching (left/right/up/down) path of 4+ cells that spells a dictionary word forward scores,
     * once per word per game. Hidden words are recognised first. The reverse spelling never scores.
     */
    fun evaluate(
        selected: List<Int>, cells: List<Cell>, words: List<PlacedWord>, cols: Int,
        dictionary: Set<String> = emptySet(), strictPaths: Boolean = false
    ): MatchResult {
        if (selected.size < 4) return MatchResult.None
        if (selected.toSet().size != selected.size) return MatchResult.None
        if (selected.any { it !in cells.indices }) return MatchResult.None
        for (i in 1 until selected.size) {
            if (!areAdjacent(selected[i - 1], selected[i], cols)) return MatchResult.None
        }
        if (strictPaths) return evaluateOnPlantedPaths(selected, cells, words)
        val s = String(CharArray(selected.size) { cells[selected[it]].char })
        val rs = s.reversed()
        words.firstOrNull { it.planted && it.foundBy == null && it.text == s }?.let { return MatchResult.Found(it) }
        if (words.any { it.foundBy != null && it.text == s }) return MatchResult.AlreadyFound(s)
        if (s in dictionary) return MatchResult.FoundExtra(s)
        val reverseCounts = words.any { it.planted && it.foundBy == null && it.text == rs } || rs in dictionary
        if (reverseCounts) return MatchResult.Backwards(rs)
        return MatchResult.NotAWord(s)
    }

    /**
     * Royal Twist rule (every cell belongs to a word, no dictionary scoring): a selection only counts when it
     * is exactly one word's own path, walked forward. The same cells walked from the last letter to the first
     * are [MatchResult.Backwards] and never score; anything else is [MatchResult.NotAWord].
     */
    private fun evaluateOnPlantedPaths(selected: List<Int>, cells: List<Cell>, words: List<PlacedWord>): MatchResult {
        for (w in words) {
            if (!w.planted || w.cells != selected) continue
            return if (w.foundBy == null) MatchResult.Found(w) else MatchResult.AlreadyFound(w.text)
        }
        val back = selected.asReversed()
        for (w in words) {
            if (w.planted && w.cells == back) return MatchResult.Backwards(w.text)
        }
        return MatchResult.NotAWord(String(CharArray(selected.size) { cells[selected[it]].char }))
    }

    /**
     * Claims whatever [path] spells (a hidden word or any unclaimed dictionary word). Returns the new
     * state and the claimed word, or null if the path is not a valid new word.
     */
    fun claimPath(
        state: GameState, dictionary: Set<String>, playerId: String, path: List<Int>, allowFinished: Boolean = false
    ): Pair<GameState, PlacedWord>? {
        if (!accepts(state, allowFinished)) return null
        if (state.players.none { it.id == playerId }) return null
        val strict = state.style == GameStyle.QUAD
        when (val r = evaluate(path, state.cells, state.words, state.cols, dictionary, strict)) {
            is MatchResult.Found -> return applyClaim(state, r.word.id, playerId, path, allowFinished)
            is MatchResult.FoundExtra -> {
                val word = PlacedWord(
                    id = "w_${state.words.size}", text = r.text, length = r.text.length,
                    cells = path, foundBy = playerId, foundCells = path, planted = false
                )
                val points = ScoringEngine.scoreForLength(word.length)
                val players = state.players.map {
                    if (it.id == playerId) it.copy(score = it.score + points, wordsFound = it.wordsFound + 1) else it
                }
                return state.copy(words = state.words + word, players = players) to word
            }
            else -> return null
        }
    }

    /**
     * Applies a claim: marks the word as found by [playerId] on [path] (the word's own cells if
     * null), awards points, and finishes the game when every word has been found (a Royal Twist round
     * moves on to its next board instead, until the last one is cleared). A supplied path must be a
     * touching path that spells the word forward (in Royal Twist: the word's own path). Returns null if
     * the claim is invalid.
     */
    fun claim(
        state: GameState, wordId: String, playerId: String, path: List<Int>? = null, allowFinished: Boolean = false
    ): GameState? = applyClaim(state, wordId, playerId, path, allowFinished)?.first

    /**
     * [claim] plus the claimed word as it was marked. The word is returned separately because clearing a
     * Royal Twist board swaps the next board into the state, so it can no longer be looked up there.
     */
    fun claimWord(
        state: GameState, wordId: String, playerId: String, path: List<Int>? = null, allowFinished: Boolean = false
    ): Pair<GameState, PlacedWord>? = applyClaim(state, wordId, playerId, path, allowFinished)

    private fun applyClaim(
        state: GameState, wordId: String, playerId: String, path: List<Int>?, allowFinished: Boolean
    ): Pair<GameState, PlacedWord>? {
        if (!accepts(state, allowFinished)) return null
        val word = state.wordById(wordId) ?: return null
        if (word.foundBy != null) return null
        if (state.players.none { it.id == playerId }) return null

        if (path != null) {
            if (path.size != word.length || path.toSet().size != path.size) return null
            if (path.any { it !in state.cells.indices }) return null
            for (i in 1 until path.size) if (!areAdjacent(path[i - 1], path[i], state.cols)) return null
            for (i in path.indices) if (state.cells[path[i]].char != word.text[i]) return null
            if (state.style == GameStyle.QUAD && path != word.cells) return null   // forward along its own path only
        }

        val words = state.words.toMutableList()
        val claimed = word.copy(foundBy = playerId, foundCells = path ?: word.cells)
        words[word.numericId] = claimed

        val points = ScoringEngine.scoreForLength(word.length)
        val players = state.players.map {
            if (it.id == playerId) it.copy(score = it.score + points, wordsFound = it.wordsFound + 1) else it
        }
        val allFound = words.all { !it.planted || it.foundBy != null }
        val base = state.copy(words = words, players = players)
        val next = when {
            !allFound -> base
            state.style == GameStyle.QUAD && !base.isLastBoard -> advanceBoard(base)
            else -> base.copy(phase = GamePhase.FINISHED)
        }
        return next to claimed
    }

    /** Royal Twist: stores the cleared board (with its progress) and puts the next one on screen. */
    private fun advanceBoard(s: GameState): GameState {
        val boards = s.boards.toMutableList()
        boards[s.boardIndex] = BoardData(s.cells, s.words)
        val next = boards[s.boardIndex + 1]
        return s.copy(boards = boards, boardIndex = s.boardIndex + 1, cells = next.cells, words = next.words)
    }

    /**
     * Claims are accepted while PLAYING. A client that already ended its round locally (host
     * disconnected, early GAME_OVER) may still apply the host's own patch with [allowFinished].
     */
    private fun accepts(state: GameState, allowFinished: Boolean) =
        state.phase == GamePhase.PLAYING || (allowFinished && state.phase == GamePhase.FINISHED)
}
