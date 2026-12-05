// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.Sym
import kotlin.math.ln
import kotlin.math.min

/**
 * What it costs, in nats, for a typist to produce a given kind of slip: the price of one edit between what the typist meant and what is in the text. A candidate's
 * price is the sum over its edits. The numbers are the rates of uncorrected slips of a large public set of phone-typed sentences (docs/engine-decoder.md,
 * "Fix this message"): -ln of the share of letters, per possible edit.
 */
class FixPrices(
    val subNeighbor: Double = 7.5, val subFar: Double = 10.0,
    val missing: Double = 6.8, val missingDouble: Double = 9.1,
    val extra: Double = 10.2, val extraDouble: Double = 9.0,
    val transposition: Double = 8.4, val apostrophe: Double = 2.6,
    /**
     * i and e swapped ("recieve", "wierd", "freind", "beleive"): 14.5 times likelier than the average swap among the real misspellings of a public list (the figure of
     * [dev.vibeboard.engine.decode.SpellingModel.DEFAULT_IE_EI], docs/engine-decoder.md section 10), so cheaper by ln 14.5 nats. Checked on the offline study data: the
     * fixes do not drop and the new errors do not rise.
     */
    val transpositionIeEi: Double = transposition - ln(14.5),
    val split: Double = 6.5, val join: Double = 7.0,
    /** the dearest candidate looked at (two cheap edits fit; an apostrophe and two edits do not) */
    val maxPrice: Double = 15.0,
    /** typed words of up to this many letters may differ by one edit only */
    val shortLetters: Int = 3, val shortMaxPrice: Double = 11.0,
)

/** One way to change a word. [text] is lower case: one word, or two words separated by a space for [SPLIT]. */
class FixCandidate(val kind: Int, val text: String, val price: Double, val count: Long, /** a known misspelling of this word ([KnownMisspellings]): sure enough to apply unless the model clearly prefers the typed string */ val known: Boolean = false) {
    companion object { const val SUB = 0; const val SPLIT = 1; const val JOIN = 2 }
}

/** QWERTY neighbors: letters whose key centers are within 1.3 key widths (rows staggered by 0, 1/4 and 3/4 of a key). */
object FixKeys {
    private val rows = arrayOf("qwertyuiop" to 0.0, "asdfghjkl" to 0.25, "zxcvbnm" to 0.75)
    private val x = DoubleArray(26) { -99.0 }
    private val y = DoubleArray(26)
    init { for ((r, row) in rows.withIndex()) for ((i, c) in row.first.withIndex()) { x[c - 'a'] = i + row.second; y[c - 'a'] = r.toDouble() } }
    fun adjacent(a: Char, b: Char): Boolean {
        if (a == b || a !in 'a'..'z' || b !in 'a'..'z') return false
        val dx = x[a - 'a'] - x[b - 'a']; val dy = y[a - 'a'] - y[b - 'a']
        return dx * dx + dy * dy <= 1.3 * 1.3
    }
}

/**
 * Candidate generation: every lexicon word within [FixPrices.maxPrice] nats of the typed word, found by walking the lexicon's trie with the weighted edit
 * distance (substitution of a neighbor key or another letter, a missing letter, an extra or repeated letter, two letters swapped, a missing apostrophe),
 * plus a missing space (the typed word is two lexicon words) and an extra space (the typed word and the next one are one lexicon word).
 */
