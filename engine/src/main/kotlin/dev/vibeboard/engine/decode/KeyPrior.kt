// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * The language model's probability summed over the lexicon words below a trie node, in a given context: what the key prior needs to turn the
 * decoder's prefix hypotheses into a distribution of the next letter. One instance per thread.
 */
interface SubtreeMass {
    /** sets the previous words (lower case, oldest first); cheap when they did not change */
    fun prepare(context: List<String>)
    /** sum of P(w | context) over the words of the subtree of [node] */
    fun mass(node: Int): Double
    /** P(w | context) of the word that ends at [node], 0 if none does */
    fun word(node: Int): Double
    /** ln P(a word outside the lexicon that begins with [prefix] | context) */
    fun unknownPrefixLog(prefix: String): Double

    companion object {
        /** the exact sums for the bundled n-gram and the unigram, the personal weight on top of either; any other model is treated as its unigram (lexicon counts) */
        fun of(lm: LanguageModel, lex: Lexicon, chars: CharModel): SubtreeMass = when (lm) {
            is AssetLm -> lm.subtreeMass()
            is dev.vibeboard.engine.personal.PersonalLm -> dev.vibeboard.engine.personal.PersonalMass(of(lm.base, lex, chars), lm, lex)
            else -> UnigramMass(lex, chars)
        }
    }
}

/** Sums of a fixed unigram (the lexicon's counts, or a user-word trie's stored frequencies): the context is ignored. */
class UnigramMass(private val lex: Lexicon, private val chars: CharModel?) : SubtreeMass {
    private val sums = DoubleArray(lex.nodeCount).also { s ->
        for (k in lex.nodeCount - 1 downTo 0) {
            val w = lex.wordOf[k]
            if (w >= 0) s[k] += exp(lex.lp[w])
            if (k > 0) s[lex.parent[k]] += s[k]
        }
    }
    override fun prepare(context: List<String>) {}
    override fun mass(node: Int) = sums[node]
    override fun word(node: Int) = lex.wordOf[node].let { if (it < 0) 0.0 else exp(lex.lp[it]) }
    override fun unknownPrefixLog(prefix: String) = lex.unkLp + (chars?.prefixLogProb(prefix) ?: Double.NEGATIVE_INFINITY)
}

/**
 * Shape of the key prior. The defaults are generic round values: they are not fitted to anyone's typing.
 */
class KeyPriorParams(
    /** the share of the flat component never goes below this: a word outside every dictionary stays typable letter by letter */
    val unknownFloor: Double = 0.05,
    /** within the flat component: the share of the end of the word (space and punctuation) and of the ten digits together */
    val flatEnd: Double = 0.15,
    val flatDigits: Double = 0.02,
    /** the end of a word, split between the space and the common punctuation (period, comma, question mark, exclamation mark) */
    val endSpace: Double = 0.88, val endPeriod: Double = 0.06, val endComma: Double = 0.04, val endQuestion: Double = 0.01, val endExclaim: Double = 0.01,
    /** prefix hypotheses weaker than the best one by more than this many nats are left out (they add nothing measurable) */
    val dropNats: Double = 14.0,
)

/**
 * P(next key | the taps of the word so far, the previous words): a distribution over [CODES] (letters, digits, space, common punctuation).
 * Immutable. [unknownShare] is the weight of the flat component (the word is none the decoder knows); [touches] the taps it was computed from.
 */
class KeyPrior(private val p: DoubleArray, val unknownShare: Double, val touches: Int, val modelMarks: Boolean = false) {
    fun prob(code: Int): Double { val i = indexOf(code); return if (i < 0) 0.0 else p[i] }
    fun logProb(code: Int): Double = ln(prob(code))
    fun sum(): Double = p.sum()
    /** the same distribution, unknown share and taps (the key-target view reuses a picture when nothing it depends on changed) */
    fun sameAs(o: KeyPrior): Boolean = this === o || (unknownShare == o.unknownShare && touches == o.touches && modelMarks == o.modelMarks && p.contentEquals(o.p))
    /** the most likely code and its probability */
    fun best(): Int { var b = 0; for (i in p.indices) if (p[i] > p[b]) b = i; return CODES[b] }
    /** a copy with the probabilities of [codes] replaced by [probs] (the others unchanged, not renormalised; the punctuation keys of the decision function) */
    fun withProbs(codes: IntArray, probs: DoubleArray): KeyPrior { val q = p.copyOf(); for (i in codes.indices) { val j = indexOf(codes[i]); if (j >= 0) q[j] = probs[i] }; return KeyPrior(q, unknownShare, touches, modelMarks) }
    /**
     * A copy whose comma, period and space bar take the language model's word-end odds [comma], [period], [space] (probabilities of the model's next token after the typed word: a token that begins
     * with that mark, a token that begins a new word; floored at [PunctuationPrior.BASE] for the marks), the others unchanged; [modelMarks] is true (the allowance of [TapFieldParams.markLead] reads it).
     */
    fun withModelMarks(comma: Double, period: Double, space: Double): KeyPrior {
        val q = p.copyOf()
        q[indexOf(','.code)] = maxOf(comma, PunctuationPrior.BASE); q[indexOf('.'.code)] = maxOf(period, PunctuationPrior.BASE); q[indexOf(SPACE)] = maxOf(space, PunctuationPrior.BASE)
        return KeyPrior(q, unknownShare, touches, true)
    }

