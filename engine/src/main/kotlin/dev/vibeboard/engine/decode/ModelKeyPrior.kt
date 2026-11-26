// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * The language model's next-token distribution at a word boundary (the word-start tokens it ranks highest after the text before the word), as a letter
 * trie: what the key prior needs to know of the model for every tap of the next word without asking the model again (docs/engine-decoder.md, "Model-mixed
 * key targets"). Built once per word, off the key path ([build], about a millisecond); [letters] is then a walk of the typed prefix plus one pass over the
 * children of its node.
 *
 * A token's text is lower-cased, loses its leading space and is cut at the first character that is not a-z or 0-9 (an apostrophe, a hyphen, an accented
 * letter); tokens whose text is then empty are left out, so are tokens below [minLogProb]. Tokens that become the same text add their probabilities.
 *
 * Immutable after [build]; any thread may read it.
 */
class ModelLetterTable private constructor(
    /** per node: its character (index into [KeyPrior.CODES] 0..35), first child, next sibling (-1: none) */
    private val char: ByteArray, private val firstChild: IntArray, private val nextSibling: IntArray,
    /** per node: the probability of the tokens whose text is exactly the node's string; of all tokens at or below the node */
    private val eq: DoubleArray, private val sub: DoubleArray,
    /** how many tokens were taken */
    val tokens: Int,
) {
    val nodes: Int get() = char.size

    /**
     * What the tokens say about the next character after the typed [prefix] (lower case; any other character: no token can follow, all mass is "shorter").
     * [ext] (size >= 36, overwritten) gets, for each of a-z and 0-9, the probability of the tokens that extend [prefix] by that character; the result is
     * the pair (probability of the tokens whose text is exactly [prefix], probability of the tokens whose text is a shorter prefix of it).
     * Cost: the length of [prefix] plus the children of one node.
     */
    fun letters(prefix: CharSequence, ext: DoubleArray): Pair<Double, Double> {
        java.util.Arrays.fill(ext, 0, ALNUM, 0.0)
        var node = 0
        var shorter = 0.0
        for (i in 0 until prefix.length) {
            shorter += eq[node]
            val c = indexOfChar(prefix[i])
            var ch = if (c < 0) -1 else firstChild[node]
            while (ch >= 0 && char[ch].toInt() != c) ch = nextSibling[ch]
            if (ch < 0) return Pair(0.0, shorter)              // no token goes this way: what is known is the tokens that ended before
            node = ch
        }
        var ch = firstChild[node]
        while (ch >= 0) { ext[char[ch].toInt()] += sub[ch]; ch = nextSibling[ch] }
        return Pair(eq[node], shorter)
    }

    /**
     * The probability of the tokens whose text is exactly each prefix of [word] ([out] (size >= word length + 1, overwritten): element i is the one of the
     * first i characters, 0 for i = 0 and wherever no token has that text); the walk stops at the first character no token can follow (a character other than
     * a-z and 0-9, or no child), and everything after it is 0. Cost: the length of [word] plus the siblings met on the way.
     */
    fun eqAlong(word: CharSequence, out: DoubleArray) {
        java.util.Arrays.fill(out, 0, word.length + 1, 0.0)
        var node = 0
        for (i in 0 until word.length) {
            val c = indexOfChar(word[i])
            var ch = if (c < 0) -1 else firstChild[node]
            while (ch >= 0 && char[ch].toInt() != c) ch = nextSibling[ch]
            if (ch < 0) return
            node = ch
            out[i + 1] = eq[node]
        }
    }

    companion object {
        /** a-z and 0-9: the first 36 entries of [KeyPrior.CODES] */
        const val ALNUM = 36

        fun indexOfChar(c: Char): Int = when (c) { in 'a'..'z' -> c - 'a'; in '0'..'9' -> 26 + (c - '0'); else -> -1 }

        /** the text of a token as the table keys it ([ModelLetterTable] doc), "" if none */
        fun keyOf(piece: String): String {
            val s = if (piece.startsWith(" ")) piece.substring(1) else piece
            val b = StringBuilder(s.length)
            for (ch in s) { val l = ch.lowercaseChar(); if (indexOfChar(l) < 0) break; b.append(l) }
            return b.toString()
        }

        /**
         * The table of the tokens [pieces] (the model's token texts) with natural-log probabilities [logProbs] (same order; any order of tokens), at most
         * [maxTokens] of them (the first ones), leaving out those below [minLogProb].
         */
        fun build(pieces: List<String>, logProbs: DoubleArray, maxTokens: Int = Int.MAX_VALUE, minLogProb: Double = Double.NEGATIVE_INFINITY): ModelLetterTable {
            val n = minOf(pieces.size, logProbs.size, maxTokens)
            var cap = 64
            var char = ByteArray(cap); var fc = IntArray(cap); var ns = IntArray(cap); var eq = DoubleArray(cap)
            fc[0] = -1; ns[0] = -1
            var count = 1
            var taken = 0
            for (i in 0 until n) {
                val lp = logProbs[i]
                if (lp.isNaN() || lp < minLogProb) continue
                val key = keyOf(pieces[i])
                if (key.isEmpty()) continue
                taken++
                var node = 0
                for (ch in key) {
                    val c = indexOfChar(ch)
                    var k = fc[node]
                    while (k >= 0 && char[k].toInt() != c) k = ns[k]
                    if (k < 0) {
                        if (count == cap) { cap *= 2; char = char.copyOf(cap); fc = fc.copyOf(cap); ns = ns.copyOf(cap); eq = eq.copyOf(cap) }
                        k = count++
                        char[k] = c.toByte(); fc[k] = -1; ns[k] = fc[node]; fc[node] = k
                    }
                    node = k
                }
                eq[node] += exp(lp)
            }
            // subtree sums: children always have a higher index than their parent (they are created after it)
            val sub = DoubleArray(count)
            val parent = IntArray(count) { -1 }
            for (k in 0 until count) { var ch = fc[k]; while (ch >= 0) { parent[ch] = k; ch = ns[ch] } }
            for (k in count - 1 downTo 0) { sub[k] += eq[k]; if (k > 0) sub[parent[k]] += sub[k] }
            return ModelLetterTable(char.copyOf(count), fc.copyOf(count), ns.copyOf(count), eq.copyOf(count), sub, taken)
        }
    }
}

