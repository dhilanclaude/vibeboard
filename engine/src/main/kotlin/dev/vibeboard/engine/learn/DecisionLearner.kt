// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.decode.CascadeRule
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The word decision's weights relative to the touch weight 1 ([CascadeRule.decide]): n-gram, the user's own words, the model, the margin for a typed
 * string the lexicon knows ([kWord]) and for one it does not know ([kUnknown]) (three letters or more), and a shift of every short-word margin ([kShort],
 * added to [CascadeRule.SHORT_MARGINS] for one and two letters; for those the class margins do not apply).
 */
data class WordWeights(val ngram: Double, val user: Double, val model: Double, val kWord: Double, val kUnknown: Double, val kShort: Double) {
    fun toArray() = doubleArrayOf(1.0, ngram, user, model, kWord, kUnknown, kShort)
    /** the margin [CascadeRule.decide] takes for a literal of the class (0 for a short literal: its whole margin is in [shortMargins]) */
    fun margin(letters: Int, literalUnknown: Boolean): Double = if (isShort(letters)) 0.0 else if (literalUnknown) kUnknown else kWord
    fun shortMargins(): DoubleArray = DoubleArray(CascadeRule.SHORT_MARGINS.size) { if (it == 0) CascadeRule.SHORT_MARGINS[0] else CascadeRule.SHORT_MARGINS[it] + kShort }

    companion object {
        fun of(a: DoubleArray) = WordWeights(a[1], a[2], a[3], a[4], a[5], a[6])
        /** the public defaults for a model whose profile weighs the n-gram [ngram] and the model [model] */
        fun defaults(ngram: Double = CascadeRule.MIX_NGRAM, model: Double = CascadeRule.MIX_MODEL) =
            WordWeights(ngram, CascadeRule.MIX_USER, model, CascadeRule.MIX_MARGIN, CascadeRule.MIX_MARGIN, 0.0)
        fun letters(s: String) = s.count { it.isLetterOrDigit() }
        fun isShort(letters: Int) = letters >= 1 && letters < CascadeRule.SHORT_MARGINS.size
        /** [CascadeRule.shortMargin] by the count of letters and digits */
        fun shortMargin(letters: Int, margins: DoubleArray) = if (letters >= 1 && letters < margins.size) margins[letters] else 0.0
    }
}

/** One alternative to the typed string, all terms relative to the typed string's own: touch, n-gram background, the user's own words' part, model. */
class Alt(val dTouch: Double, val dBase: Double, val dUser: Double, val dModel: Double, val apostrophe: Boolean)

/**
 * A conditional logit (utility theta . x, the typed string's x = 0) learned online by summing each event's quadratic approximation at the current
 * estimate (the Laplace step of assumed-density filtering): H += w X'(diag p - p p')X, b += w (X'(y - p) + H_i theta). The estimate is the maximum of
 * that sum plus a Gaussian prior around (scale x defaults); the first coordinate is the scale, which no decision depends on, so its prior is weak and
 * the prior's centre follows the current scale. Everything decays with half-life [halfLife] (in event weight). Numbers only.
 */
class LogitSums(val k: Int) {
    val h = DoubleArray(k * k)
    val b = DoubleArray(k)
    var nEff = 0.0
    fun clear() { h.fill(0.0); b.fill(0.0); nEff = 0.0 }

    /** [z]: rows of the alternatives (row 0 the typed string, all zeros); [y] the chosen row; [theta] the current estimate */
    fun add(z: Array<DoubleArray>, y: Int, w: Double, theta: DoubleArray, halfLife: Double) {
        val n = z.size
        val u = DoubleArray(n) { r -> var s = 0.0; for (j in 0 until k) s += z[r][j] * theta[j]; s }
        val m = u.max()
        var tot = 0.0
        for (r in 0 until n) { u[r] = exp(u[r] - m); tot += u[r] }
        for (r in 0 until n) u[r] /= tot
        val mean = DoubleArray(k) { j -> var s = 0.0; for (r in 0 until n) s += u[r] * z[r][j]; s }
        val lam = 0.5.pow(w / halfLife)
        for (i in 0 until k * k) h[i] *= lam
        for (j in 0 until k) b[j] *= lam
        nEff = nEff * lam + w
        // H_i = sum_r p_r (z_r - mean)(z_r - mean)' ; g = z_y - mean
        val hi = DoubleArray(k * k)
        for (r in 0 until n) for (i in 0 until k) { val di = z[r][i] - mean[i]; if (di == 0.0) continue; for (j in 0 until k) hi[i * k + j] += u[r] * di * (z[r][j] - mean[j]) }
        for (i in 0 until k) {
            var ht = 0.0
            for (j in 0 until k) { h[i * k + j] += w * hi[i * k + j]; ht += hi[i * k + j] * theta[j] }
            b[i] += w * (z[y][i] - mean[i] + ht)
        }
    }

