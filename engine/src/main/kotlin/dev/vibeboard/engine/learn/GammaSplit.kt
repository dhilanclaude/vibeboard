// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.learn.GammaEstimator.Companion.GRID
import dev.vibeboard.engine.learn.GammaEstimator.Companion.LAMBDA
import dev.vibeboard.engine.learn.GammaEstimator.Companion.NG
import dev.vibeboard.engine.learn.GammaEstimator.Companion.softplus
import kotlin.math.sqrt

/**
 * A SHADOW of the context weight's learner (docs/engine-decoder.md, "A context weight per position in the word, in shadow"): the same labeled taps as the single
 * weight of [GammaEstimator], fitted a second time with one weight for the first letter of a word ([first]) and one for the letters after it ([later]), by the same
 * penalized log-loss and the same forgetting, so that an export can show what a weight per position would have gained over the single one. Nothing here is ever read by
 * a decision: the single weight, the applied value and the monitor are unchanged, and with [enabled] off the arms do not even learn.
 *
 * Two kinds of numbers keep the judgment honest:
 *  - in sample ([singleWrong] against [splitWrong]): the fewest wrong keys on the grid, over the forgotten tallies of the taps, with one weight against one per position
 *    (never worse; a little optimistic because the weights are fitted on the taps they are judged on);
 *  - on the way (the paired tallies): before a tap is learned, the single weight's current estimate and its position's current estimate (both ready) each decide the
 *    tap against its label; [onlySingleWrong] counts the taps only the single weight got wrong (the split would have won them), [onlySplitWrong] the taps only the
 *    split got wrong. Their difference over [judged] taps is the gain, and [gainPer1000] gives its 95 % interval (the paired counts' normal approximation).
 */
class GammaSplit(val g0: Double, val cap: Double) {
    class Arm {
        val loss = DoubleArray(NG)
        val wrong = DoubleArray(NG)
        var sw = 0.0; var sw2 = 0.0; var taps = 0L
        @Volatile var estimate = GammaEstimator.Estimate(0.0, 0.0, GammaEstimator.GRID_MAX, 0.0, false)
        fun clear(g0: Double) { loss.fill(0.0); wrong.fill(0.0); sw = 0.0; sw2 = 0.0; taps = 0; estimate = GammaEstimator.Estimate(g0, 0.0, GammaEstimator.GRID_MAX, 0.0, false) }
    }

    val first = Arm()
    val later = Arm()
    var judged = 0L; var onlySingleWrong = 0L; var onlySplitWrong = 0L
    var judgedFirst = 0L; var onlySingleWrongFirst = 0L; var onlySplitWrongFirst = 0L

    init { first.clear(g0); later.clear(g0) }

    /** one labeled tap, as the single estimator saw it: [z] its margin at every grid weight, [single] the single estimate before the tap, [judge] whether it joins the paired tallies */
    fun observe(t: GammaTap, z: DoubleArray, single: GammaEstimator.Estimate, judge: Boolean) {
        if (!enabled) return
        val a = if (t.first) first else later
        if (judge && single.ready && a.estimate.ready) {
            val wrongSingle = t.margin(single.value, cap) <= 0
            val wrongSplit = t.margin(a.estimate.value, cap) <= 0
            judged++; if (t.first) judgedFirst++
            if (wrongSingle && !wrongSplit) { onlySingleWrong++; if (t.first) onlySingleWrongFirst++ }
            else if (wrongSplit && !wrongSingle) { onlySplitWrong++; if (t.first) onlySplitWrongFirst++ }
        }
        for (arm in arrayOf(first, later)) {
            for (j in 0 until NG) { arm.loss[j] *= LAMBDA; arm.wrong[j] *= LAMBDA }
            arm.sw *= LAMBDA; arm.sw2 *= LAMBDA * LAMBDA
        }
        for (i in 0 until NG) { if (z[i] <= 0) a.wrong[i] += 1.0; a.loss[i] += softplus(-z[i]) }
        a.sw += 1.0; a.sw2 += 1.0; a.taps++
    }

    /** the arms' estimates, refreshed with the single estimator's */
    fun refresh() {
        first.estimate = GammaEstimator.fit(first.loss, first.sw, first.sw2, g0)
        later.estimate = GammaEstimator.fit(later.loss, later.sw, later.sw2, g0)
    }

    /** the fewest wrong keys on the grid with one weight for both positions (forgotten tally) and the grid weight there (the mean of a tied minimum) */
    fun singleWrong(): Pair<Double, Double> = minOn { first.wrong[it] + later.wrong[it] }

