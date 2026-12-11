package com.battleroyale.wordgrid.engine

enum class GameMode { TIMED, ENDLESS }

/**
 * Which rule set a game uses (chosen on the start screen, next to the normal Word Royale):
 * - ROYALE: the original single big board with filler letters.
 * - QUAD ("Royal Twist"): a round of four sequential 5x5 boards with no filler letters at all;
 *   every cell belongs to one of that board's five words. See [com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator].
 */
enum class GameStyle { ROYALE, QUAD }

object PlayerPalette {
    /** ARGB colors for player slots 0..5. */
    val colors: List<Long> = listOf(
        0xFF4FC3F7L, 0xFFFF7043L, 0xFF9CCC65L, 0xFFFFCA28L, 0xFFBA68C8L, 0xFF4DB6ACL
    )
    const val MAX_PLAYERS = 6
}

enum class GamePhase { SETUP, PLAYING, FINISHED }

/** One grid cell. The board is a solid rectangle: every cell always holds a letter A..Z. */
data class Cell(
    val index: Int,
    val x: Int,
    val y: Int,
    val char: Char
)

data class PlacedWord(
    val id: String,
    val text: String,
    val length: Int,
    val cells: List<Int>,
    val foundBy: String? = null,
    /** The path the claimer actually traced (equals [cells] unless another touching path spelled it). */
    val foundCells: List<Int>? = null,
    /**
     * true = one of the words hidden in the board by the generator; false = an ordinary dictionary
     * word that a player discovered. Extra words are appended to GameState.words when found.
     */
    val planted: Boolean = true
) {
    /** Ids are "w_0", "w_1", ... and always equal the word's position in GameState.words. */
    val numericId: Int get() = id.substring(2).toInt()
}

/** One generated board: its cells and its words (ids "w_0", "w_1", ... in order). A Quad round holds four of these. */
data class BoardData(
    val cells: List<Cell>,
    val words: List<PlacedWord>
)

data class Player(
    val id: String,
    val name: String,
    val colorHex: Long,
    val score: Int = 0,
    val wordsFound: Int = 0
)

data class GameConfig(
    val rows: Int,
    val cols: Int,
    val mode: GameMode,
    val durationSec: Int,
    val style: GameStyle = GameStyle.ROYALE
)

data class GameState(
    val rows: Int = 0,
    val cols: Int = 0,
    val cells: List<Cell> = emptyList(),
    val words: List<PlacedWord> = emptyList(),
    val players: List<Player> = emptyList(),
    val mode: GameMode = GameMode.ENDLESS,
    val durationSec: Int = 0,
    val remainingSec: Int = 0,
    val phase: GamePhase = GamePhase.SETUP,
    val seed: Long = 0L,
    /** QUAD only: which of the round's boards is on screen ([cells] / [words] always hold that board). */
    val style: GameStyle = GameStyle.ROYALE,
    val boardIndex: Int = 0,
    /** QUAD only: every board of the round. Entries before [boardIndex] keep their final progress; the current one is [cells] / [words]. */
    val boards: List<BoardData> = emptyList()
) {
    fun wordById(id: String): PlacedWord? {
        if (!id.startsWith("w_")) return null
        val i = id.substring(2).toIntOrNull() ?: return null
        return words.getOrNull(i)
    }

    /** Hidden (generator-placed) words nobody has found yet. */
    val remainingWordCount: Int get() = words.count { it.planted && it.foundBy == null }

    val plantedCount: Int get() = words.count { it.planted }

    /** Boards in this round: 4 for QUAD, 1 for ROYALE. */
    val boardCount: Int get() = if (style == GameStyle.QUAD && boards.isNotEmpty()) boards.size else 1

    val isLastBoard: Boolean get() = boardIndex >= boardCount - 1

    /** Every word of the whole round with its progress (the on-screen board's words for ROYALE). */
    val allWords: List<PlacedWord>
        get() = if (style == GameStyle.QUAD && boards.isNotEmpty()) {
            boards.flatMapIndexed { i, b -> if (i == boardIndex) words else b.words }
        } else words

    /** Boards whose planted words have all been found (QUAD). */
    val boardsCleared: Int
        get() = if (style == GameStyle.QUAD && boards.isNotEmpty()) {
            boards.indices.count { i ->
                (if (i == boardIndex) words else boards[i].words).all { !it.planted || it.foundBy != null }
            }
        } else 0
}

/**
 * One JSON line on the TCP socket. Only the fields relevant to a given [type] are filled.
 *
 * HELLO        client -> host   : name
 * WELCOME      host   -> client : playerId, players
 * LOBBY        host   -> all    : players
 * START        host   -> all    : seed, rows, cols, mode, durationSec, remainingSec, players, boardHash (optional), style (optional)
 * CLAIM_WORD   client -> host   : path (the traced cells; the host re-checks it and reads the word from the board)
 * STATE_PATCH  host   -> all    : wordId, playerId, path, players (authoritative scores), remainingSec, seq (optional)
 * TICK         host   -> all    : remainingSec
 * GAME_OVER    host   -> all    : players (always sent after the last STATE_PATCH)
 * CLAIM_REJECTED host -> client : message, path (the rejected cells), playerId (who got there first, optional)
 * ERROR        host   -> client : message
 */
data class NetworkPacket(
    val type: String,
    val playerId: String? = null,
    val wordId: String? = null,
    /** CLAIM_WORD / STATE_PATCH: the traced cell indices, in order. */
    val path: List<Int>? = null,
    val name: String? = null,
    val seed: Long? = null,
    val rows: Int? = null,
    val cols: Int? = null,
    val mode: String? = null,
    val durationSec: Int? = null,
    val remainingSec: Int? = null,
    val players: List<Player>? = null,
    val message: String? = null,
    /** START: CRC32 of the host's generated board ([com.battleroyale.wordgrid.engine.GridGenerator.boardHash]); absent from older hosts. */
    val boardHash: Long? = null,
    /** STATE_PATCH: increasing per round (1, 2, 3...); clients ignore a patch that is not newer than the last one applied. */
    val seq: Int? = null,
    /** START: "QUAD" for a Royal Twist round; absent means the normal Word Royale. */
    val style: String? = null
) {
    companion object {
        const val HELLO = "HELLO"
        const val WELCOME = "WELCOME"
        const val LOBBY = "LOBBY"
        const val START = "START"
        const val CLAIM_WORD = "CLAIM_WORD"
        const val STATE_PATCH = "STATE_PATCH"
        const val TICK = "TICK"
        const val GAME_OVER = "GAME_OVER"
        const val CLAIM_REJECTED = "CLAIM_REJECTED"
        const val ERROR = "ERROR"
    }
}