    /**
     * A copy with the comma, period and space entries set back to [comma], [period], [space] (the values the prior had before [withModelMarks] replaced them) and no [modelMarks]: the decision the key
     * would have had without the language model's word-end odds (the shadow counters of docs section 135 replay it while the switch is on).
     */
    fun withoutModelMarks(comma: Double, period: Double, space: Double): KeyPrior {
        val q = p.copyOf()
        q[indexOf(','.code)] = comma; q[indexOf('.'.code)] = period; q[indexOf(SPACE)] = space
        return KeyPrior(q, unknownShare, touches, false)
    }

    companion object {
        val CODES: IntArray = (('a'..'z').map { it.code } + ('0'..'9').map { it.code } + listOf(32, '.'.code, ','.code, '?'.code, '!'.code)).toIntArray()
        private val INDEX = IntArray(128) { -1 }.also { a -> CODES.forEachIndexed { i, c -> a[c] = i } }
        const val SPACE = 32
        fun indexOf(code: Int): Int = if (code in 0..127) INDEX[code] else -1
        private const val LETTERS = 26
        private const val END = 36   // index of the space; the punctuation follows

        /** the flat component: letters alike, digits alike, the end of a word split as [KeyPriorParams] says */
        fun flat(kp: KeyPriorParams, touches: Int = 0): KeyPrior = mix(DoubleArray(CODES.size), 0.0, 1.0, kp, touches)

        /**
         * [lexNext]: unnormalized weights of the next letters (indices 0..25) and of the end of the word (index [END]) from the lexicon hypotheses;
         * [lexTotal] their sum; [unknown] the share of the flat component (already floored).
         */
        internal fun mix(lexNext: DoubleArray, lexTotal: Double, unknown: Double, kp: KeyPriorParams, touches: Int): KeyPrior {
            val u = if (lexTotal > 0 && lexTotal.isFinite()) unknown.coerceIn(0.0, 1.0) else 1.0
            val out = DoubleArray(CODES.size)
            val endShares = doubleArrayOf(kp.endSpace, kp.endPeriod, kp.endComma, kp.endQuestion, kp.endExclaim)
            val es = endShares.sum()
            val flatLetter = (1 - kp.flatEnd - kp.flatDigits) / LETTERS
            for (i in 0 until LETTERS) out[i] = u * flatLetter + (if (u < 1) (1 - u) * lexNext[i] / lexTotal else 0.0)
            for (i in LETTERS until END) out[i] = u * kp.flatDigits / 10
            val end = u * kp.flatEnd + (if (u < 1) (1 - u) * lexNext[END] / lexTotal else 0.0)
            for (j in endShares.indices) out[END + j] = end * endShares[j] / es
            return KeyPrior(out, u, touches)
        }
    }
}

/**
 * The tap decision with a key prior. [gamma] weighs the prior; [capNats] bounds what it can contribute (a key is penalized by at most this many
 * nats against the most likely one, so only keys whose touch likelihood is within [capNats] of the best can ever win); [core] is the fraction of
 * a printed cell's half width and half height inside which a tap always keeps the static decision; for a key wider than [PriorRule.WIDE_KEY] letter
 * cells (the space bar) the whole width below a top band of the same relative depth ([PriorRule.inCore]).
 * [reach] (in letter pitches): the prior may only choose a key whose cell lies within this distance of the touch point (or the printed or the static
 * key itself): a tap can only have been aimed at a key it is next to. Infinite: any candidate (the rule before; the simulations' default).
 */
class PriorRuleParams(val gamma: Double = 1.0, val capNats: Double = 3.0, val core: Double = 0.5, val reach: Double = Double.POSITIVE_INFINITY)

object PriorRule {
    /** a key wider than this many letter cells (the space bar) has a core that spans its whole width: see [inCore] */
    const val WIDE_KEY = 1.5

