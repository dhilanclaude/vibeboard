// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * Fit of the touch model d = b + A m + noise from the stored sums. Every cell gets its own intercept b (a cell is one key,
 * context and speed bin, so key offsets and speed-dependent offsets are absorbed), the slope A is shared by all cells
 * passed in. Fitting a subset of cells (one ctx, one speed bin, ...) gives that subset's A and noise.
 *
 * d = (touch - target center)/P, m = (target center - previous same-side touch)/P.
 * Matrices are row-major: dx = bx + a[0] mx + a[1] my, dy = by + a[2] mx + a[3] my.
 */
class TouchRegression(
    val a: DoubleArray,
    /** per input cell (same order): intercept (bx, by) and number of taps with m, NaN intercept where the cell had none */
    val intercepts: List<DoubleArray>,
    val cellCounts: DoubleArray,
    /** residual covariance (xx, yy, xy) */
    val residualCov: DoubleArray,
    val n: Double,
    val dof: Double,
)

/** Mean and within-cell covariance of d over cells (all taps, not only those with m). */
class TouchSpread(val means: List<DoubleArray>, val cov: DoubleArray, val n: Double)

object TouchFit {
    fun regression(cells: List<TouchCell>): TouchRegression? {
        var cmm = DoubleArray(4); var cmd = DoubleArray(4); var cdd = DoubleArray(3)
        var n = 0.0; var used = 0
        val means = cells.map { c ->
            val k = c.nm
            if (k < 2) return@map null
            used++; n += k
            val v = c.v
            val mxm = v[TouchCell.SMX] / k; val mym = v[TouchCell.SMY] / k
            val dxm = v[TouchCell.MDX] / k; val dym = v[TouchCell.MDY] / k
            cmm[0] += v[TouchCell.SMXX] - v[TouchCell.SMX] * mxm
            cmm[1] += v[TouchCell.SMXY] - v[TouchCell.SMX] * mym
            cmm[2] += v[TouchCell.SMXY] - v[TouchCell.SMY] * mxm
            cmm[3] += v[TouchCell.SMYY] - v[TouchCell.SMY] * mym
            cmd[0] += v[TouchCell.SMXDX] - v[TouchCell.SMX] * dxm
            cmd[1] += v[TouchCell.SMXDY] - v[TouchCell.SMX] * dym
            cmd[2] += v[TouchCell.SMYDX] - v[TouchCell.SMY] * dxm
            cmd[3] += v[TouchCell.SMYDY] - v[TouchCell.SMY] * dym
            cdd[0] += v[TouchCell.MDXX] - v[TouchCell.MDX] * dxm
            cdd[1] += v[TouchCell.MDYY] - v[TouchCell.MDY] * dym
            cdd[2] += v[TouchCell.MDXY] - v[TouchCell.MDX] * dym
            doubleArrayOf(mxm, mym, dxm, dym)
        }
        if (used == 0) return null
        val det = cmm[0] * cmm[3] - cmm[1] * cmm[2]
        if (Math.abs(det) < 1e-12) return null
        // B = cmm^-1 cmd (rows: m components, columns: d components); A = B^T
        val inv = doubleArrayOf(cmm[3] / det, -cmm[1] / det, -cmm[2] / det, cmm[0] / det)
        val b = doubleArrayOf(
            inv[0] * cmd[0] + inv[1] * cmd[2], inv[0] * cmd[1] + inv[1] * cmd[3],
            inv[2] * cmd[0] + inv[3] * cmd[2], inv[2] * cmd[1] + inv[3] * cmd[3])
        val a = doubleArrayOf(b[0], b[2], b[1], b[3])
        // SSE = Cdd - B^T Cmd
        val sse = doubleArrayOf(
            cdd[0] - (b[0] * cmd[0] + b[2] * cmd[2]),
            cdd[1] - (b[1] * cmd[1] + b[3] * cmd[3]),
            cdd[2] - (b[0] * cmd[1] + b[2] * cmd[3]))
        val dof = n - used - 2
        val cov = if (dof > 0) doubleArrayOf(sse[0] / dof, sse[1] / dof, sse[2] / dof) else doubleArrayOf(Double.NaN, Double.NaN, Double.NaN)
        val inter = means.map { m ->
            if (m == null) doubleArrayOf(Double.NaN, Double.NaN)
            else doubleArrayOf(m[2] - (a[0] * m[0] + a[1] * m[1]), m[3] - (a[2] * m[0] + a[3] * m[1]))
        }
        return TouchRegression(a, inter, DoubleArray(cells.size) { cells[it].nm }, cov, n, dof)
    }

    /** Means per cell and the pooled within-cell covariance (xx, yy, xy) of d. */
    fun spread(cells: List<TouchCell>): TouchSpread {
        val cov = DoubleArray(3); var n = 0.0; var used = 0
        val means = cells.map { c ->
            val k = c.n
            if (k < 1) return@map doubleArrayOf(Double.NaN, Double.NaN)
            val v = c.v
            val mx = v[TouchCell.SDX] / k; val my = v[TouchCell.SDY] / k
            cov[0] += v[TouchCell.SDXX] - v[TouchCell.SDX] * mx
            cov[1] += v[TouchCell.SDYY] - v[TouchCell.SDY] * my
            cov[2] += v[TouchCell.SDXY] - v[TouchCell.SDX] * my
            n += k; used++
            doubleArrayOf(mx, my)
        }
        val dof = n - used
        if (dof > 0) for (i in 0..2) cov[i] /= dof else for (i in 0..2) cov[i] = Double.NaN
        return TouchSpread(means, cov, n)
    }
}
