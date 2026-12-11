package com.battleroyale.wordgrid.engine

object ScoringEngine {

    fun scoreForLength(length: Int): Int = when {
        length < 4 -> 0
        length == 4 -> 40
        length == 5 -> 60
        length == 6 -> 90
        length == 7 -> 130
        else -> 130 + (length - 7) * 50
    }

    /** Descending by score, then by words found, then by id (stable and deterministic). */
    fun ranking(players: List<Player>): List<Player> =
        players.sortedWith(
            compareByDescending<Player> { it.score }
                .thenByDescending { it.wordsFound }
                .thenBy { it.id }
        )
}
