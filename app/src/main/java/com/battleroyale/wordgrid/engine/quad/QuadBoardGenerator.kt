package com.battleroyale.wordgrid.engine.quad

import com.battleroyale.wordgrid.engine.BoardData
import com.battleroyale.wordgrid.engine.Cell
import com.battleroyale.wordgrid.engine.GridGenerator
import com.battleroyale.wordgrid.engine.PlacedWord
import kotlin.math.abs
import kotlin.random.Random

/**
 * Royal Twist (Quad 5x5) generator.
 *
 * A round is [BOARDS_PER_ROUND] sequential 5x5 boards. On every board:
 * - there are NO filler letters: all 25 cells belong to one of [WORDS_PER_BOARD] words;
 * - the word lengths are 4, 5 or 6 and add up to 25 (see [LENGTH_PATTERNS]);
 * - the grid is cut into five non-overlapping orthogonal paths (left, right, up, down; never diagonal),
 *   each one a winding snake: at most 3 cells in a straight line and a minimum number of bends;
 * - a word can only be traced along its own path: the generator rejects a board in which a word could be
 *   spelled along any other path, so every word has exactly one reading and the forward-only rule
 *   (see [com.battleroyale.wordgrid.engine.WordValidator]) never feels unfair.
 *
 * The words come from a [QuadWordBank] and never repeat within a round. Fully deterministic for a given
 * (bank, seed): a host only sends the seed. Only integer maths and kotlin.random.Random are used.
 */
object QuadBoardGenerator {

    const val SIDE = 5
    const val CELLS = SIDE * SIDE
    const val WORDS_PER_BOARD = 5
    const val BOARDS_PER_ROUND = 4

    /**
     * Every way five words of 4, 5 or 6 letters can fill 25 cells: the number of 4-letter words always
     * equals the number of 6-letter words, giving exactly these three multisets.
     */
    val LENGTH_PATTERNS: List<List<Int>> = listOf(
        listOf(5, 5, 5, 5, 5),
        listOf(4, 5, 5, 5, 6),
        listOf(4, 4, 5, 6, 6)
    )

    /** Out of 10: how often each pattern is dealt (the 4+5+5+5+6 mix is the most common). */
    private const val PATTERN_0_SHARE = 2
    private const val PATTERN_1_SHARE = 5

