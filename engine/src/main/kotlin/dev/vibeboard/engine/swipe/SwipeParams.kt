// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

/**
 * Parameters of the swipe likelihood and of the search. All lengths in key pitches (the width of one letter key). The likelihood part is what a
 * user's kept swipes refine ([SwipeFit]); the search part is a speed / recall trade-off. See docs/engine-swipe.md for the model.
 */
class SwipeParams {
    // resampling
    /** wanted spacing of the resampled trace (and of the discretised word path) */
    var step = 0.25
    var minPoints = 6
    var maxPoints = 96
    /** a trace shorter than this never left its first key: a tap, not a swipe */
    var minLength = 0.6
    /** correlation length of the trace's deviations: each resampled point counts spacing / corr of an independent observation */
    var corr = 1.0

    // likelihood (fitted per user). Defaults: the population fit to the How-We-Swipe "fit" users, rounded (docs/engine-swipe.md, section 2)
    /** mean of the per-swipe global offset of the trace from the word's path (location) */
    var muX = 0.02; var muY = 0.13
    /** sd of the per-swipe global offset */
    var sbX = 0.12; var sbY = 0.16
    /** sd of the local deviations around the offset path (shape) */
    var sX = 0.32; var sY = 0.29
    /** sd of the touch-down point around the first key's via-point (after the global offset) */
    var sStart = 0.34
    /** mean of the touch-down point's deviation beyond the global offset (along-path shifts are invisible to the alignment, so they show here) */
    var startMuX = 0.0; var startMuY = 0.0
    /** lift-off point: mean and sd along the last direction of motion (overshoot > 0, undershoot < 0) and sd across it */
    var endShift = 0.28; var sAlong = 0.46; var sPerp = 0.33
    /** corner cutting: an interior via-point is pulled this fraction of the way toward the chord of its neighbours */
    var kappa = 0.0
    /** probabilities of the alignment moves per resampled point: stay on the path state, advance 1, 2 or 3 states */
    var trans = doubleArrayOf(0.18, 0.76, 0.03, 0.03)
    /** per-key via-point offsets (a..z) */
    var keyDx = DoubleArray(26); var keyDy = DoubleArray(26)

    // combination and search
    /** weight of the trace log-likelihood against the language model's log probability */
    var alpha = 0.5
    /** sd of the search's emission (wider than the rescoring model: the search does not know corner cuts) */
    var searchSigma = 0.6
    /** robust search emission: a point costs at most this (in squared-sigma units / 2) times its weight, so a few stray points do not drop the right word; 0 = off */
    var searchCap = 0.0
    /** live tokens per trace point */
    var beam = 600
    /** tokens worse than the best by more than this (nats of tempered likelihood) are dropped */
    var prune = 12.0
    /** share of the subtree's best unigram probability added to the pruning score (language look-ahead) */
    var lookahead = 1.0
    /** words kept from the search for rescoring: the best [shortlist] by likelihood plus the best [shortlist] by likelihood and unigram */
    var shortlist = 32
    /** alignment passes in rescoring: 1 = offset prior mean; 2 = realign with the estimated offset */
    var iters = 1

    fun copy(): SwipeParams = parse(toText())

    fun toText(): String = buildString {
        fun d(k: String, v: Double) = append(k).append('=').append(v).append('\n')
        fun i(k: String, v: Int) = append(k).append('=').append(v).append('\n')
        fun a(k: String, v: DoubleArray) = append(k).append('=').append(v.joinToString(",")).append('\n')
        d("step", step); i("minPoints", minPoints); i("maxPoints", maxPoints); d("minLength", minLength); d("corr", corr)
        d("muX", muX); d("muY", muY); d("sbX", sbX); d("sbY", sbY); d("sX", sX); d("sY", sY); d("sStart", sStart); d("startMuX", startMuX); d("startMuY", startMuY)
        d("endShift", endShift); d("sAlong", sAlong); d("sPerp", sPerp); d("kappa", kappa); a("trans", trans); a("keyDx", keyDx); a("keyDy", keyDy)
        d("alpha", alpha); d("searchSigma", searchSigma); d("searchCap", searchCap); i("beam", beam); d("prune", prune); d("lookahead", lookahead); i("shortlist", shortlist); i("iters", iters)
    }

    /** Sets one parameter from text (the names of [toText]); false if the name is unknown. */
    fun set(k: String, v: String): Boolean {
        fun arr() = v.split(',').map { it.trim().toDouble() }.toDoubleArray()
        when (k) {
            "step" -> step = v.toDouble(); "minPoints" -> minPoints = v.toInt(); "maxPoints" -> maxPoints = v.toInt()
            "minLength" -> minLength = v.toDouble(); "corr" -> corr = v.toDouble()
            "muX" -> muX = v.toDouble(); "muY" -> muY = v.toDouble(); "sbX" -> sbX = v.toDouble(); "sbY" -> sbY = v.toDouble()
            "sX" -> sX = v.toDouble(); "sY" -> sY = v.toDouble(); "sStart" -> sStart = v.toDouble(); "startMuX" -> startMuX = v.toDouble(); "startMuY" -> startMuY = v.toDouble()
            "endShift" -> endShift = v.toDouble(); "sAlong" -> sAlong = v.toDouble(); "sPerp" -> sPerp = v.toDouble()
            "kappa" -> kappa = v.toDouble()
            "trans" -> { val t = arr(); require(t.size == 4); trans = t }
            "keyDx" -> { val t = arr(); require(t.size == 26); keyDx = t }
            "keyDy" -> { val t = arr(); require(t.size == 26); keyDy = t }
            "alpha" -> alpha = v.toDouble(); "searchSigma" -> searchSigma = v.toDouble(); "searchCap" -> searchCap = v.toDouble(); "beam" -> beam = v.toInt()
            "prune" -> prune = v.toDouble(); "lookahead" -> lookahead = v.toDouble(); "shortlist" -> shortlist = v.toInt(); "iters" -> iters = v.toInt()
            else -> return false
        }
        return true
    }

    companion object {
        fun parse(text: String): SwipeParams {
            val p = SwipeParams()
            for (l in text.lines()) {
                val s = l.trim(); if (s.isEmpty() || s.startsWith("#") || '=' !in s) continue
                p.set(s.substringBefore('=').trim(), s.substringAfter('=').trim())
            }
            return p
        }
    }
}