    /**
     * Whether a tap at ([x], [y]) in the printed cell [printed] is in its core, where the prior never acts. A key up to [WIDE_KEY] letter cells wide
     * ([pitch] = one letter cell; letters, digits): the central [core] fraction of its half width and half height, as always, i.e. at least
     * (1 - [core]) / 2 of its width from its left and right edges and of its height from its top and bottom edges. A wider key (the space bar): every
     * tap at least (1 - [core]) / 2 of its height below its top edge, across the whole width. Its competitors are the keys above it, across the top
     * edge; the keys beside it are function or punctuation keys, which the prior never chooses. The central half of a five-cell bar left its outer
     * ends (more than a cell on each side) open to the letters above when the space was unlikely (a second space, a space at a word start).
     */
    fun inCore(x: Double, y: Double, printed: Key, pitch: Double, core: Double): Boolean {
        if (printed.w > WIDE_KEY * pitch) return y - (printed.cy - printed.h / 2) >= (1 - core) / 2 * printed.h
        return Math.abs(x - printed.cx) <= core * printed.w / 2 && Math.abs(y - printed.cy) <= core * printed.h / 2
    }

    /**
     * The key for a tap at ([x], [y]) (keyboard px). [static] is what the keyboard decides without a prior (the personal hit regions); [printed] the
     * printed key under the tap; [cands] the codes the prior may choose between (letters, digits, the space bar: never a function or punctuation key).
     * The prior only acts where it changes the touch model's own choice: with a flat prior, or where the prior and the touch model agree, the
     * static decision stands, so the rule composes with whatever the static regions are. Returns [static] for any tap outside [cands] or in a core.
     */
    fun decide(x: Double, y: Double, static: Int, printed: Key, prior: KeyPrior, touch: TouchModel, cands: IntArray, p: PriorRuleParams): Int =
        decide(x, y, static, printed, prior, touch, cands, p, null)

    /**
     * [decide], and if [why] (size >= 2) is given, what it weighed: why[0] the touch model's own choice, why[1] the choice with the prior (both -1 when
     * the rule returned [static] before weighing: outside [cands], in a core, no prior). For a debug view that samples the rule: these are the smooth
     * inputs of the last step, so a block of taps where they and [static] do not change gets one answer.
     */
    fun decide(x: Double, y: Double, static: Int, printed: Key, prior: KeyPrior, touch: TouchModel, cands: IntArray, p: PriorRuleParams, why: IntArray?): Int {
        if (why != null) { why[0] = -1; why[1] = -1 }
        if (indexIn(cands, printed.code) < 0 || indexIn(cands, static) < 0) return static
        if (inCore(x, y, printed, touch.geometry.pitch, p.core)) return static
        var maxLp = Double.NEGATIVE_INFINITY
        for (c in cands) maxLp = max(maxLp, prior.logProb(c))
        if (maxLp == Double.NEGATIVE_INFINITY) return static
        var k0 = -1; var b0 = Double.NEGATIVE_INFINITY; var k1 = -1; var b1 = Double.NEGATIVE_INFINITY
        for (c in cands) {
            val l = touch.logDensity(c, x, y)
            if (l > b0) { b0 = l; k0 = c }
            if (c != printed.code && c != static && !near(touch.geometry, c, x, y, p.reach)) continue   // only a key next to the touch can be chosen
            val s = l + max(p.gamma * (prior.logProb(c) - maxLp), -p.capNats)
            if (s > b1) { b1 = s; k1 = c }
        }
        if (why != null) { why[0] = k0; why[1] = k1 }
        return if (k1 == k0 || k1 < 0) static else k1
    }

    /**
     * Whether the cell of [code] lies within [reach] letter pitches of the touch (Euclidean distance from the point to the nearest point of the
     * cell). With reach 1: from a letter's non-core part its neighbors across the nearer borders and corners (a key two over in the same row is at
     * least one pitch away); from the space bar's top band (a quarter of a row deep) the letters of the bottom row above and beside the touch, never
     * the row above them (more than one row height = 1.28 pitches up).
     */
    fun near(g: KeyboardGeometry, code: Int, x: Double, y: Double, reach: Double): Boolean {
        if (reach == Double.POSITIVE_INFINITY) return true
        val k = g.byCode[code] ?: return false
        val dx = max(max(k.cx - k.w / 2 - x, x - (k.cx + k.w / 2)), 0.0)
        val dy = max(max(k.cy - k.h / 2 - y, y - (k.cy + k.h / 2)), 0.0)
        val r = reach * g.pitch
        return dx * dx + dy * dy <= r * r
    }

    private fun indexIn(a: IntArray, v: Int): Int { for (i in a.indices) if (a[i] == v) return i; return -1 }
}
