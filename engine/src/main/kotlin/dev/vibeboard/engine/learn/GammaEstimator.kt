// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One labeled tap as the learner of gamma sees it (docs/engine-decoder.md, "Learning the context weight"): the label's touch term minus that of its
 * touch-nearest plausible competitor ([dTouch], nats), and the floored log prior of the label, of the competitor and of the printed key, each minus the
 * most probable key's ([rLabel], [rComp], [rPrinted]; as in [dev.vibeboard.engine.decode.TapField]). [core]: the touch lies in the core of its printed key
 * (Protected); [labelPrinted] / [compPrinted]: the label / the competitor is the printed key.
 */
class GammaTap(val dTouch: Double, val rLabel: Double, val rComp: Double, val rPrinted: Double = rLabel, val core: Boolean = false,
               val labelPrinted: Boolean = false, val compPrinted: Boolean = false,
               /** the cap the field applied to this tap when it differs from the mode's (Free at a word start: Balanced's; TapField.capInEffect); NaN: the mode's */
               val capNats: Double = Double.NaN,
               /** the tap is the first letter of a word (or of a field): read only by the shadow split ([GammaSplit]); the decision never looks at it */
               val first: Boolean = false) {
    /**
     * The label's decision margin over the competitor at the context weight [g] under the cap [capMode] of the mode, or this tap's own [capNats] (TapField: a key's context term is
     * max(g (ln P - max ln P), -cap); inside the core no key but the printed one gains more from the context than the printed key). Positive: the label wins.
     */
    fun margin(g: Double, capMode: Double): Double {
        val cap = if (capNats.isNaN()) capMode else capNats
        var tl = max(g * rLabel, -cap); var tc = max(g * rComp, -cap)
        if (core) { val tp = max(g * rPrinted, -cap); if (!labelPrinted) tl = min(tl, tp); if (!compPrinted) tc = min(tc, tp) }
        return dTouch + tl - tc
    }
}

/**
 * The learner of the key decision's context weight gamma for one mode (docs/engine-decoder.md, "Learning the context weight").
 *
 * The estimand is the gamma with the fewest wrong keys on this typist's labeled contested taps under the current touch term. The decision is the sign of
 * the margin z(g) = (touch term of the label - of the competitor) + (context term of the label - of the competitor) at g; it only depends on the ratio of
 * the weights of the two terms, and the touch term is a log-likelihood in nats fitted to this typist's own taps, so its weight stays 1 and g is the ratio.
 * The model is P(label beats competitor) = sig(z(g)) (the decision's score read as posterior log odds), fitted by its log-likelihood: a proper scoring
 * rule whose optimum is the fewest-wrong-keys gamma when the score is calibrated near the border. (A free overall scale, the two-coefficient logit
 * a dTouch + c dPrior with g = c / a, lets taps far in the tails, where the touch term is least right, shrink a and inflate the ratio: in the simulation
 * it overshot a wide-scatter typist's best gamma by 0.6. The value is never g0 x c / a.) Statistics on a grid (numbers only): per grid gamma the
 * forgotten sum of log(1 + exp(-z)) and the forgotten count of taps the decision would get wrong, and the sums of the weights and their squares.
 *
 * Every labeled tap weighs 1 whatever its tier: the tiers split the taps by what happened to the word (kept, autocorrected, fixed by the user), so a weight
 * per tier is a selection on the outcome and moves the estimate (10 x for explicit labels pushed it to the top of the range). The estimate (refreshed every
 * [REFRESH] taps) is the maximum of the log-likelihood (scaled to the effective sample: forgetting) plus a normal prior around the default
 * (sd [TAU]); its 95 % interval is where the likelihood alone is within 1.92 of its maximum. It is [Estimate.ready] with [MIN_EVIDENCE] effective
 * taps and an interval at most [MAX_WIDTH] wide. The value [applied] moves toward the estimate (limited to [LO]..[HI]) by at most [STEP] per refresh; while
 * the estimate is not ready it moves back toward the default. A monitor compares, on the taps the learned value decided, its flips against the default's
 * by the labels: when it loses clearly ([MONITOR_Z] standard deviations, [MONITOR_MIN] flips) the default comes back for [COOLDOWN] taps.
 */
class GammaEstimator(val g0: Double = 0.5, val cap: Double = Double.POSITIVE_INFINITY) {
    class Estimate(val value: Double, val lo: Double, val hi: Double, val nEff: Double, val ready: Boolean)

    val loss = DoubleArray(NG)
    val wrong = DoubleArray(NG)
    var sw = 0.0; var sw2 = 0.0
    var taps = 0L; var autoTaps = 0L; var explicitTaps = 0L
    var applied = g0
    var helped = 0.0; var harmed = 0.0
    var cooldown = 0L; var fallbacks = 0L; var since = 0L
    @Volatile var estimate = Estimate(g0, 0.0, GRID_MAX, 0.0, false); private set