    /** the penalised estimate: prior precision [prec] around scale x [centre] (centre[0] = 1) */
    fun solve(prec: DoubleArray, centre: DoubleArray, start: DoubleArray): DoubleArray {
        var s = max(start[0], MIN_SCALE)
        var th = start.copyOf()
        repeat(4) {
            val a = DoubleArray(k * k) { h[it] }
            val rhs = DoubleArray(k) { prec[it] * s * centre[it] + b[it] }
            for (i in 0 until k) a[i * k + i] += prec[i] + 1e-9
            th = gauss(a, rhs, k) ?: return start
            s = th[0].coerceIn(MIN_SCALE, MAX_SCALE)
        }
        th[0] = s
        return th
    }

    companion object {
        const val MIN_SCALE = 0.2
        const val MAX_SCALE = 5.0
        /** solves a x = rhs (a: k x k row-major, overwritten) by elimination with partial pivoting; null if singular */
        fun gauss(a: DoubleArray, rhs: DoubleArray, k: Int): DoubleArray? {
            val x = rhs.copyOf()
            for (c in 0 until k) {
                var p = c
                for (r in c + 1 until k) if (abs(a[r * k + c]) > abs(a[p * k + c])) p = r
                if (abs(a[p * k + c]) < 1e-12) return null
                if (p != c) { for (j in 0 until k) { val t = a[c * k + j]; a[c * k + j] = a[p * k + j]; a[p * k + j] = t }; val t = x[c]; x[c] = x[p]; x[p] = t }
                for (r in c + 1 until k) {
                    val f = a[r * k + c] / a[c * k + c]
                    if (f == 0.0) continue
                    for (j in c until k) a[r * k + j] -= f * a[c * k + j]
                    x[r] -= f * x[c]
                }
            }
            for (c in k - 1 downTo 0) {
                var s = x[c]
                for (j in c + 1 until k) s -= a[c * k + j] * x[j]
                x[c] = s / a[c * k + c]
            }
            return if (x.all { it.isFinite() }) x else null
        }
    }
}

/**
 * The learner of the word decision's weights for one language model (docs/engine-decoder.md, section "Learned decision weights"). Learns from judged words
 * (the word that finally stood is known and is the typed string or one of the alternatives the model scored):
 *  - an event with the user's own signal (restored, picked from the strip, retyped or edited later, taught on the review screen) weighs 1;
 *  - a word that was simply kept weighs [KEPT_WEIGHT], and only where what acted is what the default weights decide: a kept word then never speaks
 *    for a departure from the defaults that acted itself (an unnoticed error counts for whoever acted);
 * then shrinks to the defaults (prior worth [PRIOR_EVENTS] public words), keeps every weight inside its band ([lo], [hi]), moves what a live decision
 * uses ([applied]) at most [STEP] per refresh (every [REFRESH] events) and only after [MIN_EVENTS] events of which [MIN_SIGNALS] had the user's own
 * signal, and falls back to the defaults (and forgets) when, on words where the user acted, the applied weights were right clearly less often than the
 * defaults (the counterfactual monitor).
 */
