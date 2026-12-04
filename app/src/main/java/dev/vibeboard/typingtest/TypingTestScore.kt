// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * Scoring of one phrase of the typing test: the target is known, so a difference in the final text IS an error (unlike "kept" in the normal replays).
 * Pure functions on strings; nothing here stores anything, and only numbers come out ([Errors]).
 *
 * The minimum string distance (MSD, Damerau-Levenshtein with adjacent transpositions, case ignored) is computed over code points; one optimal alignment
 * is walked back and every edit is put in exactly one class, so the classes add up to the distance. Case is scored apart: a letter that is right except for
 * its case is no error, it is counted in [Errors.caseDiff].
 */
object TypingTestScore {
    class Errors(
        val msd: Int, val sub: Int, val omit: Int, val ins: Int, val trans: Int, val missedSpace: Int, val extraSpace: Int, val caseDiff: Int,
    ) {
        /** the classes add up to the distance */
        val classSum: Int get() = sub + omit + ins + trans + missedSpace + extraSpace
    }

    /** curly quotes read as straight ones, line breaks as spaces, surrounding spaces gone, runs of spaces kept (two spaces are an error) */
    fun clean(s: String): String = s.replace('’', '\'').replace('‘', '\'').replace('\n', ' ').replace('\r', ' ').trim()

    private fun cps(s: String): IntArray = s.codePoints().toArray()
    private fun fold(c: Int): Int = Character.toLowerCase(c)

    fun errors(target: String, typed: String): Errors {
        val a = cps(clean(target)); val b = cps(clean(typed))
        val fa = IntArray(a.size) { fold(a[it]) }; val fb = IntArray(b.size) { fold(b[it]) }
        val n = a.size; val m = b.size
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) for (j in 1..m) {
            var best = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (fa[i - 1] == fb[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && fa[i - 1] == fb[j - 2] && fa[i - 2] == fb[j - 1] && fa[i - 1] != fa[i - 2]) best = minOf(best, d[i - 2][j - 2] + 1)
            d[i][j] = best
        }
        var sub = 0; var omit = 0; var ins = 0; var trans = 0; var ms = 0; var es = 0; var cd = 0
        var i = n; var j = m
        val space = ' '.code
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0 && fa[i - 1] == fb[j - 1] && d[i][j] == d[i - 1][j - 1]) { if (a[i - 1] != b[j - 1]) cd++; i--; j--; continue }
            if (i > 1 && j > 1 && fa[i - 1] == fb[j - 2] && fa[i - 2] == fb[j - 1] && fa[i - 1] != fa[i - 2] && d[i][j] == d[i - 2][j - 2] + 1) { trans++; i -= 2; j -= 2; continue }
            if (i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + 1) { sub++; i--; j--; continue }
            if (i > 0 && d[i][j] == d[i - 1][j] + 1) { if (a[i - 1] == space) ms++ else omit++; i--; continue }
            if (j > 0 && d[i][j] == d[i][j - 1] + 1) { if (b[j - 1] == space) es++ else ins++; j--; continue }
            break // cannot happen
        }
        return Errors(d[n][m], sub, omit, ins, trans, ms, es, cd)
    }

    /** words of a text: runs between spaces, case ignored, the surrounding punctuation of a word kept apart from its letters */
    fun words(s: String): List<String> = clean(s).split(' ').filter { it.isNotEmpty() }.map { wordKey(it) }.filter { it.isNotEmpty() }

    /** a word without the punctuation around it, in lower case; an apostrophe inside stays */
    fun wordKey(w: String): String = clean(w).trim { !it.isLetterOrDigit() }.lowercase(java.util.Locale.ROOT)

    /** target words that the final text does not have, in order (the longest common subsequence of the two word lists is what was typed right); extra words typed are no target word */
    fun wordsWrong(target: String, typed: String): Int = matchedWords(target, typed).count { !it }

    /** for each target word, whether the text has it (one longest common subsequence of the two word lists, walked back; the same alignment [wordsWrong] counts) */
    fun matchedWords(target: String, typed: String): BooleanArray {
        val t = words(target); val y = words(typed)
        val l = Array(t.size + 1) { IntArray(y.size + 1) }
        for (i in 1..t.size) for (j in 1..y.size) l[i][j] = if (t[i - 1] == y[j - 1]) l[i - 1][j - 1] + 1 else maxOf(l[i - 1][j], l[i][j - 1])
        val hit = BooleanArray(t.size)
        var i = t.size; var j = y.size
        while (i > 0 && j > 0) {
            if (t[i - 1] == y[j - 1]) { hit[i - 1] = true; i--; j-- } else if (l[i - 1][j] >= l[i][j - 1]) i-- else j--
        }
        return hit
    }

    /** words per minute with the usual definition: five characters are a word, the first character starts the clock (so length - 1); 0 when no time or no text. Tenths of a word. */
    fun wpm10(finalLength: Int, ms: Long): Int {
        if (ms <= 0 || finalLength < 2) return 0
        return Math.round((finalLength - 1) / 5.0 / (ms / 60000.0) * 10.0).toInt()
    }

    /** the error rate of a phrase or a session in thousandths: the distance over the longer of the two texts' lengths, at most 1000 */
    fun cer1000(msd: Int, targetChars: Int, finalChars: Int): Int {
        val den = maxOf(targetChars, finalChars)
        return if (den <= 0) 0 else minOf(1000, Math.round(1000.0 * msd / den).toInt())
    }
}
