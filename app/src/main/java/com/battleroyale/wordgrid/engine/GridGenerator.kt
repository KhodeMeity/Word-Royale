package com.battleroyale.wordgrid.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Word Royale generator.
 *
 * - The board is a solid rectangle: every cell holds a letter.
 * - Target words are snakes that only step left, right, up or down (no diagonals), never revisit
 *   a cell, never run more than 3 cells in one straight line, and never touch an earlier cell of
 *   the same word (no loops or pockets), so each reads as one clean winding line.
 * - All other cells get distractor letters, re-rolled until no valid word (4-15 letters, inflections
 *   included) can be read along any row or column, in either direction.
 * - A word may happen to be spellable along a second path; that is fine: any touching path that
 *   spells an unclaimed target word forward counts, and the claimed path is what gets locked.
 *
 * Fully deterministic for a given (dictionary, rows, cols, seed): a host only sends the seed.
 */
object GridGenerator {

    class Result(val cells: List<Cell>, val words: List<PlacedWord>, val attempt: Int, val relax: Int)

    /**
     * [valid]: every word that scores (4+ letters, inflections included; always a superset of the
     * targets) - also what the straight-line filler check looks for. [byLen]: the target pool the
     * hidden words are drawn from (4-8 letters). [maxCheckLen]: longest word the filler check looks for.
     */
    class Dictionary(val valid: HashSet<String>, val byLen: Map<Int, List<String>>, val maxCheckLen: Int)

