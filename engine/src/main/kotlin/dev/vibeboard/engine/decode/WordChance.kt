// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp

/**
 * How likely a word is the one meant, given that it begins with the letters typed so far: its share of the lexicon's counts among the words that begin so. Without the
 * words before it: the n-gram's share of rare words depends much on the position (at a sentence start it gives "party's" more than "party"), and this only has to say whether
 * a word is finished.
 */
object WordChance {
    /** the words that begin with [prefix] (lower case) and have at least the share [atLeast], with their shares; empty if no word begins so */
    fun of(lex: Lexicon, prefix: String, atLeast: Double = 0.02): Map<String, Double> {
        var node = 0
        for (c in prefix) {
            val s = Sym.of(c)
            node = if (s < 0) -1 else lex.child(node, s)
            if (node < 0) return emptyMap()
        }
        // the nodes below it; a word's share needs the total first, so the words are kept
        var stack = IntArray(64); var n = 0
        var found = IntArray(64); var k = 0
        var total = 0.0
        stack[n++] = node
        while (n > 0) {
            val v = stack[--n]
            val w = lex.wordOf[v]
            if (w >= 0) { if (k == found.size) found = found.copyOf(k * 2); found[k++] = w; total += exp(lex.lp[w]) }
            for (c in lex.childStart[v] until lex.childStart[v + 1]) { if (n == stack.size) stack = stack.copyOf(n * 2); stack[n++] = lex.childNode[c] }
        }
        val out = HashMap<String, Double>()
        for (i in 0 until k) { val p = exp(lex.lp[found[i]]) / total; if (p >= atLeast) out[lex.words[found[i]]] = p }
        return out
    }
}
