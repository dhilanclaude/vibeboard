// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs

/**
 * The cascade: the decoder with its cheap language model decides; where it is unsure the on-device model rescores a few hypotheses as whole words and
 * the decision rule is applied again with the model's scores. Pure rule, no model and no threads (the app's part is in dev.vibeboard.shadow.CascadeLive).
 * Defined and measured offline (the experiment of 2026-11-22, branch p2-lmexp, `Cascade.kt` of :engine-eval): the numbers below are its tuned values.
 * Since rule version 4 the decision with the model's scores is the mixture [decide] (touch, the decoder's language model and the model together, section 25 of
 * docs/engine-decoder.md); the model's own operating point of the first cascade is [decideModelOnly]. [decide] is meant for every word whose hypotheses the
 * model has scored in time, not only for the unsure ones: that is where most of its gain is.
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
     * within [t] nats of the margin that decides about the literal, on either side ([margin], [unknownMargin] for a literal outside the lexicon (DecodeResult.literalUnknown), [apostropheMargin]: the decoder's own). The window sits on the margin the decision uses: for a literal of one or two letters it includes [shortMargins] (not for an apostrophe-only form), as in the decoder.
     */
    fun unsure(r: DecodeResult, margin: Double, apostropheMargin: Double, t: Double, unknownMargin: Double = margin, shortMargins: DoubleArray = SHORT_MARGINS): Boolean {
        val h = r.ranked
        if (h.size < 2) return false
        val lit = h.firstOrNull { it.isLiteral } ?: return false
        if (h[0].score - h[1].score < t) return true
        val bestOther = h.firstOrNull { !it.isLiteral && it.text != r.literal } ?: return false
        val need = if (norm(bestOther.text) == norm(r.literal)) apostropheMargin
            else (if (r.literalUnknown) unknownMargin else margin) + shortMargin(r.literal, shortMargins)
        return abs(bestOther.score - lit.score - need) < t
    }

    /** The hypotheses the model scores: the best [k] of the ranking and the literal. */
    fun candidateSet(r: DecodeResult, k: Int = TOP_K): List<Hypothesis> {
        val set = ArrayList<Hypothesis>(r.ranked.take(k))
        if (set.none { it.isLiteral }) r.ranked.firstOrNull { it.isLiteral }?.let { set += it }
        return set
    }

    /**
     * The mixture (rule version 4, docs/engine-decoder.md section 25): score = touch log-likelihood (weight 1, taken at face value) + [MIX_NGRAM] x the decoder's
     * language-model score of the hypothesis ([Hypothesis.lmLogProb]: the n-gram, or the unigram fallback) + [MIX_MODEL] x the model's whole-word log probability.
     * Fitted on public text with the model in the loop (feature dump of :engine-eval, conditional logit and words-right grid agree): the model's weight is well
     * below the touch weight, and the n-gram keeps a small weight next to it. No dependence on how much context the model had was found.
     */
    const val MIX_NGRAM = 0.2
    const val MIX_MODEL = 0.45
    /**
     * replace the literal if the best other hypothesis scores more than this above it (touch nats; one margin for every kind of literal: separate ones did not
     * help). 0 up to rule version 15; 0.5 since 16 (section "Slips"): with the slip share in the touch term a single clean tap on a neighboring key no longer
     * vetoes a replacement, and the half nat keeps the number of real words wrongly replaced at or below what it was, for every simulated typist and both models.
     */
    const val MIX_MARGIN = 0.5
    /** for apostrophe-only forms: the decoder's apostrophe margin at its touch weight (2.0 / 1.6) */
    const val MIX_APOSTROPHE_MARGIN = 1.25

    /**
     * Since rule version 5 (docs/engine-decoder.md, section "The user's words in the mixture"): what the user's own words add to the decoder's language-model
     * score ([Hypothesis.lmLogProb] - [Hypothesis.lmBase]: the personal store's weight, the stored frequency of a user word, the protection of a typed string the
     * user's dictionaries know) is weighed [MIX_USER] instead of [MIX_NGRAM]. Fitted on public writers with a simulated store and the model in the loop (words
     * wrong, development writers; judged on held-out writers). Letting the model abstain on user words as well gained nothing on top of it.
     */
    const val MIX_USER = 0.5

    /**
     * Since rule version 8 (docs/engine-decoder.md, section "Short words"): the model is asked about words from two letters, and replacing a literal of one
     * or two letters needs [SHORT_MARGINS][letters] touch nats more than [MIX_MARGIN] (apostrophe-only forms keep [MIX_APOSTROPHE_MARGIN]). Chosen on public
     * text with the model in the loop and must-stay short strings (abbreviations, interjections, single letters used as variables or initials) mixed in.
     */
    val SHORT_MARGINS = doubleArrayOf(0.0, 2.5, 1.0)

    /**
     * Since rule version 23 (docs/engine-decoder.md, section "The model for one-letter words"): the model is asked about a ONE-letter literal where the decoder is
     * unsure, with this threshold (nats; two letters and more: the cascade's own threshold, 2.5). One letter is cheap to decide wrongly both ways: the decoder alone
     * changed 4.5 % of single letters typed as meant in mathematical prose (f to of, s to a, q to a) and the model, asked, keeps them (0.4 %) while it repairs
     * nearly as many slips (j to I, s to a). Chosen on public text with simulated typists (mathematical abstracts and forum text, casual and own text): at 6 nats
     * the answers equal asking about every one-letter token, for 0.4 to 9 requests per 100 words.
     */
    const val ONE_LETTER_THRESHOLD = 6.0

    /**
     * Whether the model is asked about a typed string of [letters] letters: never when it has none; a lone letter only where the decoder is [unsureOneLetter]
     * (threshold [ONE_LETTER_THRESHOLD]); two letters or more where the decoder is [unsure], and where [everyWordReady] (every-word asking on and a model ready).
     */
    fun asks(letters: Int, unsure: Boolean, unsureOneLetter: Boolean, everyWordReady: Boolean): Boolean =
        if (letters < 1) false else if (letters == 1) unsureOneLetter else unsure || everyWordReady

    /** the extra margin of [margins] for replacing [literal] (by its letters and digits; none beyond the array) */
    fun shortMargin(literal: String, margins: DoubleArray = SHORT_MARGINS): Double {
        val n = literal.count { it.isLetterOrDigit() }
        return if (n >= 1 && n < margins.size) margins[n] else 0.0
    }

    /** The mixture's score; [lmBase] (default: [lmLogProb], no user part) is the background's share of [lmLogProb], weighed [ngramWeight]; the rest is weighed [userWeight]. */
    fun mixScore(touchLogLik: Double, lmLogProb: Double, model: Double, ngramWeight: Double = MIX_NGRAM, modelWeight: Double = MIX_MODEL,
                 lmBase: Double = lmLogProb, userWeight: Double = MIX_USER): Double =
        touchLogLik + ngramWeight * lmBase + userWeight * (lmLogProb - lmBase) + modelWeight * model

    /**
     * The decision with the model's scores [lm] (whole-word log probability, one per hypothesis of [set]; not finite = could not be scored), by the mixture
     * [mixScore]: the text to commit, or null if the model could not score the literal (then the decoder's own decision stands).
     */
    fun decide(set: List<Hypothesis>, literal: String, lm: DoubleArray, ngramWeight: Double = MIX_NGRAM, modelWeight: Double = MIX_MODEL,
               margin: Double = MIX_MARGIN, apostropheMargin: Double = MIX_APOSTROPHE_MARGIN, userWeight: Double = MIX_USER,
               shortMargins: DoubleArray = SHORT_MARGINS, eagerRelief: Double = 0.0): String? {
        val li = set.indexOfFirst { it.isLiteral }
        if (li < 0 || !lm[li].isFinite()) return null
        val sc = DoubleArray(set.size) { mixScore(set[it].touchLogLik, set[it].lmLogProb, lm[it], ngramWeight, modelWeight, set[it].lmBase, userWeight) }
        return pick(set, literal, lm, sc, li, margin + shortMargin(literal, shortMargins), apostropheMargin, eagerRelief)
    }


    /** What [decideLead] found: the text [decide] returns and how far the best other reading is past the margin it needed (positive: it replaced the typed string; null: there was no other reading). */
    class Lead(val text: String, val over: Double?)

    /**
     * [decide] with the number the decision turned on, for the comparison of two models (numbers only): the mixture score of the best other reading minus that of the
     * literal minus the margin it needed. Same weights, same rule, the same text as [decide] (which returns this text).
     */
    fun decideLead(set: List<Hypothesis>, literal: String, lm: DoubleArray, ngramWeight: Double = MIX_NGRAM, modelWeight: Double = MIX_MODEL,
                   margin: Double = MIX_MARGIN, apostropheMargin: Double = MIX_APOSTROPHE_MARGIN, userWeight: Double = MIX_USER,
                   shortMargins: DoubleArray = SHORT_MARGINS, eagerRelief: Double = 0.0): Lead? {
        val li = set.indexOfFirst { it.isLiteral }
        if (li < 0 || !lm[li].isFinite()) return null
        val sc = DoubleArray(set.size) { mixScore(set[it].touchLogLik, set[it].lmLogProb, lm[it], ngramWeight, modelWeight, set[it].lmBase, userWeight) }
        var bi = -1
        for (i in set.indices) {
            if (set[i].isLiteral || set[i].blocked || set[i].text == literal || !lm[i].isFinite()) continue
            if (bi < 0 || sc[i] > sc[bi]) bi = i
        }
        if (bi < 0) return Lead(literal, null)
        val need = if (norm(set[bi].text) == norm(literal)) apostropheMargin else margin + shortMargin(literal, shortMargins) - (if (set[bi].commonSplit) eagerRelief else 0.0)
        val over = sc[bi] - sc[li] - need
        return Lead(if (over > 0) set[bi].text else literal, over)
    }
    /**
     * The model's own operating point (rule versions up to 3): model log probability + [alpha] x touch, margin [margin]; kept for comparisons
     * (it is worse than [decide] on public text when the model is asked for every word, and no better where the decoder is unsure).
     */
    fun decideModelOnly(set: List<Hypothesis>, literal: String, lm: DoubleArray,
               alpha: Double = MODEL_ALPHA, margin: Double = MODEL_MARGIN, apostropheMargin: Double = MODEL_APOSTROPHE_MARGIN): String? {
        val li = set.indexOfFirst { it.isLiteral }
        if (li < 0 || !lm[li].isFinite()) return null
        val sc = DoubleArray(set.size) { lm[it] + alpha * set[it].touchLogLik }
        return pick(set, literal, lm, sc, li, margin, apostropheMargin)
    }

    private fun pick(set: List<Hypothesis>, literal: String, lm: DoubleArray, sc: DoubleArray, li: Int, margin: Double, apostropheMargin: Double, eagerRelief: Double = 0.0): String {
        var bi = -1
        for (i in set.indices) {
            if (set[i].isLiteral || set[i].blocked || set[i].text == literal || !lm[i].isFinite()) continue
            if (bi < 0 || sc[i] > sc[bi]) bi = i
        }
        if (bi < 0) return literal
        val need = if (norm(set[bi].text) == norm(literal)) apostropheMargin else margin - (if (set[bi].commonSplit) eagerRelief else 0.0)
        return if (sc[bi] - sc[li] > need) set[bi].text else literal
    }
}