/**
 * How the model's letter prior is mixed into the n-gram's ([ModelKeyPrior.mix]): log P = [ngram] ln P_ngram + [model] ln P_model, normalized over the
 * keys; P_model is floored with [floor] of the n-gram's prior (a key no listed token begins with keeps some probability). Generic values chosen on public
 * text (docs/engine-decoder.md, "Model-mixed key targets").
 */
class ModelMixParams(val ngram: Double = 0.25, val model: Double = 0.75, val floor: Double = 0.05)

object ModelKeyPrior {
    /**
     * P_model(next key | the typed [prefix]) from [table], completed by [ngram] (the n-gram's key prior at the same state) where the tokens cannot say:
     *  - tokens that extend the prefix give the next letter or digit;
     *  - tokens equal to the prefix end there: what follows is a word end or a continuation that no listed token spells, so their probability goes to the
     *    keys that no extending token covers, in the n-gram's proportions (the space, punctuation, rare letters);
     *  - tokens shorter than the prefix (the word is longer than one token): the n-gram's prior.
     * Null when no listed token is consistent with the prefix (the model has nothing to say): then the n-gram's prior stands. [ext] is scratch space of
     * size >= 36 (one per thread). The result is a full distribution over [KeyPrior.CODES], before [ModelMixParams.floor].
     */
    fun modelProbs(table: ModelLetterTable, prefix: CharSequence, ngram: KeyPrior, ext: DoubleArray = DoubleArray(ModelLetterTable.ALNUM)): DoubleArray? {
        val (eqMass, shorter) = table.letters(prefix, ext)
        var extMass = 0.0
        for (i in 0 until ModelLetterTable.ALNUM) extMass += ext[i]
        val total = extMass + eqMass + shorter
        if (!(total > 0) || !total.isFinite()) return null
        val codes = KeyPrior.CODES
        val ng = DoubleArray(codes.size) { ngram.prob(codes[it]) }
        var uncovered = 0.0
        for (i in codes.indices) if (i >= ModelLetterTable.ALNUM || ext[i] == 0.0) uncovered += ng[i]
        val out = DoubleArray(codes.size)
        for (i in codes.indices) {
            val covered = i < ModelLetterTable.ALNUM && ext[i] > 0.0
            val fillEq = if (uncovered > 0) (if (covered) 0.0 else ng[i] / uncovered) else ng[i]
            out[i] = ((if (i < ModelLetterTable.ALNUM) ext[i] else 0.0) + eqMass * fillEq + shorter * ng[i]) / total
        }
        return out
    }

    /**
     * The mixed key prior for the typed [prefix]: [ngram] itself when [table] is null or has nothing consistent with the prefix (so that the decision is
     * the n-gram rule's exactly), else log P = a ln P_ngram + b ln ((1 - floor) P_model + floor P_ngram), normalized. Same unknown share and touches as
     * [ngram]: the rule that uses it ([PriorRule]) is unchanged, with its cap, core and reach.
     */
    fun mix(ngram: KeyPrior, table: ModelLetterTable?, prefix: CharSequence, p: ModelMixParams, ext: DoubleArray = DoubleArray(ModelLetterTable.ALNUM)): KeyPrior {
        if (table == null) return ngram
        val pm = modelProbs(table, prefix, ngram, ext) ?: return ngram
        val codes = KeyPrior.CODES
        val lp = DoubleArray(codes.size)
        var mx = Double.NEGATIVE_INFINITY
        for (i in codes.indices) {
            val g = ngram.prob(codes[i])
            val m = (1 - p.floor) * pm[i] + p.floor * g
            lp[i] = if (g > 0 && m > 0) p.ngram * ln(g) + p.model * ln(m)
                    else if (p.ngram == 0.0 && m > 0) p.model * ln(m)
                    else if (p.model == 0.0 && g > 0) p.ngram * ln(g)
                    else Double.NEGATIVE_INFINITY
            mx = max(mx, lp[i])
        }
        if (mx == Double.NEGATIVE_INFINITY) return ngram
        var s = 0.0
        for (i in lp.indices) { lp[i] = exp(lp[i] - mx); s += lp[i] }
        for (i in lp.indices) lp[i] /= s
        return KeyPrior(lp, ngram.unknownShare, ngram.touches)
    }
}