class WordLearner(val w0: WordWeights) {
    val sums = LogitSums(K)
    /** the current estimate in logit units (scale first) */
    var theta: DoubleArray = w0.toArray()
    /** what a live decision uses (touch weight 1) */
    var applied: DoubleArray = w0.toArray()
    /** decayed weight of events with the user's own signal */
    var signals = 0.0
    var strongEvents = 0L; var keptEvents = 0L; var events = 0L
    /** the monitor: decayed counts of signal events where applied and default decisions differ and the applied (L) / the default (D) was right */
    var monL = 0.0; var monD = 0.0
    var fallbacks = 0L
    /** shadow: decisions the applied weights would change, and whose side the user's final word took (learned, default, neither) */
    var changed = 0L; var changedLearned = 0L; var changedDefault = 0L; var changedNeither = 0L
    val lo: DoubleArray = doubleArrayOf(1.0, 0.05, 0.1, max(0.15, w0.model - 0.2), -0.5, -0.5, -1.0)
    val hi: DoubleArray = doubleArrayOf(1.0, 0.6, 0.9, w0.model + 0.35, 2.0, 2.0, 1.5)

    fun weights(): WordWeights = WordWeights.of(applied)
    fun estimate(): WordWeights = WordWeights.of(bounded(theta))
    fun isDefault(): Boolean = (0 until K).all { applied[it] == w0.toArray()[it] }

    private fun bounded(t: DoubleArray) = DoubleArray(K) { if (it == 0) 1.0 else (t[it] / t[0]).coerceIn(lo[it], hi[it]) }

    /**
     * One judged word: [alts] the alternatives the model scored (relative to the typed string of [letters] letters and digits, which the lexicon does not know when
     * [literalUnknown]); [y] index of the final word among [alts], -1 the typed string; [signal] the user acted on it; [acting] what was committed
     * (same coding; null: something else). Returns what the applied weights decide (same coding), for the caller's shadow log.
     */
    fun observe(alts: List<Alt>, letters: Int, literalUnknown: Boolean, y: Int, signal: Boolean, acting: Int?): Int {
        events++
        val x = features(alts, letters, literalUnknown)
        val d = decideIndex(alts, letters, literalUnknown, w0)
        val a = decideIndex(alts, letters, literalUnknown, weights())
        if (a != d) {
            changed++
            when (y) { a -> changedLearned++; d -> changedDefault++; else -> changedNeither++ }
            if (signal) {
                monL = monL * MON_DECAY + (if (a == y) 1.0 else 0.0)
                monD = monD * MON_DECAY + (if (d == y) 1.0 else 0.0)
            }
        }
        val w = if (signal) 1.0 else if (acting == d) KEPT_WEIGHT else 0.0
        if (w > 0 && x.isNotEmpty()) {
            val z = Array(x.size + 1) { if (it == 0) DoubleArray(K) else x[it - 1] }
            val lam = 0.5.pow(w / HALF_LIFE)
            sums.add(z, y + 1, w, theta, HALF_LIFE)
            if (signal) { strongEvents++; signals = signals * lam + 1.0 } else keptEvents++
        }
        if (events % REFRESH == 0L) refresh()
        return a
    }

    fun prior(): DoubleArray = DoubleArray(K) { PRIOR_EVENTS * FISHER[it] * (if (it == 0) 0.01 else 1.0) }

    /** recomputes the estimate and moves the applied weights a step toward it (or back to the defaults) */
    fun refresh() {
        if (sums.nEff <= 0.0) return
        theta = sums.solve(prior(), w0.toArray(), theta)
        if (monD - monL > 2.0 * sqrt(monL + monD) && monL + monD >= MON_MIN) {
            fallbacks++
            sums.clear(); signals = 0.0; monL = 0.0; monD = 0.0
            theta = w0.toArray(); applied = w0.toArray()
            return
        }
        val target = if (sums.nEff >= MIN_EVENTS && signals >= MIN_SIGNALS) bounded(theta) else w0.toArray()
        applied = DoubleArray(K) { if (it == 0) 1.0 else applied[it] + (target[it] - applied[it]).coerceIn(-STEP[it], STEP[it]) }
    }

    fun clear() {
        sums.clear(); theta = w0.toArray(); applied = w0.toArray(); signals = 0.0; strongEvents = 0; keptEvents = 0; events = 0
        monL = 0.0; monD = 0.0; fallbacks = 0; changed = 0; changedLearned = 0; changedDefault = 0; changedNeither = 0
    }

    /** all state as numbers (see [STORED]) */
    fun encode(): DoubleArray {
        val out = DoubleArray(STORED)
        var i = 0
        for (v in sums.h) out[i++] = v
        for (v in sums.b) out[i++] = v
        for (v in theta) out[i++] = v
        for (v in applied) out[i++] = v
        for (v in doubleArrayOf(sums.nEff, signals, strongEvents.toDouble(), keptEvents.toDouble(), events.toDouble(), monL, monD, fallbacks.toDouble(),
            changed.toDouble(), changedLearned.toDouble(), changedDefault.toDouble(), changedNeither.toDouble())) out[i++] = v
        return out
    }

