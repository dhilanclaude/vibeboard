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
 * added to [CascadeRule.SHORT_MARGINS] for one and two letters). A literal of one or two letters needs [kWord] plus its short margin, as the rule without
 * learned weights needs its margin plus the short margin (rule 28; before, the learned path left [kWord] out and replaced short words 0.5 nats more easily).
 */
data class WordWeights(val ngram: Double, val user: Double, val model: Double, val kWord: Double, val kUnknown: Double, val kShort: Double) {
    fun toArray() = doubleArrayOf(1.0, ngram, user, model, kWord, kUnknown, kShort)
    /** the margin [CascadeRule.decide] takes for a literal of the class ([kWord] for a short literal, whose short margin [shortMargins] comes on top, as in the rule without learned weights) */
    fun margin(letters: Int, literalUnknown: Boolean): Double = if (literalUnknown && !isShort(letters)) kUnknown else kWord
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
 * the prior's center follows the current scale. Everything decays with half-life [halfLife] (in event weight). Numbers only.
 */
class LogitSums(val k: Int) {
    val h = DoubleArray(k * k)
    val b = DoubleArray(k)
    var nEff = 0.0
    fun clear() { h.fill(0.0); b.fill(0.0); nEff = 0.0 }

    /**
     * [z]: rows of the alternatives (row 0 the typed string, all zeros); [y] the chosen row; [theta] the current estimate. A negative [w] with an infinite
     * [halfLife] takes an earlier event back exactly (same [z], [y], [theta] and the weight it was added with).
     */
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

    /** the penalized estimate: prior precision [prec] around scale x [center] (center[0] = 1) */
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

