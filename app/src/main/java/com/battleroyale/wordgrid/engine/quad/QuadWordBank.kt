package com.battleroyale.wordgrid.engine.quad

import java.util.TreeSet

/**
 * The small, basic dictionary behind Royal Twist (Quad 5x5): common everyday English words of 4, 5 or 6
 * letters, at most [MAX_WORDS] in total. It is the ONLY word source of that mode: the five words of every
 * board are drawn from it and nothing else scores.
 *
 * The words live in `app/src/main/assets/quad_words.json` (`words4`, `words5`, `words6`), which is easy to
 * read, edit or replace. [of] checks whatever was loaded and throws [IllegalArgumentException] with a
 * readable message if the lists break a rule, so a bad edit is caught on the first game, not as odd boards.
 *
 * Words are stored upper-case, sorted and de-duplicated, so a board only depends on the seed and on the SET
 * of words, never on their order in the file. Host and clients must ship the same file (the START packet
 * carries a board hash that catches a mismatch).
 */
class QuadWordBank private constructor(private val byLength: Map<Int, List<String>>) {

    /** The words of exactly [length] letters (sorted, upper-case), or an empty list for any other length. */
    fun words(length: Int): List<String> = byLength[length].orEmpty()

    /** Every word in the bank. */
    val size: Int get() = byLength.values.sumOf { it.size }

    companion object {
        const val MAX_WORDS = 1000
        const val MIN_LENGTH = 4
        const val MAX_LENGTH = 6

        /** Each length needs a real pool: a round uses up to 20 words of one length and never repeats one. */
        const val MIN_PER_LENGTH = 30

        /**
         * Builds a bank from the three lists. Words are trimmed and upper-cased; blank entries and
         * duplicates are ignored. Throws [IllegalArgumentException] if a word has the wrong length for its
         * list or contains anything but A-Z, if a list is shorter than [MIN_PER_LENGTH], or if the bank
         * holds more than [MAX_WORDS] words.
         */
        fun of(words4: Collection<String>, words5: Collection<String>, words6: Collection<String>): QuadWordBank {
            val lists = mapOf(4 to words4, 5 to words5, 6 to words6)
            val byLength = HashMap<Int, List<String>>()
            for ((length, raw) in lists) {
                val set = TreeSet<String>()
                for (entry in raw) {
                    val w = entry.trim().uppercase()
                    if (w.isEmpty()) continue
                    require(w.all { it in 'A'..'Z' }) { "quad_words.json: \"$entry\" must use the letters A-Z only" }
                    require(w.length == length) { "quad_words.json: \"$entry\" is in words$length but has ${w.length} letters" }
                    set.add(w)
                }
                require(set.size >= MIN_PER_LENGTH) {
                    "quad_words.json: words$length needs at least $MIN_PER_LENGTH different words (has ${set.size})"
                }
                byLength[length] = set.toList()
            }
            val total = byLength.values.sumOf { it.size }
            require(total <= MAX_WORDS) { "quad_words.json: at most $MAX_WORDS words allowed (has $total)" }
            return QuadWordBank(byLength)
        }
    }
}