    fun decode(a: DoubleArray): Boolean {
        if (a.size != STORED || a.any { !it.isFinite() }) return false
        var i = 0
        for (j in sums.h.indices) sums.h[j] = a[i++]
        for (j in sums.b.indices) sums.b[j] = a[i++]
        theta = DoubleArray(K) { a[i + it] }; i += K
        applied = DoubleArray(K) { if (it == 0) 1.0 else a[i + it].coerceIn(lo[it], hi[it]) }; i += K
        sums.nEff = a[i++]; signals = a[i++]; strongEvents = a[i++].toLong(); keptEvents = a[i++].toLong(); events = a[i++].toLong()
        monL = a[i++]; monD = a[i++]; fallbacks = a[i++].toLong()
        changed = a[i++].toLong(); changedLearned = a[i++].toLong(); changedDefault = a[i++].toLong(); changedNeither = a[i++].toLong()
        return true
    }

    companion object {
        const val K = 7
        val NAMES = listOf("touch", "ngram", "user", "model", "k_word", "k_unknown", "k_short")
        /** numbers kept per model: the sums (49 + 7), estimate (7), applied (7), 12 counters */
        const val STORED = K * K + K + K + K + 12
        const val KEPT_WEIGHT = 0.25
        const val HALF_LIFE = 10_000.0
        const val PRIOR_EVENTS = 1600.0
        const val MIN_EVENTS = 150.0
        const val MIN_SIGNALS = 100.0
        const val REFRESH = 100L
        val STEP = doubleArrayOf(0.0, 0.01, 0.01, 0.01, 0.02, 0.02, 0.02)
        const val MON_DECAY = 1.0 - 1.0 / 200.0
        const val MON_MIN = 8.0
        /** information per word about each weight at the defaults (public text with the model in the loop; the user term borrowed from the model's) */
        val FISHER = doubleArrayOf(0.345, 0.973, 0.763, 0.763, 0.00168, 0.00265, 0.00173)
        const val APOSTROPHE_MARGIN = CascadeRule.MIX_APOSTROPHE_MARGIN

        /** the logit's rows: the typed string's terms subtracted, the fixed margins (short words, apostrophe-only forms) in touch nats */
        fun features(alts: List<Alt>, letters: Int, literalUnknown: Boolean): Array<DoubleArray> {
            val short = WordWeights.isShort(letters)
            val off = if (short) CascadeRule.SHORT_MARGINS[letters] else 0.0
            return Array(alts.size) { i ->
                val a = alts[i]
                if (a.apostrophe) doubleArrayOf(a.dTouch - APOSTROPHE_MARGIN, a.dBase, a.dUser, a.dModel, 0.0, 0.0, 0.0)
                else doubleArrayOf(a.dTouch - off, a.dBase, a.dUser, a.dModel,
                    if (!short && !literalUnknown) -1.0 else 0.0, if (!short && literalUnknown) -1.0 else 0.0, if (short) -1.0 else 0.0)
            }
        }

        /** [CascadeRule.decide] on relative terms: the best alternative by score replaces the typed string if it clears its margin; index or -1 */
        fun decideIndex(alts: List<Alt>, letters: Int, literalUnknown: Boolean, w: WordWeights): Int {
            var bi = -1; var bs = Double.NEGATIVE_INFINITY
            for ((i, a) in alts.withIndex()) {
                val s = a.dTouch + w.ngram * a.dBase + w.user * a.dUser + w.model * a.dModel
                if (bi < 0 || s > bs) { bi = i; bs = s }
            }
            if (bi < 0) return -1
            val need = if (alts[bi].apostrophe) APOSTROPHE_MARGIN else w.margin(letters, literalUnknown) + WordWeights.shortMargin(letters, w.shortMargins())
            return if (bs > need) bi else -1
        }
    }
}