    private const val MAX_ATTEMPTS = 400
    private const val STRICT_ATTEMPTS = 120     // attempts 0 until 120: snaking rules in full
    private const val RELAXED_ATTEMPTS = 260    // attempts 120 until 260: paths may curl back; 260+: any shape
    private const val SEARCH_BUDGET = 20_000

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)

    // ------------------------------------------------------------------ public

    /** The four boards of one round for [seed]. No word appears twice in the round. */
    fun generateRound(bank: QuadWordBank, seed: Long): List<BoardData> {
        val used = HashSet<String>()
        val boards = ArrayList<BoardData>(BOARDS_PER_ROUND)
        for (i in 0 until BOARDS_PER_ROUND) {
            val board = generateBoard(bank, seed, i, used)
            for (w in board.words) used.add(w.text)
            boards.add(board)
        }
        return boards
    }

    /** One board. [used] = words already taken by earlier boards of the round (avoided where possible). */
    fun generateBoard(bank: QuadWordBank, seed: Long, boardIndex: Int, used: Set<String> = emptySet()): BoardData {
        for (attempt in 0 until MAX_ATTEMPTS) {
            val rng = Random(mixSeed(seed, boardIndex, attempt))
            val level = when {
                attempt < STRICT_ATTEMPTS -> 0
                attempt < RELAXED_ATTEMPTS -> 1
                else -> 2
            }
            val lens = pickPattern(rng).shuffled(rng)
            val shape = partition(lens, rng, level) ?: continue
            val words = pickWords(shape.map { it.size }, bank, rng, used, relaxed = false) ?: continue
            val grid = fillGrid(shape, words)
            if (words.any { traceCount(grid, it) != 1 }) continue
            return build(shape, words, grid)
        }
        // Never fails: one snake through the whole grid, cut into five pieces; any five distinct words.
        val rng = Random(mixSeed(seed, boardIndex, MAX_ATTEMPTS))
        val lens = pickPattern(rng).shuffled(rng)
        val shape = serpentine(lens, rng)
        val words = pickWords(shape.map { it.size }, bank, rng, used, relaxed = true)
            ?: throw IllegalStateException("Quad word bank cannot supply words of lengths $lens")
        return build(shape, words, fillGrid(shape, words))
    }

    /**
     * Stable fingerprint of a whole round (CRC32 over every board's [GridGenerator.boardHash]). Host and
     * clients compute it after generating from the same seed; a mismatch means different apps / word lists.
     */
    fun roundHash(boards: List<BoardData>): Long {
        val crc = java.util.zip.CRC32()
        fun put(v: Int) { crc.update(v ushr 24); crc.update(v ushr 16); crc.update(v ushr 8); crc.update(v) }
        put(boards.size)
        for (b in boards) {
            val h = GridGenerator.boardHash(SIDE, SIDE, b.cells, b.words)
            put((h ushr 32).toInt())
            put(h.toInt())
        }
        return crc.value
    }

    // ------------------------------------------------------------------ shape: cut the grid into snakes

    private fun mixSeed(seed: Long, boardIndex: Int, attempt: Int): Long =
        seed * 1_000_003L + boardIndex * 7_919L + attempt * 104_729L + 17L

    private fun pickPattern(rng: Random): List<Int> {
        val r = rng.nextInt(10)
        return when {
            r < PATTERN_0_SHARE -> LENGTH_PATTERNS[0]
            r < PATTERN_0_SHARE + PATTERN_1_SHARE -> LENGTH_PATTERNS[1]
            else -> LENGTH_PATTERNS[2]
        }
    }

    /**
     * Splits the 5x5 grid into one path per entry of [lens] (same order). Each path is a self-avoiding walk;
     * the next path always starts at the first (reading order) cell that is still free, and the search
     * backtracks. [level] 0 = full snaking rules (no cell touches an earlier cell of its own path except the
     * one before it, at most 3 cells in a line, 2 bends for words of 5+ letters, 1 for 4 letters);
     * 1 = may curl, 1 bend; 2 = at most 5 in a line, no bend required. Null when the search budget runs out.
     */
    internal fun partition(lens: List<Int>, rng: Random, level: Int): List<IntArray>? =
        Partitioner(lens, rng, level).run()

    private class Partitioner(private val lens: List<Int>, private val rng: Random, private val level: Int) {
        private val owner = IntArray(CELLS) { -1 }          // path number covering the cell, or -1 = free
        private val result = arrayOfNulls<IntArray>(lens.size)
        private var budget = SEARCH_BUDGET
        private val maxRun = if (level >= 2) 4 else 2        // steps in one direction (2 steps = 3 cells in a line)
        private val noCurl = level == 0

        fun run(): List<IntArray>? = if (place(0, lens)) result.map { it!! } else null

        private fun minTurns(len: Int): Int = when {
            level >= 2 -> 0
            level == 1 -> 1
            len <= 4 -> 1
            else -> 2
        }

        private fun place(k: Int, remaining: List<Int>): Boolean {
            if (remaining.isEmpty()) return true
            var start = 0
            while (owner[start] != -1) start++
            for (len in remaining.distinct().shuffled(rng)) {
                val rest = remaining.toMutableList().also { it.remove(len) }
                val cur = IntArray(len)
                cur[0] = start
                owner[start] = k
                if (walk(k, len, cur, 1, -1, 0, 0, rest)) return true
                owner[start] = -1
                if (budget < 0) return false
            }
            return false
        }

        private fun walk(
            k: Int, len: Int, cur: IntArray, size: Int, prevDir: Int, run: Int, turns: Int, rest: List<Int>
        ): Boolean {
            if (--budget < 0) return false
            if (size == len) {
                if (turns < minTurns(len)) return false
                if (!freeRegionsFit(rest)) return false
                result[k] = cur.copyOf()
                return place(k + 1, rest)
            }
            val last = cur[size - 1]
            val lx = last % SIDE
            val ly = last / SIDE
            val order = intArrayOf(0, 1, 2, 3)
            for (i in 3 downTo 1) {
                val j = rng.nextInt(i + 1)
                val t = order[i]; order[i] = order[j]; order[j] = t
            }
            for (d in order) {
                val nx = lx + DX[d]
                val ny = ly + DY[d]
                if (nx < 0 || ny < 0 || nx >= SIDE || ny >= SIDE) continue
                val idx = ny * SIDE + nx
                if (owner[idx] != -1) continue
                if (noCurl) {
                    var touches = false
                    for (q in 0 until size - 1) {
                        val c = cur[q]
                        if (abs(c % SIDE - nx) + abs(c / SIDE - ny) == 1) { touches = true; break }
                    }
                    if (touches) continue
                }
                val nrun = if (prevDir == d) run + 1 else 1
                if (nrun > maxRun) continue
                val nturns = turns + if (prevDir != -1 && prevDir != d) 1 else 0
                cur[size] = idx
                owner[idx] = k
                if (walk(k, len, cur, size + 1, d, nrun, nturns, rest)) return true
                owner[idx] = -1
                if (budget < 0) return false
            }
            return false
        }

        /** Every free region must be fillable by some of the paths still to place (sizes are subset sums). */
        private fun freeRegionsFit(rest: List<Int>): Boolean {
            var sums = 1                                   // bit n set = n cells can be filled exactly
            for (r in rest) sums = sums or (sums shl r)
            val seen = BooleanArray(CELLS)
            val stack = IntArray(CELLS)
            for (i in 0 until CELLS) {
                if (owner[i] != -1 || seen[i]) continue
                var sp = 0
                stack[sp++] = i
                seen[i] = true
                var n = 0
                while (sp > 0) {
                    val c = stack[--sp]
                    n++
                    val cx = c % SIDE
                    val cy = c / SIDE
                    for (d in 0 until 4) {
                        val nx = cx + DX[d]
                        val ny = cy + DY[d]
                        if (nx < 0 || ny < 0 || nx >= SIDE || ny >= SIDE) continue
                        val j = ny * SIDE + nx
                        if (owner[j] == -1 && !seen[j]) { seen[j] = true; stack[sp++] = j }
                    }
                }
                if (((sums shr n) and 1) == 0) return false
            }
            return true
        }
    }

    /**
     * Guaranteed layout: one snake through all 25 cells (row by row, alternating direction), randomly
     * transposed / mirrored, cut into consecutive pieces of the given lengths. Every piece is a connected path.
     */
    internal fun serpentine(lens: List<Int>, rng: Random): List<IntArray> {
        val transpose = rng.nextBoolean()
        val flipX = rng.nextBoolean()
        val flipY = rng.nextBoolean()
        val order = IntArray(CELLS)
        var n = 0
        for (r in 0 until SIDE) for (i in 0 until SIDE) {
            var x = if (r % 2 == 0) i else SIDE - 1 - i
            var y = r
            if (transpose) { val t = x; x = y; y = t }
            if (flipX) x = SIDE - 1 - x
            if (flipY) y = SIDE - 1 - y
            order[n++] = y * SIDE + x
        }
        val out = ArrayList<IntArray>(lens.size)
        var at = 0
        for (len in lens) {
            out.add(order.copyOfRange(at, at + len))
            at += len
        }
        return out
    }

    // ------------------------------------------------------------------ words

    private fun isPalindrome(s: String) = s == s.reversed()

    /** Distinct words where none contains another one (or its reverse), so no word hides inside another. */
    private fun compatible(w: String, chosen: List<String>): Boolean {
        val rw = w.reversed()
        for (c in chosen) {
            if (w == c || w.contains(c) || c.contains(w) || w.contains(c.reversed()) || c.contains(rw)) return false
        }
        return true
    }

    /**
     * One word per entry of [lens]. Normal mode skips words used earlier in the round, palindromes and words
     * that contain each other; [relaxed] (last resort) only keeps the five words of a board distinct.
     */
    private fun pickWords(
        lens: List<Int>, bank: QuadWordBank, rng: Random, used: Set<String>, relaxed: Boolean
    ): List<String>? {
        val chosen = ArrayList<String>(lens.size)
        for (len in lens) {
            val pool = bank.words(len)
            if (pool.isEmpty()) return null
            var got: String? = null
            if (relaxed) {
                val free = pool.filter { it !in chosen }
                if (free.isEmpty()) return null
                got = free[rng.nextInt(free.size)]
            } else {
                var tries = 0
                while (tries < 80 && got == null) {
                    tries++
                    val w = pool[rng.nextInt(pool.size)]
                    if (w in used || isPalindrome(w) || !compatible(w, chosen)) continue
                    got = w
                }
            }
            chosen.add(got ?: return null)
        }
        return chosen
    }

    private fun fillGrid(shape: List<IntArray>, words: List<String>): CharArray {
        val grid = CharArray(CELLS)
        for (i in shape.indices) for (j in shape[i].indices) grid[shape[i][j]] = words[i][j]
        return grid
    }

    /** How many different self-avoiding left/right/up/down paths in [grid] spell [word] (stops counting at 2). */
    internal fun traceCount(grid: CharArray, word: String): Int {
        val seen = BooleanArray(CELLS)
        var count = 0
        fun dfs(cell: Int, i: Int) {
            if (count > 1) return
            if (i == word.length - 1) { count++; return }
            val cx = cell % SIDE
            val cy = cell / SIDE
            for (d in 0 until 4) {
                val nx = cx + DX[d]
                val ny = cy + DY[d]
                if (nx < 0 || ny < 0 || nx >= SIDE || ny >= SIDE) continue
                val j = ny * SIDE + nx
                if (!seen[j] && grid[j] == word[i + 1]) {
                    seen[j] = true
                    dfs(j, i + 1)
                    seen[j] = false
                }
            }
        }
        for (s in 0 until CELLS) {
            if (grid[s] != word[0]) continue
            seen[s] = true
            dfs(s, 0)
            seen[s] = false
        }
        return count
    }

    /** Word ids ("w_0".."w_4") follow the reading order of each path's first cell. */
    private fun build(shape: List<IntArray>, words: List<String>, grid: CharArray): BoardData {
        val order = shape.indices.sortedBy { shape[it][0] }
        val placed = order.mapIndexed { id, i ->
            PlacedWord("w_$id", words[i], words[i].length, shape[i].toList())
        }
        val cells = List(CELLS) { Cell(it, it % SIDE, it / SIDE, grid[it]) }
        return BoardData(cells, placed)
    }
}
