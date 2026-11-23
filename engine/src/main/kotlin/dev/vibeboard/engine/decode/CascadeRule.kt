// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs

/**
 * The cascade: the decoder with its cheap language model decides; where it is unsure the on-device model rescores a few hypotheses as whole words and
 * the decision rule is applied again with the model's scores. Pure rule, no model and no threads (the app's part is in dev.vibeboard.shadow.CascadeLive).
 * Defined and measured offline (the experiment of 2026-11-22, branch p2-lmexp, `Cascade.kt` of :engine-eval): the numbers below are its tuned values.
 */
object CascadeRule {
    /** hypotheses given to the model: the best [TOP_K] of the decoder's ranking, plus the literal if it is not among them */
    const val TOP_K = 4
    /** unsure = the decoder's decision is closer than this many nats to flipping (default; the knee of the experiment was 2 to 3) */
    const val DEFAULT_THRESHOLD = 2.5
    /** the model's operating point: score = model log probability of the whole word + MODEL_ALPHA x touch log-likelihood; replace the literal if better by MODEL_MARGIN (apostrophe forms: MODEL_APOSTROPHE_MARGIN) */
    const val MODEL_ALPHA = 1.3
    const val MODEL_MARGIN = 3.0
    const val MODEL_APOSTROPHE_MARGIN = 2.0

    private fun norm(s: String) = s.replace("'", "")

    /**
     * Is the decoder's decision for [r] unsure? Either the best hypothesis is less than [t] nats above the runner-up, or the best non-literal hypothesis is
     * within [t] nats of the margin that decides about the literal, on either side ([margin], [unknownMargin] for a literal outside the lexicon (DecodeResult.literalUnknown), [apostropheMargin]: the decoder's own).
     */
    fun unsure(r: DecodeResult, margin: Double, apostropheMargin: Double, t: Double, unknownMargin: Double = margin): Boolean {
        val h = r.ranked
        if (h.size < 2) return false
        val lit = h.firstOrNull { it.isLiteral } ?: return false
        if (h[0].score - h[1].score < t) return true
        val bestOther = h.firstOrNull { !it.isLiteral && it.text != r.literal } ?: return false
        val need = if (norm(bestOther.text) == norm(r.literal)) apostropheMargin else if (r.literalUnknown) unknownMargin else margin
        return abs(bestOther.score - lit.score - need) < t
    }

    /** The hypotheses the model scores: the best [k] of the ranking and the literal. */
    fun candidateSet(r: DecodeResult, k: Int = TOP_K): List<Hypothesis> {
        val set = ArrayList<Hypothesis>(r.ranked.take(k))
        if (set.none { it.isLiteral }) r.ranked.firstOrNull { it.isLiteral }?.let { set += it }
        return set
    }

    /**
     * The decision with the model's scores [lm] (whole-word log probability, one per hypothesis of [set]; not finite = could not be scored): the text to commit,
     * or null if the model could not score the literal (then the decoder's own decision stands).
     */
    fun decide(set: List<Hypothesis>, literal: String, lm: DoubleArray,
               alpha: Double = MODEL_ALPHA, margin: Double = MODEL_MARGIN, apostropheMargin: Double = MODEL_APOSTROPHE_MARGIN): String? {
        val li = set.indexOfFirst { it.isLiteral }
        if (li < 0 || !lm[li].isFinite()) return null
        val sc = DoubleArray(set.size) { lm[it] + alpha * set[it].touchLogLik }
        var bi = -1
        for (i in set.indices) {
            if (set[i].isLiteral || set[i].text == literal || !lm[i].isFinite()) continue
            if (bi < 0 || sc[i] > sc[bi]) bi = i
        }
        if (bi < 0) return literal
        val need = if (norm(set[bi].text) == norm(literal)) apostropheMargin else margin
        return if (sc[bi] - sc[li] > need) set[bi].text else literal
    }
}
