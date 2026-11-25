// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Additive statistics of tap offsets d = (touch - key centre) / P of one key (the export's cell sums, or built from tap rows). */
class KeySums(var n: Double = 0.0, var sx: Double = 0.0, var sy: Double = 0.0, var sxx: Double = 0.0, var syy: Double = 0.0, var sxy: Double = 0.0) {
    fun add(o: KeySums) { n += o.n; sx += o.sx; sy += o.sy; sxx += o.sxx; syy += o.syy; sxy += o.sxy }
    fun addTap(dx: Double, dy: Double) { n += 1; sx += dx; sy += dy; sxx += dx * dx; syy += dy * dy; sxy += dx * dy }
    val mx get() = if (n > 0) sx / n else 0.0
    val my get() = if (n > 0) sy / n else 0.0
}

/** Symmetric 2x2 matrix. */
class Cov2(val a: Double, val b: Double, val d: Double) {
    val det get() = a * d - b * b
    operator fun times(s: Double) = Cov2(a * s, b * s, d * s)
    fun floored(minSd: Double): Cov2 {
        val aa = max(a, minSd * minSd); val dd = max(d, minSd * minSd)
        val lim = 0.95 * sqrt(aa * dd)
        return Cov2(aa, b.coerceIn(-lim, lim), dd)
    }
}

/** Learned landing distribution of one key in P units: [ox], [oy] = offset of the mean from the cell centre, [cov] = full covariance. */
class KeyParams(val code: Int, val ox: Double, val oy: Double, val cov: Cov2, val n: Double)

enum class TouchVariant { PER_KEY, PER_KEY_RAW, GROUP_ONLY, ISOTROPIC_CENTRES }

class FitOptions(
    val kappaMean: Double = 10.0,
    val kappaCov: Double = 15.0,
    /** pseudo-taps with which a row-and-hand group is shrunk toward the pooled letter statistics */
    val groupKappa: Double = 30.0,
    /** share of taps drawn from the wide component, and its covariance scale (the core scale follows so that the total covariance is kept) */
    val tailWeight: Double = 0.0,
    val tailScale: Double = 4.0,
    /** share of taps anywhere on the keyboard */
    val outlier: Double = 0.002,
    /**
     * space bar: when set, (mean, sd) of the vertical offset in P replace the fitted values (for statistics whose space cells are cut off at
     * the bar's top edge, where a plain fit of the truncated values is too narrow). Default: none, the bar is fitted like every other key.
     */
    val spaceY: Pair<Double, Double>? = null,
    val floorSd: Double = 0.06,
    val variant: TouchVariant = TouchVariant.PER_KEY,
    /** multiplies every covariance (a deliberately mis-set model, for sensitivity runs) */
    val covScale: Double = 1.0,
    /** share of a letter's taps that slip onto an adjacent letter's core ([TouchModel.slip]; 0: none) and the weights of the directions ([TouchModel.slipDirections]) */
    val slip: Double = 0.0,
    val slipDirections: DoubleArray = TouchModel.SLIP_DIRECTIONS,
)

/**
 * P(touch point | intended key): per key a 2-D Gaussian (mean = centre + learned offset) as a two-scale mixture
 * (core and wide, same mean) plus a small uniform share over the keyboard. Coordinates in and out are keyboard px.
 *
 * Slips (docs/engine-decoder.md, section "Slips"): with [slip] > 0 a share [slip] of the taps aimed at a letter land squarely on an adjacent letter, drawn
 * from that letter's core Gaussian; the adjacent letters ([TapField.adjacent]: cells sharing a border) share the slip by the weights [slipDirections]
 * (same row, the row above, the row below), normalised over the neighbours the letter has. So the evidence a single tap gives against an adjacent letter
 * saturates: at a letter's centre the neighbour's density is never below about [slip] x its weight of the letter's own, however narrow the core. With
 * [slip] = 0 the model is the one before (same values, same random draws).
 */
