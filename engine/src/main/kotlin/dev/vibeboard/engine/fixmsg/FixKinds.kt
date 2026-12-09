// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

/**
 * The kind of one change of "Fix this message", for numbers-only counters (how many applied fixes and how many undone changes there were of each kind, so that an export shows which kinds
 * the person undoes). Only the kind is kept, never the words. The order of the rules is the order of [kindOf]: a capital-letter-only change is [CAPS] whatever the word; a change to a word the
 * person taught the keyboard or to a name is [TAUGHT]; then punctuation and spacing, spelling (a small edit of the letters), a different word (grammar or word choice), and the rest.
 */
object FixKinds {
    const val SPELLING = "spelling"
    const val CAPS = "caps"
    const val PUNCT = "punct"
    const val WORD = "word"
    const val TAUGHT = "taught"
    const val OTHER = "other"
    val ALL = listOf(SPELLING, CAPS, PUNCT, WORD, TAUGHT, OTHER)

    /** [taughtOrName]: whether the typed word is one the person taught the keyboard or looks like a name (asked only when the change is not a capital letter alone) */
    fun kindOf(group: Int, typed: String, proposed: String, taughtOrName: (String) -> Boolean): String {
        if (typed == proposed) return OTHER
        if (typed.equals(proposed, ignoreCase = true)) return CAPS
        if (taughtOrName(typed)) return TAUGHT
        val lt = typed.filter { it.isLetterOrDigit() }.lowercase(); val lp = proposed.filter { it.isLetterOrDigit() }.lowercase()
        if (group == Proposal.APOSTROPHE || group == Proposal.SPACE || lt == lp) return PUNCT
        if (group == Proposal.SPELLING) return if (distance(lt, lp) <= maxOf(2, minOf(lt.length, lp.length) / 3)) SPELLING else WORD
        return OTHER
    }

    /** the edit distance of two short strings (insert, delete, replace) */
    internal fun distance(a: String, b: String): Int {
        if (a.length > 64 || b.length > 64) return maxOf(a.length, b.length)
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }
}