/**
 * The key-target decision's gamma (TapField: log p(x | key) + gamma ln P(key | context)), from labelled taps whose nearest competitor is plausible:
 * P(label) = sig(a (lt_label - lt_comp) + c (lnP_label - lnP_comp)); c / a is the likelihood's gamma, which is 1 when the touch model and the prior are
 * calibrated. The default [g0] stays deliberately below that (a wrong flip costs more than a right one gains), so the live gamma is [g0] x c / a
 * (the same caution at the user's own calibration), within [LO]..[HI]. Explicit labels (picked, corrected by the user) weigh 1; labels from a word that
 * was kept or autocorrected weigh [KEPT_WEIGHT], and only where the key that registered is the one the default gamma would choose.
 */
class GammaLearner(val g0: Double = 0.5) {
    val sums = LogitSums(2)
    var theta = doubleArrayOf(1.0, 1.0)
    var applied = g0
    var signals = 0.0
    var strongTaps = 0L; var keptTaps = 0L; var taps = 0L
    var changed = 0L

    fun estimate(): Double = (g0 * theta[1] / theta[0]).coerceIn(LO, HI)

    /** [dTouch] lt_label - lt_comp, [dPrior] lnP_label - lnP_comp; [registered] whether the key that registered is the label; [signal] explicit label */
    fun observe(dTouch: Double, dPrior: Double, signal: Boolean, registeredDefault: Boolean) {
        taps++
        if ((dTouch + applied * dPrior > 0) != (dTouch + g0 * dPrior > 0)) changed++
        val w = if (signal) 1.0 else if (registeredDefault) KEPT_WEIGHT else 0.0
        if (w <= 0) return
        val dp = dPrior.coerceIn(-MAX_PRIOR_NATS, MAX_PRIOR_NATS)
        // two rows: the label (the chosen one) and the competitor, relative to the label
        val z = arrayOf(DoubleArray(2), doubleArrayOf(-dTouch, -dp))
        val lam = 0.5.pow(w / HALF_LIFE)
        sums.add(z, 0, w, theta, HALF_LIFE)
        if (signal) { strongTaps++; signals = signals * lam + 1.0 } else keptTaps++
        if (taps % REFRESH == 0L) refresh()
    }

    fun refresh() {
        if (sums.nEff <= 0.0) return
        theta = sums.solve(doubleArrayOf(PRIOR_TAPS * FISHER[0] * 0.01, PRIOR_TAPS * FISHER[1]), doubleArrayOf(1.0, 1.0), theta)
        val target = if (sums.nEff >= MIN_TAPS && signals >= MIN_SIGNALS) estimate() else g0
        applied = (applied + (target - applied).coerceIn(-STEP, STEP)).coerceIn(LO, HI)
    }

    fun clear() { sums.clear(); theta = doubleArrayOf(1.0, 1.0); applied = g0; signals = 0.0; strongTaps = 0; keptTaps = 0; taps = 0; changed = 0 }

    fun encode(): DoubleArray = doubleArrayOf(*sums.h, *sums.b, theta[0], theta[1], applied, sums.nEff, signals, strongTaps.toDouble(), keptTaps.toDouble(), taps.toDouble(), changed.toDouble())

    fun decode(a: DoubleArray): Boolean {
        if (a.size != STORED || a.any { !it.isFinite() }) return false
        for (j in 0 until 4) sums.h[j] = a[j]
        sums.b[0] = a[4]; sums.b[1] = a[5]; theta = doubleArrayOf(a[6], a[7]); applied = a[8].coerceIn(LO, HI)
        sums.nEff = a[9]; signals = a[10]; strongTaps = a[11].toLong(); keptTaps = a[12].toLong(); taps = a[13].toLong(); changed = a[14].toLong()
        return true
    }

    companion object {
        const val STORED = 15
        const val LO = 0.25
        const val HI = 0.8
        const val KEPT_WEIGHT = 0.1
        const val HALF_LIFE = 20_000.0
        const val PRIOR_TAPS = 1500.0
        const val MIN_TAPS = 300.0
        const val MIN_SIGNALS = 100.0
        const val REFRESH = 200L
        const val STEP = 0.01
        const val MAX_PRIOR_NATS = 6.0
        /** information per contested tap about the touch and the prior coefficient at (1, 1) (synthetic calibrated two-key taps) */
        val FISHER = doubleArrayOf(0.116, 0.057)
    }
}