    /** the posterior covariance column [col] (prior + sums), or null if singular */
    fun covarianceColumn(prec: DoubleArray, col: Int): DoubleArray? {
        val a = DoubleArray(k * k) { h[it] }
        for (i in 0 until k) a[i * k + i] += prec[i] + 1e-9
        return gauss(a, DoubleArray(k) { if (it == col) 1.0 else 0.0 }, k)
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

/** What the data screen shows for one learned weight (numbers only): the estimate with its spread, the default, and what acts. */
class WeightEvidence(val name: String, val default: Double, val estimate: Double, val low: Double, val high: Double, val se: Double, val applied: Double)

/** What one learned event added, so that a later label of the same event (taught on the review screen) can take it back first. */
class Receipt(val z: Array<DoubleArray>, val y: Int, val wLow: Double, val wHigh: Double, val thetaLow: DoubleArray, val thetaHigh: DoubleArray, val epoch: Int)

/**
 * The learner of the word decision's weights for one language model and one version of the decision rule (docs/engine-decoder.md, section "Learned decision
 * weights", reviewed in section "Learner review"). What it estimates, and what it does not:
 *  - the estimand: how much the n-gram, the user's own words and the model weigh against the touch term, as ratios to the touch weight (a decision depends
 *    on nothing else). The margins stay at their defaults: a margin is a deliberate protection of typed words, a choice of risk and not a fact about the
 *    writer, and a conditional logit would pull it to the point where right and wrong replacements are equally likely (the public text's own fit lies 0.3 to
 *    1.5 nats below the defaults). The logit still carries the margins so that the three weights are estimated next to a typed-string bonus; they are fitted
 *    around the public text's values ([K_PUBLIC]) and only shown.
 *  - which events speak: only words that the DEFAULT weights decided ([observe]'s `acting` is what the default rule decides). Then what acted does not
 *    depend on the learned weights and the learner never trains on its own decisions (selection on the covariates only, which a conditional model tolerates).
 *  - what each label tier tells: a kept word says "right" unless the user missed an error (then it is a wrong label for the acting rule's choice); a noticed
 *    error (restored, picked, corrected later, taught) says what the user meant, but only errors get noticed. The share q of errors that get noticed is not known,
 *    so there are two estimators, one for each end of it: a noticed error weighs 1 (q = 0.9: every error is noticed, a kept word is trusted as it stands) or
 *    [R_HIGH] (q = 0.25: a noticed error stands for four), kept words weigh 1. A weight moves only to the value of the two that lies nearer the default, and not at
 *    all if the two disagree about its side. Whatever q is, that value is no further from the default than the truth.
 * then shrinks to the defaults (prior worth [PRIOR_EVENTS] public words), keeps every weight inside its band ([lo], [hi]), moves what a live decision uses
 * ([applied]) at most [STEP] per refresh (every [REFRESH] events) and only after [MIN_EVENTS] events of which [MIN_SIGNALS] were noticed errors, and falls back to
 * the defaults (and forgets) when, on events where the learned and the default decision differ, the rule that acted was flagged by the user clearly more often
 * when it was the learned one than when it was the default (the counterfactual monitor: the two rates are of the same kind, noticed errors per contested event).
 */
class WordLearner(val w0: WordWeights) {
    /** the label model where a noticed error weighs [R_LOW] and the one where it weighs [R_HIGH] */
    val sums = LogitSums(K)
    val sumsHigh = LogitSums(K)
    /** the current estimates in logit units (scale first), for the two label models */
    var theta: DoubleArray = centre()
    var thetaHigh: DoubleArray = centre()
    /** what a live decision uses (touch weight 1) */
    var applied: DoubleArray = w0.toArray()
    /** what the estimate supports now (used to find the contested events); the defaults until there is evidence */
    var target: WordWeights = w0
    /** decayed weight of noticed errors (the user's own signal that the acting rule was wrong) */
    var signals = 0.0
    var strongEvents = 0L; var keptEvents = 0L; var events = 0L
    /** words the default rule did not decide (not learned) */
    var skipped = 0L
    /** the monitor: decayed counts of contested events by the rule that acted (default / learned) and how many of those the user flagged as wrong */
    var monDefaultN = 0.0; var monDefaultErr = 0.0; var monLearnedN = 0.0; var monLearnedErr = 0.0
    var fallbacks = 0L
    /** shadow: decisions the applied weights would change, and whose side the user's final word took (learned, default, neither) */
    var changed = 0L; var changedLearned = 0L; var changedDefault = 0L; var changedNeither = 0L
    /** bumped when the sums are cleared: a [Receipt] of an earlier epoch is void */
    var epoch = 0; private set
    /** the version of the decision rule and of the key decision these statistics were gathered under (kept by the store; a block of another version is not used) */
    var ruleVersion = 0; var keyVersion = 0
    var lastReceipt: Receipt? = null; private set
    /**
     * The bands: how far from the defaults a weight may be applied. Chosen by the worst case: on public text (120,000 words, the model in the loop) moving one
     * weight to its band edge costs at most 1.6 wrong words per 1000 (the defaults make 10.9), the two weights together at their lower edges 4.3; the earlier
     * bands (n-gram 0.05 to 0.6, model -0.2 to +0.35) allowed 16. Lowering a weight costs more than raising it, hence the asymmetry. The user's-words band is
     * not measurable on public text (no store there) and is kept narrow. The margins are not learned (the entries are never used).
     */
    val lo: DoubleArray = doubleArrayOf(1.0, max(0.05, w0.ngram - 0.10), 0.3, max(0.15, w0.model - 0.10), -0.5, -0.5, -1.0)
    val hi: DoubleArray = doubleArrayOf(1.0, w0.ngram + 0.20, 0.8, w0.model + 0.25, 2.0, 2.0, 1.5)

    private fun centre(): DoubleArray = doubleArrayOf(1.0, w0.ngram, w0.user, w0.model, K_PUBLIC[0], K_PUBLIC[1], K_PUBLIC[2])

    fun weights(): WordWeights = WordWeights.of(applied)
    private fun ratio(t: DoubleArray, i: Int) = (t[i] / t[0]).coerceIn(lo[i], hi[i])
    /** the margins are not learned: the fitted typed-string offsets are not used by any decision */
    private fun combined(i: Int): DoubleArray {
        val a = ratio(theta, i); val b = ratio(thetaHigh, i); val d = w0.toArray()[i]
        val l = min(a, b); val h = max(a, b)
        return doubleArrayOf(if (d in l..h) d else if (l > d) l else h, l, h)
    }
    private fun combinedWeights(): DoubleArray = DoubleArray(K) { if (it == 0 || it >= 4) w0.toArray()[it] else combined(it)[0] }
    /** the weights the evidence supports (the nearer of the two label models, the defaults where they disagree), before the rate limit; margins at their defaults */
    fun estimate(): WordWeights = WordWeights.of(combinedWeights())
    fun isDefault(): Boolean = (0 until K).all { applied[it] == w0.toArray()[it] }

    /** per learned weight (n-gram, the user's words, model): the estimate, its range over the two label models, its statistical standard error and what acts */
    fun evidence(): List<WeightEvidence> {
        val se = standardErrors()
        return listOf(1, 2, 3).map { i ->
            val c = combined(i)
            WeightEvidence(NAMES[i], w0.toArray()[i], c[0], c[1], c[2], se[i], applied[i])
        }
    }

    /** standard errors of the ratios to touch (delta method on the posterior precision of the lower label model) */
    fun standardErrors(): DoubleArray {
        val th = theta
        val c0 = sums.covarianceColumn(prior(), 0) ?: return DoubleArray(K) { Double.NaN }
        return DoubleArray(K) { i ->
            if (i == 0) 0.0 else {
                val ci = sums.covarianceColumn(prior(), i) ?: return@DoubleArray Double.NaN
                val r = th[i] / th[0]
                sqrt(max(0.0, ci[i] - 2 * r * ci[0] + r * r * c0[0])) / abs(th[0])
            }
        }
    }

    /**
     * One judged word: [alts] the alternatives the model scored (relative to the typed string of [letters] letters and digits, which the lexicon does not know when
     * [literalUnknown]); [y] index of the final word among [alts], -1 the typed string; [signal] the user acted on it; [acting] what was committed
     * (same coding; null: something else). Returns what the applied weights decide (same coding), for the caller's shadow log.
     */
    fun observe(alts: List<Alt>, letters: Int, literalUnknown: Boolean, y: Int, signal: Boolean, acting: Int?): Int {
        events++
        lastReceipt = null
        val x = features(alts, letters, literalUnknown)
        val d = decideIndex(alts, letters, literalUnknown, w0)
        val a = decideIndex(alts, letters, literalUnknown, weights())
        val t = decideIndex(alts, letters, literalUnknown, target)
        if (a != d) {
            changed++
            when (y) { a -> changedLearned++; d -> changedDefault++; else -> changedNeither++ }
        }
        val noticed = signal && acting != null && y != acting
        if ((a != d || t != d) && acting != null) {
            val err = if (noticed) 1.0 else 0.0
            if (acting == d) { monDefaultN = monDefaultN * MON_DECAY + 1.0; monDefaultErr = monDefaultErr * MON_DECAY + err }
            else if (acting == a) { monLearnedN = monLearnedN * MON_DECAY + 1.0; monLearnedErr = monLearnedErr * MON_DECAY + err }
        }
        if (acting != d) skipped++
        else if (x.isNotEmpty()) {
            val z = Array(x.size + 1) { if (it == 0) DoubleArray(K) else x[it - 1] }
            val wLow = if (noticed) R_LOW else 1.0
            val wHigh = if (noticed) R_HIGH else 1.0
            val tl = theta.copyOf(); val th = thetaHigh.copyOf()
            sums.add(z, y + 1, wLow, tl, HALF_LIFE)
            sumsHigh.add(z, y + 1, wHigh, th, HALF_LIFE)
            lastReceipt = Receipt(z, y + 1, wLow, wHigh, tl, th, epoch)
            if (noticed) { strongEvents++; signals = signals * 0.5.pow(1.0 / HALF_LIFE) + 1.0 } else keptEvents++
        }
        if (events % REFRESH == 0L) refresh()
        return a
    }

    /** takes back what [r] added (the same event is about to be learned again with a better label); void after a reset */
    fun retract(r: Receipt): Boolean {
        if (r.epoch != epoch) return false
        sums.add(r.z, r.y, -r.wLow, r.thetaLow, Double.POSITIVE_INFINITY)
        sumsHigh.add(r.z, r.y, -r.wHigh, r.thetaHigh, Double.POSITIVE_INFINITY)
        if (r.wLow > 1.0 || r.wHigh > 1.0) { strongEvents--; signals = max(0.0, signals - 1.0) } else keptEvents--
        return true
    }

    fun prior(): DoubleArray = DoubleArray(K) { PRIOR_EVENTS * FISHER[it] * (if (it == 0) 0.01 else 1.0) }

    /** recomputes the estimates and moves the applied weights a step toward them (or back to the defaults) */
    fun refresh() {
        if (sums.nEff <= 0.0) return
        theta = sums.solve(prior(), centre(), theta)
        thetaHigh = sumsHigh.solve(prior(), centre(), thetaHigh)
        target = WordWeights.of(combinedWeights())
        if (monLearnedN >= MON_MIN && monDefaultN >= MON_MIN) {
            val pl = monLearnedErr / monLearnedN; val pd = monDefaultErr / monDefaultN
            val se = sqrt(pl * (1 - pl) / monLearnedN + pd * (1 - pd) / monDefaultN + 1e-9)
            if (pl - pd > 2.0 * se) { fallback(); return }
        }
        val goal = if (sums.nEff >= MIN_EVENTS && signals >= MIN_SIGNALS) combinedWeights() else w0.toArray()
        applied = DoubleArray(K) { if (it == 0) 1.0 else applied[it] + (goal[it] - applied[it]).coerceIn(-STEP[it], STEP[it]) }
    }

    private fun fallback() {
        fallbacks++
        sums.clear(); sumsHigh.clear(); epoch++; signals = 0.0
        monDefaultN = 0.0; monDefaultErr = 0.0; monLearnedN = 0.0; monLearnedErr = 0.0
        theta = centre(); thetaHigh = centre(); applied = w0.toArray(); target = w0
    }

    fun clear() {
        sums.clear(); sumsHigh.clear(); epoch++; theta = centre(); thetaHigh = centre(); applied = w0.toArray(); target = w0; signals = 0.0
        strongEvents = 0; keptEvents = 0; events = 0; skipped = 0
        monDefaultN = 0.0; monDefaultErr = 0.0; monLearnedN = 0.0; monLearnedErr = 0.0; fallbacks = 0
        changed = 0; changedLearned = 0; changedDefault = 0; changedNeither = 0
    }

    /** an older copy of the same model and version is added: sums and counts */
    fun addOlder(o: WordLearner) {
        for ((s, t) in listOf(sums to o.sums, sumsHigh to o.sumsHigh)) {
            for (j in s.h.indices) s.h[j] += t.h[j]
            for (j in s.b.indices) s.b[j] += t.b[j]
            s.nEff += t.nEff
        }
        signals += o.signals; strongEvents += o.strongEvents; keptEvents += o.keptEvents; events += o.events; skipped += o.skipped
    }

    /** all state as numbers (see [STORED]) */
    fun encode(): DoubleArray {
        val out = DoubleArray(STORED)
        var i = 0
        for (s in listOf(sums, sumsHigh)) { for (v in s.h) out[i++] = v; for (v in s.b) out[i++] = v; out[i++] = s.nEff }
        for (v in theta) out[i++] = v
        for (v in thetaHigh) out[i++] = v
        for (v in applied) out[i++] = v
        for (v in doubleArrayOf(signals, strongEvents.toDouble(), keptEvents.toDouble(), events.toDouble(), skipped.toDouble(), monDefaultN, monDefaultErr, monLearnedN,
            monLearnedErr, fallbacks.toDouble(), changed.toDouble(), changedLearned.toDouble(), changedDefault.toDouble(), changedNeither.toDouble())) out[i++] = v
        return out
    }

    fun decode(a: DoubleArray): Boolean {
        if (a.size != STORED || a.any { !it.isFinite() }) return false
        var i = 0
        for (s in listOf(sums, sumsHigh)) { for (j in s.h.indices) s.h[j] = a[i++]; for (j in s.b.indices) s.b[j] = a[i++]; s.nEff = a[i++] }
        theta = DoubleArray(K) { a[i + it] }; i += K
        thetaHigh = DoubleArray(K) { a[i + it] }; i += K
        applied = DoubleArray(K) { if (it == 0 || it >= 4) w0.toArray()[it] else a[i + it].coerceIn(lo[it], hi[it]) }; i += K
        signals = a[i++]; strongEvents = a[i++].toLong(); keptEvents = a[i++].toLong(); events = a[i++].toLong(); skipped = a[i++].toLong()
        monDefaultN = a[i++]; monDefaultErr = a[i++]; monLearnedN = a[i++]; monLearnedErr = a[i++]; fallbacks = a[i++].toLong()
        changed = a[i++].toLong(); changedLearned = a[i++].toLong(); changedDefault = a[i++].toLong(); changedNeither = a[i++].toLong()
        epoch++
        target = WordWeights.of(combinedWeights())
        return true
    }

    companion object {
        const val K = 7
        val NAMES = listOf("touch", "ngram", "user", "model", "k_word", "k_unknown", "k_short")
        /** numbers kept per model: two sums (49 + 7 + 1), two estimates (7), applied (7), 14 counters */
        const val STORED = 2 * (K * K + K + 1) + K + K + K + 14
        /** a noticed error weighs this much when every error is noticed (q = 0.9) and when one in four is (q = 0.25); a kept word weighs 1 */
        const val R_LOW = 1.0
        const val R_HIGH = 4.0
        const val HALF_LIFE = 10_000.0
        const val PRIOR_EVENTS = 1600.0
        const val MIN_EVENTS = 150.0
        const val MIN_SIGNALS = 100.0
        const val REFRESH = 100L
        val STEP = doubleArrayOf(0.0, 0.01, 0.01, 0.01, 0.0, 0.0, 0.0)
        const val MON_DECAY = 1.0 - 1.0 / 400.0
        const val MON_MIN = 30.0
        /** information per word about each weight at the defaults (public text with the model in the loop; the user term borrowed from the model's) */
        val FISHER = doubleArrayOf(0.345, 0.973, 0.763, 0.763, 0.00168, 0.00265, 0.00173)
        /** the typed-string offsets (k_word, k_unknown, k_short) a conditional logit fits on 120,000 words of public text, next to the defaults 0.5, 0.5, 0.0 */
        val K_PUBLIC = doubleArrayOf(0.20, 0.60, -1.47)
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
