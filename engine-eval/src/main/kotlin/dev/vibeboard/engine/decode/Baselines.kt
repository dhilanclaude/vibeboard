// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/** The string a keyboard with the given key decision rule types for a token's touches (letters and digits only). */
object Literal {
    fun printed(geometry: KeyboardGeometry, xs: DoubleArray, ys: DoubleArray): String {
        val sb = StringBuilder()
        for (t in xs.indices) sb.append(geometry.printedAlnum(xs[t], ys[t]).code.toChar())
        return sb.toString()
    }

    /** Personal hit regions: the key whose shifted center is nearest to the touch. */
    fun hitRegions(model: TouchModel, xs: DoubleArray, ys: DoubleArray): String {
        val cs = model.geometry.keys.filter { it.isLetter || it.isDigit }.map { Pair(it.code, model.shiftedCentre(it.code)) }
        val sb = StringBuilder()
        for (t in xs.indices) {
            var bc = 0; var bd = Double.MAX_VALUE
            for ((c, p) in cs) { val d = (p[0] - xs[t]) * (p[0] - xs[t]) + (p[1] - ys[t]) * (p[1] - ys[t]); if (d < bd) { bd = d; bc = c } }
            sb.append(bc.toChar())
        }
        return sb.toString()
    }
}

/**
 * A conventional autocorrect, as a stand-in: a typed string that is a lexicon word stays; otherwise the most frequent lexicon word within
 * edit distance 1 (then 2, if [maxDist] is 2) replaces it (restricted Damerau-Levenshtein: transposition counts one); nothing found: unchanged.
 */
class PlainCorrector(private val lex: Lexicon, private val maxDist: Int) {
    private val rows = Array(48) { IntArray(48) }

    fun correct(literal: String): List<String> {
        if (literal.isEmpty() || literal.length > 40) return listOf(literal)
        if (literal in lex) return listOf(literal)
        for (limit in 1..maxDist) {
            val found = ArrayList<Int>()
            val a = literal
            for (j in 0..a.length) rows[0][j] = j
            walk(0, a, 0, limit, found, 0)
            if (found.isNotEmpty()) return found.sortedByDescending { lex.counts[it] }.take(3).map { lex.words[it] } + literal
        }
        return listOf(literal)
    }

    // rows[d] = distances of the trie path of length d against the typed string
    private fun walk(node: Int, a: String, d: Int, limit: Int, out: ArrayList<Int>, dummy: Int) {
        val n = a.length
        if (lex.wordOf[node] >= 0 && rows[d][n] <= limit) out += lex.wordOf[node]
        if (d + 1 >= rows.size) return
        for (c in lex.childStart[node] until lex.childStart[node + 1]) {
            val sym = lex.childSym[c].toInt(); val ch = Sym.char(sym)
            val prev = rows[d]; val cur = rows[d + 1]
            cur[0] = d + 1
            var minV = cur[0]
            for (j in 1..n) {
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[j - 1] == ch) 0 else 1)
                if (d >= 1 && j >= 2 && a[j - 1] == lex.edge[node].toInt().let { e -> Sym.char(e) } && a[j - 2] == ch) {
                    v = minOf(v, rows[d - 1][j - 2] + 1)
                }
                cur[j] = v
                if (v < minV) minV = v
            }
            if (minV <= limit) walk(lex.childNode[c], a, d + 1, limit, out, 0)
        }
    }
}
