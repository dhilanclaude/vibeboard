// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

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

/** Open-addressing long -> int counter. */
class LongCounter(cap: Int = 1 shl 20) {
    private var keys = LongArray(cap) { -1L }
    private var vals = IntArray(cap)
    var size = 0; private set
    private fun slot(k: Long, ks: LongArray): Int {
        var h = (k * -7046029254386353131L ushr 20).toInt() and (ks.size - 1)
        while (ks[h] != -1L && ks[h] != k) h = (h + 1) and (ks.size - 1)
        return h
    }
    fun add(k: Long, d: Int = 1) {
        if ((size + 1) * 2 > keys.size) grow()
        val h = slot(k, keys)
        if (keys[h] == -1L) { keys[h] = k; size++ }
        vals[h] += d
    }
    operator fun get(k: Long): Int { val h = slot(k, keys); return if (keys[h] == k) vals[h] else 0 }
    private fun grow() {
        val ok = keys; val ov = vals
        keys = LongArray(ok.size * 2) { -1L }; vals = IntArray(ok.size * 2)
        for (i in ok.indices) if (ok[i] != -1L) { val h = slot(ok[i], keys); keys[h] = ok[i]; vals[h] = ov[i] }
    }
}

/**
 * Trigram with interpolated absolute discounting, backing off to the lexicon unigram. Out-of-lexicon words are one class (UNK) whose
 * probability in each context is learned like any word's; the string itself then pays the character model.
 */
class NgramLm(val lex: Lexicon, val chars: CharModel, private val discount: Double = 0.75) : LanguageModel {
    override val name = "ngram"
    private val bos = 0
    private val unk = lex.size + 1
    private val tri = LongCounter(); private val triCtx = LongCounter(); private val triDist = LongCounter()
    private val bi = LongCounter(); private val biCtx = LongCounter(); private val biDist = LongCounter()
    var trainedTokens = 0L; private set

    private fun id(w: String): Int { val i = lex.indexOf(w); return if (i >= 0) i + 1 else unk }
    private fun k2(a: Int, b: Int) = (a.toLong() shl 18) or b.toLong()
    private fun k3(a: Int, b: Int, c: Int) = (a.toLong() shl 36) or (b.toLong() shl 18) or c.toLong()

    /** One sentence per line, words separated by single spaces. */
    fun train(path: String, maxSentences: Int = Int.MAX_VALUE) {
        var n = 0
        File(path).useLines { lines ->
            for (l in lines) {
                if (n++ >= maxSentences) break
                var a = bos; var b = bos
                for (w in l.split(' ')) {
                    if (w.isEmpty()) continue
                    val c = id(w)
                    val t = k3(a, b, c)
                    if (tri[t] == 0) { triDist.add(k2(a, b)) }
                    tri.add(t); triCtx.add(k2(a, b))
                    val bk = k2(b, c)
                    if (bi[bk] == 0) biDist.add(b.toLong())
                    bi.add(bk); biCtx.add(b.toLong())
                    trainedTokens++
                    a = b; b = c
                }
            }
        }
    }

    private fun pUni(c: Int): Double = if (c == unk) exp(lex.unkLp) else exp(lex.lp[c - 1])

    private fun p(a: Int, b: Int, c: Int): Double {
        val pu = pUni(c)
        val cb = biCtx[b.toLong()]
        val p2 = if (cb > 0) max(bi[k2(b, c)] - discount, 0.0) / cb + discount * biDist[b.toLong()] / cb * pu else pu
        val ct = triCtx[k2(a, b)]
        return if (ct > 0) max(tri[k3(a, b, c)] - discount, 0.0) / ct + discount * triDist[k2(a, b)] / ct * p2 else p2
    }

    fun logProbWord(context: List<String>, w: String): Double {
        val n = context.size
        val b = if (n >= 1) id(context[n - 1]) else bos
        val a = if (n >= 2) id(context[n - 2]) else bos
        val c = id(w)
        val lp = ln(p(a, b, c))
        return if (c == unk) lp + chars.logProb(w) else lp
    }

    override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { logProbWord(context, candidates[it]) }
}
