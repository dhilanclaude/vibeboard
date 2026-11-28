// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyCell
import dev.vibeboard.collect.Keys
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Sums of the vertical landing offset (px from the center of the key's cell, y down) of the taps of one letter key. */
class KeyVar(val n: Double, val sy: Double, val syy: Double) {
    val mean get() = if (n > 0) sy / n else 0.0
    val variance get() = if (n > 0) max(0.0, syy / n - mean * mean) else 0.0
}

/** Sums of the landing offsets (px from the center of the bar's cell) of the taps that registered as Space under the stock detection. */
class SpaceSums(val n: Double, val sx: Double, val sxx: Double, val sy: Double, val syy: Double)

/** What the movable top edge of the space bar is computed from. */
class SpaceInput(val letters: Map<Int, KeyVar>, val space: SpaceSums?)

/** What the space-bar boundary does; the defaults are what the keyboard uses. */
class SpaceParams(
    /** the largest move of the boundary into the letter row, in key widths (P) */
    val maxShiftP: Double = MAX_SHIFT_P,
    /** fewer registered Space taps than this: no move at all */
    val minSpaceTaps: Double = MIN_SPACE_TAPS,
    /** fewer taps than this on all letters above the bar together: no move at all */
    val minLetterTaps: Double = MIN_LETTER_TAPS,
    /** a letter with fewer taps than this gets no move */
    val minKeyTaps: Double = MIN_KEY_TAPS,
    /** weight (in taps) of the pooled spread of the letters above the bar in a letter's own spread, as for the offsets */
    val keyPrior: Double = OffsetBuilder.KEY_PRIOR,
    /** weight (in taps) of the prior spread and of zero offset in the space statistics, as the group prior of the offsets */
    val spacePrior: Double = OffsetBuilder.GROUP_PRIOR,
    /** smallest vertical spread of the Space taps, in P: about the smallest of one person on public taps (How We Type, robust spread of the taps aimed at Space, 54 typists: min 0.12, median 0.24) */
    val sigmaSpaceFloorP: Double = 0.12,
    /** smallest vertical spread of a letter's taps, in P: about the smallest of one person on public taps (How We Type, 60 typists: min 0.14, median 0.23) */
    val sigmaLetterFloorP: Double = 0.15,
    /** spread assumed with no data, in P: the median vertical spread of one person's letter taps on public taps (How We Type: 0.232; Space taps 0.235) */
    val sigmaPriorP: Double = 0.23,
    /** factor on the ratio of how often a Space and the letter are typed: below 1 moves the boundary less */
    val priorScale: Double = 1.0,
    /** correct the Space statistics for being cut off at the stock edge of the bar */
    val truncation: Boolean = true,
    /**
     * the boundary never goes lower in a letter's cell than this many of the letter's own spreads below its landing point: a normal
     * distribution would then leave Phi(-tailK) of the letter's taps on the Space side. Real tails are heavier than normal, which is why this
     * is a generous safety margin rather than a fitted value (the replay tool shows its effect on real data).
     */
    val tailK: Double = TAIL_K,
    /** a column in which fewer Space taps than this are expected (from the bar's horizontal landing) gets no move: nothing to win there */
    val minColumnSpaceTaps: Double = MIN_COLUMN_SPACE_TAPS,
    /**
     * true: the weights of the two classes are how often each is typed in the column (the boundary of a decision without context). false: the
     * share of the Space taps that land in the column against the letter's taps, which land in their own column: where the taps land, without how
     * often Space and the letter are typed (the edge used inside a decision that has a context prior, which carries how often each is typed itself)
     */
    val baseRate: Boolean = true,
) {
    /** the same parameters without the base rate ([baseRate] false) */
    fun withoutBaseRate() = SpaceParams(maxShiftP, minSpaceTaps, minLetterTaps, minKeyTaps, keyPrior, spacePrior, sigmaSpaceFloorP, sigmaLetterFloorP,
        sigmaPriorP, priorScale, truncation, tailK, minColumnSpaceTaps, baseRate = false)

    companion object {
        const val MAX_SHIFT_P = 0.30
        const val MIN_SPACE_TAPS = 150.0
        const val MIN_LETTER_TAPS = 60.0
        const val MIN_KEY_TAPS = 8.0
        const val TAIL_K = 4.5
        /**
         * the guard of the "bold" setting: the letter keeps its taps down to two of its own spreads below its landing point. On public taps (How We Type,
         * bottom-row letters, 2,545 taps, each in its typist's own spread) 2.1 % lie beyond that (a normal distribution: 2.3 %), so the guard gives away
         * what a normal distribution says; beyond 4.5 spreads ([TAIL_K]) 0.04 %
         */
        const val TAIL_K_BOLD = 2.0
        const val MIN_COLUMN_SPACE_TAPS = 5.0
    }
}

/** The result for one letter column, for the export and for tests and the replay tool (all lengths in px, y down). */
class SpaceColumn(
    val code: Int,
    /** how far the boundary moves up from the bar's stock top edge, >= 0 */
    val shiftPx: Float,
    /** where the boundary would be without the clamp, in px above the stock edge (negative: below it) */
    val rawShiftPx: Float,
    val spaceMeanPx: Float, val spaceSigmaPx: Float, val letterMeanPx: Float, val letterSigmaPx: Float, val spaceTapsInColumn: Float, val letterTaps: Float,
)

/**
 * The movable top edge of the space bar. The bar's ends and every other function or punctuation key keep their stock cells; only the
 * boundary between the bar and the letter keys directly above it moves, upward into the letter row, column by column. Each column is
 * the cell of one letter key (the bar's width cut by the letter's width).
 *
 * For each such letter the boundary is where a touch is as likely to be a Space as that letter: a two-class Gaussian decision along the
 * vertical axis. Space: the mean and spread of the vertical landing of the taps that registered as Space, corrected for the fact that
 * those taps are by construction below the stock top edge (a normal distribution cut off at the edge is fitted to their mean and
 * spread: [fitCutOff]), shrunk toward zero offset and a prior spread like the group offsets are, with a floor on the spread. The
 * letter: its landing point as the offsets table has it (already shrunk) and its own spread shrunk toward the pooled spread of the
 * letters above the bar, with a floor. The weights are how often each is typed in the column: the letter's taps against the Space taps
 * that fall in the column, taking the horizontal landing of Space taps as a normal distribution cut to the bar. The horizontal position
 * of a touch only picks the column; where the bar's taps land horizontally plays no part in the boundary. The move is limited to
 * [SpaceParams.maxShiftP] key widths, never goes below the stock edge, and never goes lower in the letter's cell than [SpaceParams.tailK] of
 * the letter's own spreads below where its taps land (so that a Space cannot take the letter's own low taps). With too little data there is no move.
 *
 * Two edges come from the same statistics: with the base rate (the weights above; the decision without context: hit regions, and the decision
 * function with its context term zero) and without it ([SpaceParams.baseRate] false: the weights are only the share of the Space taps that land in
 * the column). The decision function with a context prior uses the second, because its context term already says how likely a Space is there;
 * the first inside it would count how often Space is typed twice (docs/engine-decoder.md, "The space bar's edge without the base rate").
 */
object SpaceEdge {
    /** The columns of [table] (letter code -> column) that have a move, from the statistics in [input] and the offsets [offsets] by key code. */
    fun compute(table: List<KeyCell>, pitch: Float, offsets: Map<Int, KeyOffset>, input: SpaceInput, params: SpaceParams = SpaceParams()): Map<Int, SpaceColumn> {
        val bar = table.firstOrNull { it.code == Keys.SPACE && it.width > 0f && it.height > 0f } ?: return emptyMap()
        val space = input.space ?: return emptyMap()
        if (space.n < params.minSpaceTaps) return emptyMap()
        val p = pitch.toDouble()
        val barTop = bar.cy - bar.height / 2.0
        val barLeft = bar.cx - bar.width / 2.0; val barRight = bar.cx + bar.width / 2.0

        // the letters directly above the bar: their cell ends at the bar's top edge, and overlaps the bar in x
        val columns = table.filter { k ->
            Keys.isAlignable(k.code) && k.width > 0f && k.height > 0f && abs(k.cy + k.height / 2.0 - barTop) <= 3.0 &&
                min(k.cx + k.width / 2.0, barRight) - max(k.cx - k.width / 2.0, barLeft) >= 0.2 * k.width
        }
        if (columns.isEmpty()) return emptyMap()

        // the pooled vertical spread of these letters
        var poolN = 0.0; var poolV = 0.0
        for (k in columns) { val v = input.letters[k.code] ?: continue; poolN += v.n; poolV += v.n * v.variance }
        if (poolN < params.minLetterTaps) return emptyMap()
        val poolVar = poolV / poolN

        // the Space landing in y, as a normal distribution fitted to what the stock edge let through, shrunk like the offsets
        val meanY = space.sy / space.n
        val varY = max(1e-6, space.syy / space.n - meanY * meanY)
        var muS = meanY; var sigS = sqrt(varY)
        if (params.truncation) {
            // up is positive here: u = -dy; the bar's cell ends at u = height/2, and every observed tap has u below that
            val fit = fitCutOff(-meanY, varY, bar.height / 2.0)
            muS = -fit.first; sigS = fit.second
        }
        val wS = space.n / (space.n + params.spacePrior)
        muS *= wS
        val sigPrior = params.sigmaPriorP * p
        sigS = sqrt((space.n * sigS * sigS + params.spacePrior * sigPrior * sigPrior) / (space.n + params.spacePrior))
        sigS = max(sigS, params.sigmaSpaceFloorP * p)
        val barMeanY = bar.cy + muS

        // the horizontal landing of Space taps: a normal distribution, for the share of the Space taps in each column
        val meanX = space.sx / space.n
        val sdX = max(sqrt(max(1e-6, space.sxx / space.n - meanX * meanX)), 0.5 * p)
        val mx = bar.cx + meanX
        val barMass = max(1e-9, cdf((barRight - mx) / sdX) - cdf((barLeft - mx) / sdX))

        val out = HashMap<Int, SpaceColumn>()
        for (k in columns) {
            val v = input.letters[k.code] ?: continue
            if (v.n < params.minKeyTaps) continue
            val o = offsets[k.code]
            val letterMean = k.cy + (o?.y ?: 0f).toDouble()
            val varL = (v.n * v.variance + params.keyPrior * poolVar) / (v.n + params.keyPrior)
            val sigL = max(sqrt(varL), params.sigmaLetterFloorP * p)
            val l = max(k.cx - k.width / 2.0, barLeft); val r = min(k.cx + k.width / 2.0, barRight)
            val share = max(0.0, cdf((r - mx) / sdX) - cdf((l - mx) / sdX)) / barMass
            val nS = space.n * share
            if (nS < params.minColumnSpaceTaps) continue
            // with the base rate: ln(nS / nL) = ln(how often Space is typed against the letter) + ln(share of the Space taps in this column); without it
            // only the share, which is part of where a Space tap lands (the bar is wide; the letter's taps land in its own column)
            val logPrior = if (params.baseRate) ln(params.priorScale * nS / v.n) else ln(max(share, 1e-9))
            // equal weighted density: logPrior - ln sigS + ln... solved by bisection between the two landing means
            fun g(y: Double) = logPrior + ln(sigL / sigS) - (y - barMeanY) * (y - barMeanY) / (2 * sigS * sigS) + (y - letterMean) * (y - letterMean) / (2 * sigL * sigL)
            var lo = letterMean; var hi = barMeanY
            val y = when {
                hi <= lo -> barTop             // the Space lands above the letter: no sensible boundary
                g(lo) >= 0.0 -> lo
                g(hi) <= 0.0 -> hi
                else -> { repeat(50) { val m = (lo + hi) / 2; if (g(m) < 0.0) lo = m else hi = m }; (lo + hi) / 2 }
            }
            val yLowest = letterMean + params.tailK * sigL                  // the lowest the boundary may go: the letter keeps its taps down to here
            val raw = barTop - max(y, yLowest)                              // px above the stock edge
            val shift = raw.coerceIn(0.0, params.maxShiftP * p)
            out[k.code] = SpaceColumn(k.code, shift.toFloat(), raw.toFloat(), (barMeanY - bar.cy).toFloat(), sigS.toFloat(), (letterMean - k.cy).toFloat(), sigL.toFloat(), nS.toFloat(), v.n.toFloat())
        }
        return out
    }

    /**
     * The mean and spread of a normal distribution of which only the values up to [edge] were seen, with the observed [mean] and
     * [variance] of those: the moments of a normal distribution cut off at an upper edge give the cut-off point in units of the spread
     * from the ratio of the observed variance to the squared distance of the mean from the edge (found by bisection).
     */
    fun fitCutOff(mean: Double, variance: Double, edge: Double): Pair<Double, Double> {
        val d = edge - mean
        if (d <= 0.0) return mean to sqrt(variance) // the mean is beyond the edge: not a cut-off sample
        val ratio = variance / (d * d)
        fun lambda(a: Double) = pdf(a) / max(1e-12, cdf(a))
        fun r(a: Double): Double { val l = lambda(a); return (1 - a * l - l * l) / ((a + l) * (a + l)) }
        var lo = -1.0; var hi = 6.0                                        // r decreases from about 1 to 0 as the edge moves away from the mean
        // far from the edge (the cut hides nothing) or a sample too spread for any cut-off: the plain estimate
        if (ratio <= r(hi) || ratio >= r(lo)) return mean to sqrt(variance)
        repeat(60) { val m = (lo + hi) / 2; if (r(m) > ratio) lo = m else hi = m }
        val a = (lo + hi) / 2
        val sigma = d / (a + lambda(a))
        return (edge - a * sigma) to sigma
    }

    private fun pdf(x: Double) = exp(-0.5 * x * x) / sqrt(2 * Math.PI)
    /** the standard normal distribution function (Abramowitz and Stegun 7.1.26, error below 1.5e-7) */
    fun cdf(x: Double): Double {
        val t = 1.0 / (1.0 + 0.3275911 * abs(x) / sqrt(2.0))
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x / 2.0)
        return if (x >= 0) 0.5 * (1.0 + y) else 0.5 * (1.0 - y)
    }
}