    /** the shadow: the same taps fitted with a weight for first letters and one for later letters (numbers only; never read by a decision) */
    val split = GammaSplit(g0, cap)
    private val zbuf = DoubleArray(NG)

    /** the learned value the decision may use: [applied] once the estimate is ready and no fallback is cooling down, else null (the default acts) */
    fun inEffect(): Double? = if (estimate.ready && cooldown == 0L) applied else null

    /** a labeled contested tap of tier [tier] (0 kept, 1 autocorrected, 2 explicit) decided at the context weight [gLive] */
    fun observe(t: GammaTap, tier: Int, gLive: Double, judge: Boolean = true) {
        if (!t.dTouch.isFinite() || !t.rLabel.isFinite() || !t.rComp.isFinite() || !t.rPrinted.isFinite()) return
        for (j in loss.indices) loss[j] *= LAMBDA
        for (j in wrong.indices) wrong[j] *= LAMBDA
        sw = sw * LAMBDA + 1.0; sw2 = sw2 * LAMBDA * LAMBDA + 1.0
        for (i in 0 until NG) {
            val z = t.margin(GRID[i], cap)
            zbuf[i] = z
            if (z <= 0) wrong[i] += 1.0
            loss[i] += softplus(-z)
        }
        split.observe(t, zbuf, estimate, judge)
        taps++
        if (tier == 1) autoTaps++ else if (tier >= 2) explicitTaps++
        // the monitor: only where the learned value decided (the switch on and the value in effect), its flips against the default's
        if (abs(gLive - applied) < 1e-9 && abs(applied - g0) > 1e-9) {
            val zA = t.margin(applied, cap); val z0 = t.margin(g0, cap)
            helped *= LAMBDA_MONITOR; harmed *= LAMBDA_MONITOR
            if ((zA > 0) != (z0 > 0)) { if (zA > 0) helped += 1.0 else harmed += 1.0 }
            if (helped + harmed >= MONITOR_MIN && harmed - helped > MONITOR_Z * sqrt(helped + harmed)) {
                applied = g0; cooldown = COOLDOWN; fallbacks++; helped = 0.0; harmed = 0.0
            }
        }
        if (cooldown > 0) cooldown--
        if (++since >= REFRESH) { since = 0; refresh() }
    }

    /** recomputes the estimate and moves [applied] one step */
    fun refresh() {
        val e = compute(); estimate = e
        split.refresh()
        val target = if (e.ready && cooldown == 0L) e.value.coerceIn(LO, HI) else g0
        applied = (applied + (target - applied).coerceIn(-STEP, STEP)).coerceIn(LO, HI)
    }

    fun compute(): Estimate = fit(loss, sw, sw2, g0)

    /** the grid gamma with the fewest wrong keys (the mean of a tied minimum; diagnostics) */
    fun fewestWrong(): Double {
        val m = wrong.min(); var s = 0.0; var n = 0
        for (i in 0 until NG) if (wrong[i] <= m + 1e-9) { s += GRID[i]; n++ }
        return s / n
    }

    fun clear() {
        loss.fill(0.0); wrong.fill(0.0); sw = 0.0; sw2 = 0.0; taps = 0; autoTaps = 0; explicitTaps = 0; applied = g0
        helped = 0.0; harmed = 0.0; cooldown = 0; fallbacks = 0; since = 0; estimate = Estimate(g0, 0.0, GRID_MAX, 0.0, false)
        split.clear()
    }

    /** an older copy's statistics added to these (a backup read in): sums add, counts add */
    fun add(o: GammaEstimator) {
        for (j in loss.indices) loss[j] += o.loss[j]
        for (j in wrong.indices) wrong[j] += o.wrong[j]
        sw += o.sw; sw2 += o.sw2; taps += o.taps; autoTaps += o.autoTaps; explicitTaps += o.explicitTaps; fallbacks += o.fallbacks
        estimate = compute()
        split.add(o.split)
    }

    fun encode(): DoubleArray {
        val a = DoubleArray(STORED)
        System.arraycopy(loss, 0, a, 0, loss.size); System.arraycopy(wrong, 0, a, loss.size, NG)
        var j = loss.size + NG
        for (v in doubleArrayOf(sw, sw2, taps.toDouble(), autoTaps.toDouble(), explicitTaps.toDouble(), applied, helped, harmed, cooldown.toDouble(),
            fallbacks.toDouble(), since.toDouble())) a[j++] = v
        return a
    }