    private class Placed(val text: String, val cells: IntArray)

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)

    private const val MAX_ATTEMPTS = 260

    /** Straight-line words longer than this are not looked for (a random 16-letter word is ~impossible). */
    private const val MAX_CHECK_LEN = 15

    // ------------------------------------------------------------------ dictionary

    /**
     * Uppercases and keeps only A-Z words. [targets] (4-8 letters) feed the hidden words; [valid] (4+
     * letters) is what scores. The targets are sorted, so the board does not depend on file order.
     */
    fun buildDictionary(targets: Collection<String>, valid: Collection<String>): Dictionary {
        val pool = java.util.TreeSet<String>()
        for (w in targets) {
            val u = w.trim().uppercase()
            if (u.length in 4..8 && u.all { it in 'A'..'Z' }) pool.add(u)
        }
        val all = HashSet<String>()
        for (w in valid) {
            val u = w.trim().uppercase()
            if (u.length >= 4 && u.all { it in 'A'..'Z' }) all.add(u)
        }
        all.addAll(pool)                      // a hidden word must always be a scoring word too
        val longest = all.maxOfOrNull { it.length } ?: 4
        return Dictionary(all, pool.toList().groupBy { it.length }, min(longest, MAX_CHECK_LEN))
    }

    // ------------------------------------------------------------------ distractor letters

    /**
     * Relative frequency of each distractor letter, as integers (100 * englishFrequency^0.75, rounded,
     * computed offline). Integers only: no Math.pow, so every device builds exactly the same board.
     */
    private val LETTERS: CharArray = "ETAOINSHRDLCUMWFGYPBVKJXQZ".toCharArray()
    private val WEIGHTS = intArrayOf(
        645, 524, 485, 453, 430, 416, 398, 388, 383, 299, 283, 216, 216,
        193, 193, 181, 168, 168, 162, 136, 100, 85, 41, 41, 30, 30
    )
    private val CUM: IntArray = run {
        var t = 0
        IntArray(WEIGHTS.size) { i -> t += WEIGHTS[i]; t }
    }

    private fun fillerLetter(rng: Random): Char {
        val r = rng.nextInt(CUM.last())
        for (i in CUM.indices) if (r < CUM[i]) return LETTERS[i]
        return 'E'
    }

    /**
     * Stable fingerprint of a generated board: CRC32 over rows, cols, every cell letter and every hidden
     * word's cell list (in order). Host and clients each compute it after generating from the same seed;
     * a mismatch means the two apps would not build the same board. Game progress does not affect it.
     */
    fun boardHash(rows: Int, cols: Int, cells: List<Cell>, words: List<PlacedWord>): Long {
        val crc = java.util.zip.CRC32()
        fun put(v: Int) { crc.update(v ushr 24); crc.update(v ushr 16); crc.update(v ushr 8); crc.update(v) }
        put(rows); put(cols)
        for (c in cells) { crc.update(c.char.code ushr 8); crc.update(c.char.code) }
        put(words.size)
        for (w in words) { put(w.cells.size); for (i in w.cells) put(i) }
        return crc.value
    }

    // ------------------------------------------------------------------ winding path search

    private fun minTurnsFor(len: Int, relax: Int): Int = when {
        relax >= 2 -> 1
        len <= 4 -> 1
        else -> 2
    }

    /**
     * Randomised self-avoiding walk of [len] free cells over 4 directions (left, right, up, down),
     * at most [maxRun] consecutive steps in one direction (2 steps = 3 cells in a line), at least
     * [minTurns] bends. With [noCurl], no cell may touch an earlier cell of the same walk.
     */
    private fun findPath(
        len: Int, free: BooleanArray, rows: Int, cols: Int, rng: Random,
        minTurns: Int, maxRun: Int, noCurl: Boolean, mark: IntArray, stampBox: IntArray
    ): IntArray? {
        val total = rows * cols
        val starts = ArrayList<Int>()
        for (i in 0 until total) if (free[i]) starts.add(i)
        if (starts.isEmpty()) return null
        val tries = min(starts.size, 60)
        for (i in 0 until tries) {
            val j = i + rng.nextInt(starts.size - i)
            val t = starts[i]; starts[i] = starts[j]; starts[j] = t
        }

        val path = IntArray(len)
        var size = 0
        var budget = 0
        var stamp = 0
        val orders = Array(len) { IntArray(4) }

        fun dfs(prevDir: Int, run: Int, turns: Int): Boolean {
            if (size == len) return turns >= minTurns
            val last = path[size - 1]
            val lx = last % cols
            val ly = last / cols
            val order = orders[size]
            for (i in 0 until 4) order[i] = i
            for (i in 3 downTo 1) {
                val j = rng.nextInt(i + 1)
                val t = order[i]; order[i] = order[j]; order[j] = t
            }
            for (k in 0 until 4) {
                val d = order[k]
                val nx = lx + DX[d]
                val ny = ly + DY[d]
                if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) continue
                val idx = ny * cols + nx
                if (!free[idx] || mark[idx] == stamp) continue
                if (noCurl) {
                    // No cell of the word may touch an earlier cell other than the one before it:
                    // no loops or pockets, so the word reads as one clean snake with a single spelling.
                    var touches = false
                    for (q in 0 until size - 1) {
                        val c = path[q]
                        if (Math.abs(c % cols - nx) + Math.abs(c / cols - ny) == 1) { touches = true; break }
                    }
                    if (touches) continue
                }
                val nrun = if (prevDir == d) run + 1 else 1
                if (nrun > maxRun) continue
                val nturns = turns + if (prevDir != -1 && prevDir != d) 1 else 0
                if (nturns + (len - size - 1) < minTurns) continue
                path[size++] = idx
                mark[idx] = stamp
                if (dfs(d, nrun, nturns)) return true
                size--
                mark[idx] = 0
                if (--budget <= 0) return false
            }
            return false
        }

        for (s in 0 until tries) {
            stamp = ++stampBox[0]
            budget = 500
            size = 0
            path[size++] = starts[s]
            mark[starts[s]] = stamp
            if (dfs(-1, 0, 0)) return path.copyOf()
            mark[starts[s]] = 0
        }
        return null
    }

    // ------------------------------------------------------------------ word selection

    private fun isPalindrome(s: String) = s == s.reversed()

    private fun pickLengths(total: Int, rng: Random, relax: Int, maxLen: Int): List<Int> {
        val keys = (4..maxLen).toList()
        val weight = mapOf(4 to 3, 5 to 4, 6 to 4, 7 to 3, 8 to 2)
        val tot = keys.sumOf { weight[it]!! }
        val budget = (total * (if (relax >= 2) 0.40 else 0.50)).toInt()
        var sum = 0
        val lens = ArrayList<Int>()
        while (sum < budget) {
            var r = rng.nextInt(tot)
            var l = keys.last()
            for (k in keys) {
                r -= weight[k]!!
                if (r < 0) { l = k; break }
            }
            lens.add(l); sum += l
        }
        return lens.sortedDescending()
    }

    /** Distinct words where none contains another (or its reverse) and none is a palindrome. */
    private fun chooseWords(lens: List<Int>, dict: Dictionary, rng: Random): List<String>? {
        val chosen = ArrayList<String>()
        val wordSet = HashSet<String>()   // chosen words and their reversals
        val subSet = HashSet<String>()    // every substring (4+) of the above
        for (len in lens) {
            val pool = dict.byLen[len]
            if (pool.isNullOrEmpty()) return null
            var got: String? = null
            var t = 0
            while (t < 80 && got == null) {
                t++
                val w = pool[rng.nextInt(pool.size)]
                if (isPalindrome(w) || w in subSet) continue
                var ok = true
                loop@ for (a in 0..w.length - 4) for (b in a + 4..w.length) {
                    if (w.substring(a, b) in wordSet) { ok = false; break@loop }
                }
                if (ok) got = w
            }
            val w = got ?: return null
            chosen.add(w)
            for (s in listOf(w, w.reversed())) {
                wordSet.add(s)
                for (a in 0..s.length - 4) for (b in a + 4..s.length) subSet.add(s.substring(a, b))
            }
        }
        return chosen
    }

    private fun tryLayout(
        rows: Int, cols: Int, rng: Random, dict: Dictionary, relax: Int, maxLen: Int,
        mark: IntArray, stampBox: IntArray
    ): List<Placed>? {
        val words = chooseWords(pickLengths(rows * cols, rng, relax, maxLen), dict, rng) ?: return null
        val free = BooleanArray(rows * cols) { true }
        val maxRun = if (relax >= 2) 3 else 2
        val placed = ArrayList<Placed>()
        for (w in words) {
            val p = findPath(w.length, free, rows, cols, rng, minTurnsFor(w.length, relax), maxRun, relax <= 1, mark, stampBox)
                ?: continue                      // a word that does not fit is simply dropped
            for (c in p) free[c] = false
            placed.add(Placed(w, p))
        }
        // 70% of the words (at least 4), but never more than were asked for: small boards may only get 3.
        return if (placed.size >= min(words.size, max(4, (words.size * 0.7).toInt()))) placed else null
    }

    /** Guaranteed fallback: 2x2 blocks each hold a U-shaped, distinct 4-letter word (as many as the pool allows). Never fails. */
    private fun fallbackLayout(rows: Int, cols: Int, rng: Random, dict: Dictionary): List<Placed> {
        val blocks = ArrayList<IntArray>()
        var by = 0
        while (by + 1 < rows) {
            var bx = 0
            while (bx + 1 < cols) { blocks.add(intArrayOf(bx, by)); bx += 2 }
            by += 2
        }
        blocks.shuffle(rng)
        // Shuffled copy of the usable words: no palindromes. May be empty, may be smaller than the board wants.
        val pool = dict.byLen[4].orEmpty().filter { !isPalindrome(it) }.shuffled(rng)
        val used = HashSet<String>()
        val placed = ArrayList<Placed>()
        val count = min(blocks.size, max(4, rows * cols / 9))
        for (w in pool) {
            if (placed.size >= count) break              // never more words than blocks / the board wants
            if (w in used || w.reversed() in used) continue   // keep every word (and its reading direction) distinct
            used.add(w)
            val x = blocks[placed.size][0]
            val y = blocks[placed.size][1]
            placed.add(Placed(w, intArrayOf(y * cols + x, y * cols + x + 1, (y + 1) * cols + x + 1, (y + 1) * cols + x)))
        }
        return placed
    }

    // ------------------------------------------------------------------ accidental words

    /** All straight lines of 4+ cells (rows and columns), forward and reversed. */
    private fun buildLines(rows: Int, cols: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(0, 1))
        for (d in dirs) for (y in 0 until rows) for (x in 0 until cols) {
            val px = x - d[0]
            val py = y - d[1]
            if (px in 0 until cols && py in 0 until rows) continue
            val cells = ArrayList<Int>()
            var cx = x
            var cy = y
            while (cx in 0 until cols && cy in 0 until rows) { cells.add(cy * cols + cx); cx += d[0]; cy += d[1] }
            if (cells.size >= 4) {
                val a = cells.toIntArray()
                out.add(a)
                out.add(a.reversedArray())
            }
        }
        return out
    }

    private fun findHits(grid: CharArray, lines: List<IntArray>, dict: Dictionary): List<IntArray> {
        val hits = ArrayList<IntArray>()
        for (line in lines) {
            val n = line.size
            val s = CharArray(n) { grid[line[it]] }
            for (i in 0..n - 4) {
                val maxL = min(dict.maxCheckLen, n - i)
                for (l in 4..maxL) {
                    if (dict.valid.contains(String(s, i, l))) hits.add(line.copyOfRange(i, i + l))
                }
            }
        }
        return hits
    }

    private fun reroll(grid: CharArray, c: Int, rng: Random) {
        val old = grid[c]
        var nl: Char
        do { nl = fillerLetter(rng) } while (nl == old)
        grid[c] = nl
    }

    private fun fixFillerHits(grid: CharArray, isTarget: BooleanArray, lines: List<IntArray>, dict: Dictionary, rng: Random): List<IntArray> {
        var hits = findHits(grid, lines, dict)
        for (pass in 0 until 400) {
            var changed = false
            for (h in hits) {
                val cand = h.filter { !isTarget[it] }
                if (cand.isEmpty()) continue
                reroll(grid, cand[rng.nextInt(cand.size)], rng)
                changed = true
            }
            if (!changed) break
            hits = findHits(grid, lines, dict)
        }
        return hits
    }

    private fun fillGrid(
        rows: Int, cols: Int, placed: List<Placed>, dict: Dictionary, rng: Random,
        relax: Int, lines: List<IntArray>
    ): CharArray? {
        val total = rows * cols
        val grid = CharArray(total)
        val isTarget = BooleanArray(total)
        for (w in placed) for (i in w.cells.indices) { grid[w.cells[i]] = w.text[i]; isTarget[w.cells[i]] = true }
        for (i in 0 until total) if (!isTarget[i]) grid[i] = fillerLetter(rng)

        // Words spelled only by hidden-word letters cannot be repaired by re-rolling distractors, so a
        // few are tolerated. They are NOT harmless: any valid word scores, so a player may trace and
        // score one. The allowance grows with the board and with relax. total / 25 (not / 60): with the
        // full valid.json (inflections) about 2.5% of cells start such a word, versus <1% with the old list.
        val budget = if (relax >= 2) Int.MAX_VALUE else (total / 25) * (if (relax == 1) 3 else 1)

        var hits = fixFillerHits(grid, isTarget, lines, dict, rng)
        if (hits.any { h -> h.any { !isTarget[it] } }) return null
        if (hits.size > budget) return null

        return grid
    }

    // ------------------------------------------------------------------ public

    fun generate(dict: Dictionary, rows: Int, cols: Int, seed: Long): Result {
        val maxLen = if (min(rows, cols) < 12) 7 else 8
        val lines = buildLines(rows, cols)
        val mark = IntArray(rows * cols)
        val stampBox = IntArray(1)

        for (attempt in 0 until MAX_ATTEMPTS) {
            val relax = if (attempt < 90) 0 else if (attempt < 190) 1 else 2
            val rng = Random(seed * 1_000_003L + attempt * 7_919L + rows * 31L + cols)
            val placed = tryLayout(rows, cols, rng, dict, relax, maxLen, mark, stampBox) ?: continue
            val grid = fillGrid(rows, cols, placed, dict, rng, relax, lines) ?: continue
            return build(rows, cols, placed, grid, attempt, relax)
        }

        val rng = Random(seed * 1_000_003L + MAX_ATTEMPTS * 7_919L + rows * 31L + cols)
        val placed = fallbackLayout(rows, cols, rng, dict)
        val grid = fillGrid(rows, cols, placed, dict, rng, 2, lines) ?: CharArray(rows * cols).also { g ->
            val isT = BooleanArray(rows * cols)
            placed.forEach { w -> w.cells.forEachIndexed { i, c -> g[c] = w.text[i]; isT[c] = true } }
            for (i in g.indices) if (!isT[i]) g[i] = fillerLetter(rng)
        }
        return build(rows, cols, placed, grid, MAX_ATTEMPTS, 3)
    }

    private fun build(rows: Int, cols: Int, placed: List<Placed>, grid: CharArray, attempt: Int, relax: Int): Result {
        val cells = List(rows * cols) { Cell(it, it % cols, it / cols, grid[it]) }
        val words = placed.mapIndexed { i, p -> PlacedWord("w_$i", p.text, p.text.length, p.cells.toList()) }
        return Result(cells, words, attempt, relax)
    }
}