class TouchModel(val geometry: KeyboardGeometry, params: List<KeyParams>, val tailWeight: Double, val tailScale: Double, val outlier: Double,
                 val slip: Double = 0.0, val slipDirections: DoubleArray = SLIP_DIRECTIONS) {
    val keyCodes: IntArray = params.map { it.code }.toIntArray()
    private val index = HashMap<Int, Int>().also { m -> keyCodes.forEachIndexed { i, c -> m[c] = i } }
    val params: List<KeyParams> = params
    private val pitch = geometry.pitch
    private val coreScale = if (tailWeight <= 0) 1.0 else max(0.15, (1 - tailWeight * tailScale) / (1 - tailWeight))
    private val n = params.size
    private val mxP = DoubleArray(n); private val myP = DoubleArray(n)
    // core and wide: inverse covariance entries and log normalisers
    private val ia = DoubleArray(n); private val ib = DoubleArray(n); private val id = DoubleArray(n); private val lc = DoubleArray(n)
    private val wa = DoubleArray(n); private val wb = DoubleArray(n); private val wd = DoubleArray(n); private val lw = DoubleArray(n)
    private val lWeightCore = ln(max(1e-12, 1 - tailWeight - outlier))
    /** per key: the adjacent letters a slip lands on (indices), their shares (sum 1) and ln(slip x share); empty when [slip] is 0 or the key is not a letter */
    private val slipTo: Array<IntArray>
    private val slipShare: Array<DoubleArray>
    private val slipLn: Array<DoubleArray>
    private val lWeightCoreSlip: Double = ln(max(1e-12, 1 - tailWeight - outlier - slip))
    private val lWeightWide = if (tailWeight > 0) ln(tailWeight) else Double.NEGATIVE_INFINITY
    private val lOutlier = ln(max(1e-12, outlier)) - ln(geometry.areaP)
    private val chol = Array(n) { DoubleArray(3) }       // core Cholesky (l11, l21, l22)
    private val cholW = Array(n) { DoubleArray(3) }

    init {
        for ((i, p) in params.withIndex()) {
            val k = geometry.byCode[p.code]!!
            mxP[i] = k.cx / pitch + p.ox; myP[i] = k.cy / pitch + p.oy
            val core = p.cov * coreScale; val wide = p.cov * tailScale
            fun setup(c: Cov2, a: DoubleArray, b: DoubleArray, d: DoubleArray, l: DoubleArray, ch: Array<DoubleArray>) {
                val det = c.det
                a[i] = c.d / det; b[i] = -c.b / det; d[i] = c.a / det
                l[i] = -ln(2 * PI) - 0.5 * ln(det)
                val l11 = sqrt(c.a); val l21 = c.b / l11; val l22 = sqrt(max(1e-12, c.d - l21 * l21))
                ch[i][0] = l11; ch[i][1] = l21; ch[i][2] = l22
            }
            setup(core, ia, ib, id, lc, chol)
            setup(wide, wa, wb, wd, lw, cholW)
        }
        require(slip in 0.0..0.2) { "slip $slip" }
        val nb = if (slip > 0) slipNeighbours(geometry, keyCodes, slipDirections) else null
        slipTo = Array(n) { i -> nb?.get(i)?.first ?: IntArray(0) }
        slipShare = Array(n) { i -> nb?.get(i)?.second ?: DoubleArray(0) }
        slipLn = Array(n) { i -> DoubleArray(slipShare[i].size) { ln(slip * slipShare[i][it]) } }
    }

    /** this model with another slip share (and direction weights); everything else the same */
    fun withSlip(s: Double, directions: DoubleArray = slipDirections): TouchModel = TouchModel(geometry, params, tailWeight, tailScale, outlier, s, directions)

    /** the adjacent letters (key codes) a tap aimed at [code] can slip onto, with their shares; empty without slips */
    fun slipTargets(code: Int): List<Pair<Int, Double>> = index[code]?.let { i -> slipTo[i].indices.map { keyCodes[slipTo[i][it]] to slipShare[i][it] } } ?: emptyList()

    private fun coreLog(j: Int, xp: Double, yp: Double): Double {
        val dx = xp - mxP[j]; val dy = yp - myP[j]
        return lc[j] - 0.5 * (dx * dx * ia[j] + 2 * dx * dy * ib[j] + dy * dy * id[j])
    }

    fun hasKey(code: Int) = index.containsKey(code)
    fun param(code: Int): KeyParams = params[index[code]!!]

    /** Centre of the key shifted by its learned offset, px (the personal hit region rule). */
    fun shiftedCentre(code: Int): DoubleArray {
        val i = index[code]!!
        return doubleArrayOf(mxP[i] * pitch, myP[i] * pitch)
    }

    /** log density (per P^2) of a touch at (x, y) px given the intended key [code]. */
    /** whether [code] has a key model here (logDensity throws otherwise) */
    fun covers(code: Int): Boolean = index.containsKey(code)

    fun logDensity(code: Int, x: Double, y: Double): Double = logDensityIdx(index[code]!!, x / pitch, y / pitch)

    fun logDensityIdx(i: Int, xp: Double, yp: Double): Double {
        val dx = xp - mxP[i]; val dy = yp - myP[i]
        val q = dx * dx * ia[i] + 2 * dx * dy * ib[i] + dy * dy * id[i]
        val to = slipTo[i]
        val core = (if (to.isEmpty()) lWeightCore else lWeightCoreSlip) + lc[i] - 0.5 * q
        var m = max(core, lOutlier)
        var wideTerm = Double.NEGATIVE_INFINITY
        if (tailWeight > 0) {
            val qw = dx * dx * wa[i] + 2 * dx * dy * wb[i] + dy * dy * wd[i]
            wideTerm = lWeightWide + lw[i] - 0.5 * qw
            m = max(m, wideTerm)
        }
        var s = exp(core - m) + exp(lOutlier - m)
        if (tailWeight > 0) s += exp(wideTerm - m)
        if (to.isEmpty()) return m + ln(s)
        // slips onto the adjacent letters' cores (a running log-sum-exp, no allocation)
        val sl = slipLn[i]
        for (k in to.indices) {
            val t = sl[k] + coreLog(to[k], xp, yp)
            if (t > m) { s = s * exp(m - t) + 1.0; m = t } else s += exp(t - m)
        }
        return m + ln(s)
    }

    fun indexOf(code: Int): Int = index[code] ?: -1

    /** Draws a touch (px) for a tap aimed at [code]. */
    fun sample(code: Int, rnd: Random): DoubleArray {
        val i = index[code]!!
        val u = rnd.nextDouble()
        if (u < outlier) {
            val g = geometry
            val top = g.keys.minOf { it.cy - it.h / 2 }; val bottom = g.keys.maxOf { it.cy + it.h / 2 }
            return doubleArrayOf(rnd.nextDouble() * g.widthPx, top + rnd.nextDouble() * (bottom - top))
        }
        if (slipTo[i].isNotEmpty() && rnd.nextDouble() < slip / max(1e-12, 1 - outlier)) {
            // a slip: the core of an adjacent letter, chosen by the shares
            var u2 = rnd.nextDouble(); var k = 0
            while (k < slipTo[i].size - 1 && u2 >= slipShare[i][k]) { u2 -= slipShare[i][k]; k++ }
            val j = slipTo[i][k]; val c = chol[j]
            val z1 = rnd.nextGaussian(); val z2 = rnd.nextGaussian()
            return doubleArrayOf((mxP[j] + c[0] * z1) * pitch, (myP[j] + c[1] * z1 + c[2] * z2) * pitch)
        }
        val wide = tailWeight > 0 && rnd.nextDouble() < tailWeight / max(1e-12, 1 - outlier - (if (slipTo[i].isEmpty()) 0.0 else slip))
        val ch = if (wide) cholW[i] else chol[i]
        val z1 = rnd.nextGaussian(); val z2 = rnd.nextGaussian()
        val dx = ch[0] * z1; val dy = ch[1] * z1 + ch[2] * z2
        return doubleArrayOf((mxP[i] + dx) * pitch, (myP[i] + dy) * pitch)
    }

    companion object {
        /** the weights of a slip's directions: an adjacent letter in the same row, in the row above, in the row below (generic: every neighbour alike) */
        val SLIP_DIRECTIONS = doubleArrayOf(1.0, 1.0, 1.0)

        /**
         * For each of [codes]: the adjacent letters ([TapField.adjacent]) as indices into [codes], and their shares of a slip by [directions] (same row: centres
         * within 0.3 pitch vertically; above; below), normalised to 1. Keys that are not letters, or have no adjacent letter, get none.
         */
        fun slipNeighbours(geometry: KeyboardGeometry, codes: IntArray, directions: DoubleArray): Array<Pair<IntArray, DoubleArray>> {
            val p = geometry.pitch
            val keys = codes.map { geometry.byCode[it] }
            return Array(codes.size) { i ->
                val a = keys[i]
                if (a == null || !a.isLetter) return@Array Pair(IntArray(0), DoubleArray(0))
                val js = codes.indices.filter { j -> j != i && keys[j]?.isLetter == true && TapField.adjacent(a, keys[j]!!, p) }
                val w = js.map { j -> val b = keys[j]!!; directions[if (Math.abs(b.cy - a.cy) < 0.3 * p) 0 else if (b.cy < a.cy) 1 else 2] }
                val tot = w.sum()
                if (js.isEmpty() || tot <= 0) Pair(IntArray(0), DoubleArray(0))
                else Pair(js.filterIndexed { k, _ -> w[k] > 0 }.toIntArray(), w.filter { it > 0 }.map { it / tot }.toDoubleArray())
            }
        }

        /** Hand-made model: every key a Gaussian of the given sd (in P) around its (shifted) centre. */
        fun simple(geometry: KeyboardGeometry, sd: Double, offsets: (Key) -> DoubleArray = { doubleArrayOf(0.0, 0.0) },
                   tailWeight: Double = 0.0, tailScale: Double = 4.0, outlier: Double = 0.002, slip: Double = 0.0,
                   slipDirections: DoubleArray = SLIP_DIRECTIONS): TouchModel {
            val ps = geometry.keys.map { k ->
                val o = offsets(k)
                val s = if (k.code == 32) 1.5 * sd else sd   // the bar is much larger than a letter key, so its spread is 1.5 times a key's (a generic choice); isotropic
                KeyParams(k.code, o[0], o[1], Cov2(s * s, 0.0, s * s), 0.0)
            }
            return TouchModel(geometry, ps, tailWeight, tailScale, outlier, slip, slipDirections)
        }

        /** Fits a model from per-key offset sums (keys by code; missing keys fall back to their row-and-hand group). */
        fun fit(geometry: KeyboardGeometry, sums: Map<Int, KeySums>, o: FitOptions = FitOptions()): TouchModel {
            // pooled letters
            val glob = KeySums()
            for ((c, s) in sums) if (c in 'a'.code..'z'.code) glob.add(s)
            val gMean = if (glob.n >= 5) doubleArrayOf(glob.mx, glob.my) else doubleArrayOf(0.0, 0.0)
            val gCov = if (glob.n >= 5) secondMoment(glob, gMean[0], gMean[1]) else Cov2(0.09, 0.0, 0.09)
            // isotropic variant: one sd for all keys, printed centres
            if (o.variant == TouchVariant.ISOTROPIC_CENTRES) {
                val v = if (glob.n >= 5) (glob.sxx + glob.syy) / (2 * glob.n) else 0.09
                return TouchModel(geometry, geometry.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(v * o.covScale, 0.0, v * o.covScale), sums[it.code]?.n ?: 0.0) }, o.tailWeight, o.tailScale, o.outlier, o.slip, o.slipDirections)
            }
            // row-and-hand groups
            val groupSums = HashMap<Int, KeySums>()
            fun gid(k: Key) = geometry.row(k) * 2 + geometry.hand(k)
            for (k in geometry.keys) sums[k.code]?.let { groupSums.getOrPut(gid(k)) { KeySums() }.add(it) }
            val groups = HashMap<Int, Pair<DoubleArray, Cov2>>()
            for ((g, s) in groupSums) groups[g] = posterior(s, gMean, gCov, o.groupKappa, o.groupKappa)
            val params = ArrayList<KeyParams>()
            for (k in geometry.keys) {
                val s = sums[k.code] ?: KeySums()
                val gp = groups[gid(k)] ?: Pair(gMean, gCov)
                val (mean, cov) = when (o.variant) {
                    TouchVariant.GROUP_ONLY -> gp
                    TouchVariant.PER_KEY_RAW -> if (s.n >= 5) posterior(s, gp.first, gp.second, 0.0, 0.0) else gp
                    else -> posterior(s, gp.first, gp.second, o.kappaMean, o.kappaCov)
                }
                var oy = mean[1]; var c = cov
                if (k.code == 32 && o.spaceY != null) { oy = o.spaceY.first; c = Cov2(cov.a, 0.0, o.spaceY.second * o.spaceY.second) }
                params += KeyParams(k.code, mean[0], oy, c.floored(o.floorSd) * o.covScale, s.n)
            }
            return TouchModel(geometry, params, o.tailWeight, o.tailScale, o.outlier, o.slip, o.slipDirections)
        }

        private fun secondMoment(s: KeySums, mx: Double, my: Double): Cov2 =
            Cov2(s.sxx / s.n - mx * mx, s.sxy / s.n - mx * my, s.syy / s.n - my * my)

        /** Shrinks the sample mean and the scatter about the posterior mean toward a prior (mean, covariance). */
        private fun posterior(s: KeySums, pMean: DoubleArray, pCov: Cov2, km: Double, kc: Double): Pair<DoubleArray, Cov2> {
            val n = s.n
            if (n <= 0) return Pair(pMean, pCov)
            val mx = (n * s.mx + km * pMean[0]) / (n + km); val my = (n * s.my + km * pMean[1]) / (n + km)
            // scatter about (mx, my)
            val sxx = s.sxx - 2 * mx * s.sx + n * mx * mx
            val syy = s.syy - 2 * my * s.sy + n * my * my
            val sxy = s.sxy - mx * s.sy - my * s.sx + n * mx * my
            val d = n + kc
            return Pair(doubleArrayOf(mx, my), Cov2((sxx + kc * pCov.a) / d, (sxy + kc * pCov.b) / d, (syy + kc * pCov.d) / d))
        }
    }
}