    fun decode(a: DoubleArray): Boolean {
        if (a.size != STORED || a.any { !it.isFinite() }) return false
        System.arraycopy(a, 0, loss, 0, loss.size); System.arraycopy(a, loss.size, wrong, 0, NG)
        var j = loss.size + NG
        sw = a[j++]; sw2 = a[j++]; taps = a[j++].toLong(); autoTaps = a[j++].toLong(); explicitTaps = a[j++].toLong()
        applied = a[j++].coerceIn(LO, HI); helped = a[j++]; harmed = a[j++]; cooldown = a[j++].toLong(); fallbacks = a[j++].toLong(); since = a[j].toLong()
        estimate = compute()
        return true
    }

    companion object {
        /** the grid of gamma: 0 to [GRID_MAX] by 0.05 */
        const val GRID_MAX = 3.0
        const val NG = 61
        val GRID = DoubleArray(NG) { Math.round(it * 5.0) / 100.0 }
        /** numbers stored per mode */
        const val STORED = NG + NG + 11
        /** the live range of the learned value */
        const val LO = 0.2
        const val HI = 2.0
        /** forgetting: half-life in labeled contested taps (a few days of typing) */
        const val HALF_LIFE = 30_000.0
        val LAMBDA = 0.5.pow(1.0 / HALF_LIFE)
        /** the prior around the default: standard deviation in gamma */
        const val TAU = 0.5
        /** the evidence before the learned value may act: effective taps and the widest 95 % interval */
        const val MIN_EVIDENCE = 3000.0
        const val MAX_WIDTH = 0.6
        /** how fast the applied value moves: at most [STEP] per [REFRESH] taps */
        const val REFRESH = 500L
        const val STEP = 0.05
        /** the monitor: half-life in taps, the margin in standard deviations, the fewest flips it judges on, the taps the default then stays */
        const val MONITOR_HALF_LIFE = 3000.0
        val LAMBDA_MONITOR = 0.5.pow(1.0 / MONITOR_HALF_LIFE)
        const val MONITOR_Z = 2.0
        const val MONITOR_MIN = 20.0
        const val COOLDOWN = 5000L
        /** the drop of the log-likelihood that bounds the 95 % interval (chi-square 1 df / 2) */
        const val DROP = 1.92

        /** the penalized log-loss fit of one set of statistics (the loss sums [p] of weight sums [sw] and [sw2], the default [g0]): the estimator's own and the shadow split's arms */
        fun fit(p: DoubleArray, sw: Double, sw2: Double, g0: Double): Estimate {
            if (sw <= 0.0 || sw2 <= 0.0) return Estimate(g0, 0.0, GRID_MAX, 0.0, false)
            val k = sw / sw2; val nEff = sw * sw / sw2
            val ll = DoubleArray(NG) { k * p[it] }
            val pen = DoubleArray(NG) { ll[it] + (GRID[it] - g0).pow(2) / (2 * TAU * TAU) }
            var im = 0
            for (i in 1 until NG) if (pen[i] < pen[im]) im = i
            val value = vertex(im, GRID) { pen[it] }.first.coerceIn(0.0, GRID_MAX)
            val m = ll.min()
            var a = -1; var b = -1
            for (i in 0 until NG) if (ll[i] - m <= DROP) { if (a < 0) a = i; b = i }
            fun cross(i0: Int, i1: Int): Double {
                val y0 = ll[i0] - m - DROP; val y1 = ll[i1] - m - DROP
                return if (y0 == y1) GRID[i0] else GRID[i0] + (GRID[i1] - GRID[i0]) * (y0 / (y0 - y1))
            }
            val lo = if (a > 0) cross(a - 1, a) else 0.0
            val hi = if (b < NG - 1) cross(b, b + 1) else GRID_MAX
            return Estimate(value, lo, hi, nEff, nEff >= MIN_EVIDENCE && hi - lo <= MAX_WIDTH)
        }

        fun softplus(x: Double): Double = if (x > 0) x + ln1p(exp(-x)) else ln1p(exp(x))

        /** the vertex of the parabola through the points i-1, i, i+1 of [y] over [x] (the point itself at an end or without curvature): (x, y) */
        inline fun vertex(i: Int, x: DoubleArray, y: (Int) -> Double): Pair<Double, Double> {
            if (i <= 0 || i >= x.size - 1) return x[i] to y(i)
            val y0 = y(i - 1); val y1 = y(i); val y2 = y(i + 1)
            val den = y0 - 2 * y1 + y2
            if (den <= 1e-12) return x[i] to y1
            val off = 0.5 * (y0 - y2) / den
            val step = if (off >= 0) x[i + 1] - x[i] else x[i] - x[i - 1]
            return (x[i] + off * step) to (y1 - 0.25 * (y0 - y2) * off)
        }
    }
}
