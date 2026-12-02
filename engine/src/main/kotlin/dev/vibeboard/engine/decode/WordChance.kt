// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp

/**
 * How likely a word is the one meant, given that it begins with the letters typed so far: its share of the lexicon's counts among the words that begin so. Without the
 * words before it: the n-gram's share of rare words depends much on the position (at a sentence start it gives "party's" more than "party"), and this only has to say whether
 * a word is finished. The sums below every node are made once (a few ms and 4 bytes per node, off the main thread); a lookup then visits only the likely words.
 */
class WordChance(val lex: Lexicon) {
    private val mass = FloatArray(lex.nodeCount)

    init {
        for (v in lex.nodeCount - 1 downTo 0) {
            val w = lex.wordOf[v]
            if (w >= 0) mass[v] += exp(lex.lp[w]).toFloat()
            if (v > 0) mass[lex.parent[v]] += mass[v]   // a node's children come after it
        }
    }

    /** the words that begin with [prefix] (lower case) and have at least the share [atLeast], with their shares; empty if no word begins so */
    fun of(prefix: String, atLeast: Double = 0.02): Map<String, Double> {
        var node = 0
        for (c in prefix) {
            val s = Sym.of(c)
            node = if (s < 0) -1 else lex.child(node, s)
            if (node < 0) return emptyMap()
        }
        val total = mass[node].toDouble()
        if (total <= 0) return emptyMap()
        val out = HashMap<String, Double>()
        add(node, total, total * atLeast, out)
        return out
    }

    private fun add(v: Int, total: Double, least: Double, out: HashMap<String, Double>) {
        val w = lex.wordOf[v]
        if (w >= 0) { val p = exp(lex.lp[w]); if (p >= least * (1 - 1e-6)) out[lex.words[w]] = (p / total).coerceAtMost(1.0) }
        for (c in lex.childStart[v] until lex.childStart[v + 1]) { val n = lex.childNode[c]; if (mass[n] >= least * (1 - 1e-6)) add(n, total, least, out) }
    }
}