    /** the same with one weight per position: the sum of the two minima, and the two grid weights */
    fun splitWrong(): Triple<Double, Double, Double> {
        val f = minOn { first.wrong[it] }; val l = minOn { later.wrong[it] }
        return Triple(f.first + l.first, f.second, l.second)
    }

    private inline fun minOn(w: (Int) -> Double): Pair<Double, Double> {
        var m = Double.MAX_VALUE
        for (i in 0 until NG) m = minOf(m, w(i))
        var s = 0.0; var n = 0
        for (i in 0 until NG) if (w(i) <= m + 1e-9) { s += GRID[i]; n++ }
        return m to s / n
    }

    /** the paired gain of the split over the single weight on the judged taps, wrong keys per 1,000 taps fewer (positive: the split is better): value, low and high of the 95 % interval; null before any tap */
    fun gainPer1000(): Triple<Double, Double, Double>? = gain(judged, onlySingleWrong, onlySplitWrong)

    /** the same on the judged first letters only */
    fun gainFirstPer1000(): Triple<Double, Double, Double>? = gain(judgedFirst, onlySingleWrongFirst, onlySplitWrongFirst)

    /** the same on the judged later letters only */
    fun gainLaterPer1000(): Triple<Double, Double, Double>? = gain(judged - judgedFirst, onlySingleWrong - onlySingleWrongFirst, onlySplitWrong - onlySplitWrongFirst)

    fun clear() {
        first.clear(g0); later.clear(g0)
        judged = 0; onlySingleWrong = 0; onlySplitWrong = 0; judgedFirst = 0; onlySingleWrongFirst = 0; onlySplitWrongFirst = 0
    }

    /** an older copy's tallies added to these */
    fun add(o: GammaSplit) {
        for ((a, b) in listOf(first to o.first, later to o.later)) {
            for (j in 0 until NG) { a.loss[j] += b.loss[j]; a.wrong[j] += b.wrong[j] }
            a.sw += b.sw; a.sw2 += b.sw2; a.taps += b.taps
        }
        judged += o.judged; onlySingleWrong += o.onlySingleWrong; onlySplitWrong += o.onlySplitWrong
        judgedFirst += o.judgedFirst; onlySingleWrongFirst += o.onlySingleWrongFirst; onlySplitWrongFirst += o.onlySplitWrongFirst
        refresh()
    }

    fun encode(): DoubleArray {
        val a = DoubleArray(STORED); var j = 0
        for (arm in listOf(first, later)) {
            for (v in arm.loss) a[j++] = v
            for (v in arm.wrong) a[j++] = v
            a[j++] = arm.sw; a[j++] = arm.sw2; a[j++] = arm.taps.toDouble()
        }
        for (v in longArrayOf(judged, onlySingleWrong, onlySplitWrong, judgedFirst, onlySingleWrongFirst, onlySplitWrongFirst)) a[j++] = v.toDouble()
        return a
    }

    fun decode(a: DoubleArray): Boolean {
        if (a.size != STORED || a.any { !it.isFinite() }) return false
        var j = 0
        for (arm in listOf(first, later)) {
            for (i in 0 until NG) arm.loss[i] = a[j++]
            for (i in 0 until NG) arm.wrong[i] = a[j++]
            arm.sw = a[j++]; arm.sw2 = a[j++]; arm.taps = a[j++].toLong()
        }
        judged = a[j++].toLong(); onlySingleWrong = a[j++].toLong(); onlySplitWrong = a[j++].toLong()
        judgedFirst = a[j++].toLong(); onlySingleWrongFirst = a[j++].toLong(); onlySplitWrongFirst = a[j].toLong()
        refresh()
        return true
    }

    companion object {
        /** numbers stored per block: two arms (loss and wrong on the grid, the two weight sums, the taps) and six tallies */
        const val STORED = 2 * (2 * NG + 3) + 6
        /** off: the arms do not learn (the comparison in the tests; nothing else reads it) */
        @Volatile @JvmField var enabled = true

        /** [judged] taps, the taps only the single weight got wrong ([b]) and only the split got wrong ([c]): the gain per 1,000 taps and its 95 % interval */
        fun gain(judged: Long, b: Long, c: Long): Triple<Double, Double, Double>? {
            if (judged <= 0L) return null
            val n = judged.toDouble(); val d = (b - c).toDouble()
            val v = maxOf(0.0, (b + c) - d * d / n)
            val se = sqrt(v) / n * 1000.0
            val g = d / n * 1000.0
            return Triple(g, g - 1.96 * se, g + 1.96 * se)
        }
    }
}
