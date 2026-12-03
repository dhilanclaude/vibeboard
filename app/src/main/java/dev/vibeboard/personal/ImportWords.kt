// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import dev.vibeboard.engine.personal.PersonalFilter
import java.util.Locale

/**
 * Import words (Your data and privacy): turns what the user hands over (a text, the lines of a file, the names of their contacts) into a list of words to keep.
 * Pure text handling, no Android and no storage: the preview and the store are in the dialog and in [VbPersonal.importWords].
 *
 * A word is a run of letters, with an apostrophe or a hyphen inside it, [MIN_LENGTH] to [MAX_LENGTH] characters long. Words are cut at white space, commas and semicolons
 * (so one word per line, a comma list and a plain text all work); marks around a word (quotes, brackets, a full stop, a bullet) are dropped; anything else inside a
 * piece (digits, an at sign, a dot between letters: numbers, addresses, file names) makes the whole piece skipped. Case is folded, as the personal store does, and a word
 * comes once however often and in whatever case it is given. Nothing here is stored or logged.
 */
object ImportWords {
    const val MIN_LENGTH = 2
    /** the personal store's own limit for a word */
    val MAX_LENGTH = PersonalFilter.MAX_LENGTH
    /** most words one import takes (the decoder's list of the user's words holds at most 5,000 in all) */
    const val MAX_WORDS = 2000
    /** most characters read from a file or a pasted text */
    const val MAX_CHARS = 400_000

    /**
     * The outcome: [words] folded, in the order first seen, at most [MAX_WORDS]; [notWords] pieces skipped for holding a digit or a symbol; [tooShort] and [tooLong] pieces
     * outside the length limits; [duplicates] pieces that repeat an earlier word; [cut] true if more than [MAX_WORDS] were given (the rest is not read).
     */
    class Parsed(val words: List<String>, val notWords: Int, val tooShort: Int, val tooLong: Int, val duplicates: Int, val cut: Boolean) {
        val skipped get() = notWords + tooShort + tooLong
    }

    private fun isSeparator(c: Char) = c.isWhitespace() || c == ',' || c == ';' || c == '、' || c == '，' || c == ' '
    private fun isLetterLike(c: Char) = Character.isLetter(c) || Character.getType(c) == Character.NON_SPACING_MARK.toInt() || Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt()
    private fun isJoiner(c: Char) = c == '\'' || c == '’' || c == '-' || c == '‐' || c == '‑'

    fun parse(text: String): Parsed {
        val seen = LinkedHashSet<String>()
        var notWords = 0; var tooShort = 0; var tooLong = 0; var dup = 0; var cut = false
        val src = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
        var i = 0
        val n = src.length
        while (i < n) {
            if (isSeparator(src[i])) { i++; continue }
            var j = i
            while (j < n && !isSeparator(src[j])) j++
            val piece = src.substring(i, j)
            i = j
            // marks around the word go: everything before the first and after the last letter
            var a = 0; var b = piece.length
            while (a < b && !isLetterLike(piece[a]) && !piece[a].isDigit()) a++
            while (b > a && !isLetterLike(piece[b - 1]) && !piece[b - 1].isDigit()) b--
            if (a >= b) continue          // marks only (a dash, a bullet, "...") are not a word and not counted; digits are kept here, so a number or "abc123" is skipped and counted below
            val core = piece.substring(a, b)
            if (!core.all { isLetterLike(it) || isJoiner(it) }) { notWords++; continue }
            if ((1 until core.length).any { isJoiner(core[it]) && isJoiner(core[it - 1]) }) { notWords++; continue }   // "a--b", "it''s"
            val w = PersonalFilter.fold(core).replace('‐', '-').replace('‑', '-')
            val letters = w.count { isLetterLike(it) }
            if (letters < MIN_LENGTH) { tooShort++; continue }
            if (w.length > MAX_LENGTH) { tooLong++; continue }
            if (w in seen) { dup++; continue }
            if (seen.size >= MAX_WORDS) { cut = true; break }
            seen.add(w)
        }
        return Parsed(seen.toList(), notWords, tooShort, tooLong, dup, cut)
    }

    /** The names of contacts as one text (a name's parts are separate words: first, last, middle); only the display names are ever read, never numbers or addresses. */
    fun parseNames(names: Collection<String>): Parsed = parse(names.joinToString("\n") { it.replace('\n', ' ') })

    /** One row of the preview: the word, and whether the keyboard already knows it (then it starts unticked). */
    class Row(val word: String, val known: Boolean)

    /** Whether [word] still reads as one word of an import after folding (used by the tests and the file reader). */
    fun isWord(word: String): Boolean = parse(word).words.size == 1

    /** The folded form the store keeps (lower case, curly apostrophe made straight). */
    fun fold(word: String): String = word.lowercase(Locale.ROOT).replace('’', '\'')
}