object FixCandidates {
    /** [typed]: lower case with straight apostrophes. [next]: the next word's core (lower case) when it directly follows with only a space between, else null. */
    fun generate(lex: Lexicon, typed: String, next: String?, p: FixPrices = FixPrices(), cap: Int = 10): List<FixCandidate> {
        val n = typed.length
        if (n < 2 || n > 24) return emptyList()
        val limit = if (n <= p.shortLetters) p.shortMaxPrice else p.maxPrice
        val found = ArrayList<FixCandidate>()
        val t = typed
        val inf = 1e9
        // row[d] = cost vector over typed prefixes for the trie path of depth d
        val rows = ArrayList<DoubleArray>()
        val path = CharArray(n + 3)
        val r0 = DoubleArray(n + 1)
        for (i in 1..n) r0[i] = r0[i - 1] + extraCost(t, i - 1, p)
        rows.add(r0)
        fun descend(node: Int, depth: Int) {
            if (depth > n + 2) return
            val cur = rows[depth]
            val w = lex.wordOf[node]
            if (w >= 0 && depth >= 1) {
                val cost = cur[n]
                if (cost <= limit && cost > 0.0) {
                    val word = lex.words[w]
                    if (word != t) found.add(FixCandidate(FixCandidate.SUB, word, cost, lex.counts[w]))
                }
            }
            var minPrev = inf
            for (i in 0..n) if (cur[i] < minPrev) minPrev = cur[i]
            var k = lex.childStart[node]
            val kEnd = lex.childStart[node + 1]
            while (k < kEnd) {
                val sym = lex.childSym[k].toInt()
                val gc = Sym.char(sym)
                val child = lex.childNode[k]
                val prevG = if (depth >= 1) path[depth - 1] else '\u0000'
                val prev2 = if (depth >= 1) rows[depth - 1] else null          // the row before the current one (for a swap of the two letters just taken)
                val row = if (rows.size > depth + 1) rows[depth + 1] else DoubleArray(n + 1).also { rows.add(it) }
                val miss = when {
                    gc == '\'' -> p.apostrophe
                    prevG == gc -> p.missingDouble
                    else -> p.missing
                }
                row[0] = cur[0] + miss
                var best = row[0]
                for (i in 1..n) {
                    val tc = t[i - 1]
                    var v = cur[i - 1] + (if (tc == gc) 0.0 else if (FixKeys.adjacent(tc, gc)) p.subNeighbor else p.subFar)
                    val a = cur[i] + miss
                    if (a < v) v = a
                    val b = row[i - 1] + extraCost(t, i - 1, p)
                    if (b < v) v = b
                    if (prev2 != null && i >= 2 && tc == prevG && t[i - 2] == gc && tc != gc) {
                        val c = prev2[i - 2] + (if ((gc == 'i' && prevG == 'e') || (gc == 'e' && prevG == 'i')) p.transpositionIeEi else p.transposition)
                        if (c < v) v = c
                    }
                    row[i] = v
                    if (v < best) best = v
                }
                path[depth] = gc
                // prune when neither this row nor the one before it can lead to a word within the limit
                if (min(best, minPrev) <= limit) descend(child, depth + 1)
                k++
            }
        }
        descend(0, 0)
        found.sortByDescending { -it.price + 0.35 * ln((it.count + 1).toDouble()) }
        val out = ArrayList<FixCandidate>(min(found.size, cap) + 3)
        for (c in found) { if (out.size >= cap) break; out.add(c) }
        // a known misspelling (the typed string is no word, the right word is one): a sure candidate
        val right = KnownMisspellings.PAIRS[t]
        if (right != null && lex.indexOf(t) < 0) {
            val ri = lex.indexOf(right)
            if (ri >= 0) { out.removeAll { it.kind == FixCandidate.SUB && it.text == right }; out.add(FixCandidate(FixCandidate.SUB, right, KnownMisspellings.PRICE, lex.counts[ri], known = true)) }
        }
        // a missing space: the typed word is two lexicon words
        if (n >= 4) {
            for (k in 1 until n) {
                val a = t.substring(0, k); val b = t.substring(k)
                if (okPart(lex, a) && okPart(lex, b))
                    out.add(FixCandidate(FixCandidate.SPLIT, "$a $b", p.split, minOf(lex.counts[lex.indexOf(a)], lex.counts[lex.indexOf(b)])))
            }
        }
        // an extra space: this word and the next are one lexicon word
        if (next != null && next.length >= 2) {
            val j = t + next
            val idx = if (j.length <= 24) lex.indexOf(j) else -1
            if (idx >= 0) out.add(FixCandidate(FixCandidate.JOIN, j, p.join, lex.counts[idx]))
        }
        return out
    }

    private fun okPart(lex: Lexicon, s: String): Boolean = (s.length >= 2 || s == "a" || s == "i") && lex.indexOf(s) >= 0

    private fun extraCost(t: String, i: Int, p: FixPrices) = if (i > 0 && t[i - 1] == t[i]) p.extraDouble else p.extra
}