/**
 * How far the bar's top edge may move up: the user's setting `vb_space_edge`. [OFF] is the printed rectangle (never moves), [CAUTIOUS] keeps the
 * letter's own low taps for a long way down ([SpaceParams.TAIL_K]), [BOLD] lets the boundary go much closer to the letter's landing point
 * ([SpaceParams.TAIL_K_BOLD]), which catches more Space taps that land on the bottom letter row and takes a few of those letters' low taps.
 */
enum class SpaceEdgeMode(val pref: String, val index: Int) {
    OFF("off", 0), CAUTIOUS("cautious", 1), BOLD("bold", 2);

    /** the parameters the offsets are built with; everything but the guard is the same in all modes */
    fun params(): SpaceParams = when (this) {
        OFF -> SpaceParams(maxShiftP = 0.0)
        CAUTIOUS -> SpaceParams()
        BOLD -> SpaceParams(tailK = SpaceParams.TAIL_K_BOLD)
    }

    companion object {
        const val DEFAULT_PREF = "bold"
        val DEFAULT = BOLD
        fun of(pref: String?): SpaceEdgeMode = entries.firstOrNull { it.pref == pref } ?: DEFAULT
        fun ofIndex(i: Int): SpaceEdgeMode = entries.firstOrNull { it.index == i } ?: DEFAULT
    }
}
