// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln

/** log P(word | previous words); candidates may be strings the model has never seen. Single-threaded use per instance. */
interface LanguageModel {
    val name: String
    /** [context]: committed words of the sentence so far (lower case, oldest first). One score per candidate. */
    fun score(context: List<String>, candidates: List<String>): DoubleArray
}

/**
 * Character trigram over the lexicon's word types: the shape of a plausible word. Gives the probability of an out-of-lexicon string
 * given that it is one (names, slang, typos), so that the literal typed string is always a hypothesis with a defined probability.
 */
class CharModel(words: Array<String>, /** weight of the string-shape log probability of an unknown word (1 = the character model as it is) */ var scale: Double = 1.0) {
    private val start = Sym.COUNT          // padding symbol; also the end symbol as a target
    private val k = Sym.COUNT + 1
    private val c3 = DoubleArray(k * k * k); private val n3 = DoubleArray(k * k)
    private val c2 = DoubleArray(k * k); private val n2 = DoubleArray(k)
    private val c1 = DoubleArray(k); private var n1 = 0.0
    private val lam = 2.0
    /** log probability per character that is not a letter or apostrophe (digits and so on) */
    private val otherLp = ln(0.001)

    init {
        for (w in words) {
            var a = start; var b = start
            for (ch in w + '\u0000') {
                val s = if (ch == '\u0000') start else Sym.of(ch)
                if (s < 0) continue
                c3[(a * k + b) * k + s]++; n3[a * k + b]++
                c2[b * k + s]++; n2[b]++; c1[s]++; n1++
                a = b; b = s
            }
        }
    }

    private fun p1(s: Int) = (c1[s] + 1) / (n1 + k)
    private fun p2(b: Int, s: Int) = (c2[b * k + s] + lam * p1(s)) / (n2[b] + lam)
    private fun p3(a: Int, b: Int, s: Int) = (c3[(a * k + b) * k + s] + lam * p2(b, s)) / (n3[a * k + b] + lam)

    /** ln P(string) including its end; strings with other characters pay a flat price for them. */
    fun logProb(w: String): Double {
        var a = start; var b = start; var lp = 0.0
        for (ch in w) {
            val s = Sym.of(ch)
            if (s < 0) { lp += otherLp; continue }
            lp += ln(p3(a, b, s)); a = b; b = s
        }
        return scale * (lp + ln(p3(a, b, start)))
    }
}

/** Unigram probabilities of the lexicon; strings outside it get the reserved mass times the character model. */
class UnigramLm(val lex: Lexicon, val chars: CharModel) : LanguageModel {
    override val name = "unigram"
    fun lp(w: String): Double { val i = lex.indexOf(w); return if (i >= 0) lex.lp[i] else lex.unkLp + chars.logProb(w) }
    override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { lp(candidates[it]) }
}

