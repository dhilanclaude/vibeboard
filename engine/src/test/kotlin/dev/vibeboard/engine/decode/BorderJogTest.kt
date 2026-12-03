// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The border between a mark (comma or period) and the space bar has no jump (branch p3-borderjog; docs/engine-decoder.md, section "The space bar never takes a touch inside the comma
 * or the period", addendum). The rule "the bar never takes a point of a mark's printed cell" is a clip of the decision; the clip ended at the lower edge of the cell as the decision has it
 * (the learned center's shift included) and, for a mark learned low, below the printed cell's top, so beside and under the cell the bar's own border with the mark took over and the line
 * jogged sideways there by 9 to 33 px (a third of a key). The border (the x where the decision changes from the mark to the bar, by pixel rows, from the printed row's top down to
 * the keyboard's lower edge and below it) must not move by more than [MAX_STEP] px from one pixel row to the next (the line tracer's smallest step is 1 px; the slope of the natural border is
 * at most 0.2 px per row, and the grid is half a pixel).
 */
class BorderJogTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val comma = ','.code; private val period = '.'.code; private val space = 32

    /** the prior after a word that could end: the bar 84 %, the marks 4-6 %, a few letters (as in PunctByTouchTest) */
    private fun afterWord(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.0005 }
        p[KeyPrior.indexOf(space)] = 0.84; p[KeyPrior.indexOf(period)] = 0.057; p[KeyPrior.indexOf(comma)] = 0.038
        for ((c, v) in listOf('s' to 0.02, 'r' to 0.01, 'n' to 0.01)) p[KeyPrior.indexOf(c.code)] = v
        return KeyPrior(p, 0.0, 3)
    }

    /** the x where the decision first changes from the mark to the bar scanning toward the bar (direction [dir]) from the mark's center at height [y]; NaN if it does not */
    private fun border(f: TapField, mark: Int, dir: Int, y: Double): Double {
        val k = geo.byCode[mark]!!
        var prev = -1; var i = 0
        while (i < 2 * 3 * 108) {
            val x = k.cx - dir * 60.0 + dir * i * 0.5
            val l = f.decide(x, y, geo.printedKey(x, y).code)
            if (prev == mark && l == space) return x
            prev = l; i++
        }
        return Double.NaN
    }

    private fun worstStep(f: TapField, mark: Int, dir: Int): Pair<Double, String> {
        val k = geo.byCode[mark]!!
        var prev = Double.NaN; var worst = 0.0; var at = ""
        var y = k.cy - k.h / 2 + 1.0
        while (y <= k.cy + k.h / 2 + 40.0) {
            val b = border(f, mark, dir, y)
            if (!prev.isNaN() && !b.isNaN() && Math.abs(b - prev) > worst) { worst = Math.abs(b - prev); at = "y=%.0f (%.0f px from the cell's bottom)".format(y, y - (k.cy + k.h / 2)) }
            prev = b; y += 1.0
        }
        return worst to at
    }

    @Test fun theBorderBetweenAMarkAndTheBarDoesNotJump() {
        val offsets = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, -20.0), doubleArrayOf(12.0, -25.0), doubleArrayOf(-10.0, -10.0), doubleArrayOf(0.0, 15.0), doubleArrayOf(8.0, 25.0))
        var worstAll = 0.0; var where = ""
        for ((mn, p) in listOf("free" to TapFieldParams.free(1.0), "balanced" to TapFieldParams.balanced(1.0), "protected" to TapFieldParams.protected(1.0))) {
            for (off in offsets) for ((pn, pr) in listOf("no context" to null, "after a word" to afterWord())) {
                for ((mark, dir) in listOf(comma to 1, period to -1)) {
                    // the same learned shift for the period, mirrored toward the bar by the sign of dir for x (so that both marks move away from and toward the bar)
                    val o = doubleArrayOf(off[0] * dir, off[1])
                    val f = TapField(geo, codes, { if (it == mark) o else null }, 0.25, pr, p, sigmaYP = 0.285, slip = 0.01)
                    val (w, at) = worstStep(f, mark, dir)
                    if (w > worstAll) { worstAll = w; where = "$mn, ${mark.toChar()}, shift ${o[0]},${o[1]}, $pn, $at" }
                }
            }
        }
        println("BORDERJOG worst one-row step of a mark/bar border %.1f px (%s)".format(worstAll, where))
        assertTrue(worstAll <= MAX_STEP, "the border between a mark and the bar jumps by %.1f px (%s)".format(worstAll, where))
    }

    @Test fun theBarStillNeverTakesAPointOfAMarksCellOrBelowIt() {
        // the rule itself (the bar never takes the printed cell) holds on the cell and under it down to the keyboard's edge, for marks learned up, down, sideways
        for (off in listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, -20.0), doubleArrayOf(0.0, 25.0), doubleArrayOf(12.0, -25.0))) for (mark in listOf(comma, period)) {
            val f = TapField(geo, codes, { if (it == mark) off else null }, 0.25, afterWord(), TapFieldParams.free(1.0), sigmaYP = 0.285, slip = 0.01)
            val k = geo.byCode[mark]!!
            val left = k.cx - k.w / 2 + off[0].coerceAtLeast(0.0) + 1.0; val right = k.cx + k.w / 2 + off[0].coerceAtMost(0.0) - 1.0
            var y = k.cy - k.h / 2 + 1.0
            while (y <= k.cy + k.h / 2 + 40.0) {
                var x = left
                while (x <= right) { assertTrue(f.decide(x, y, geo.printedKey(x, y).code) != space, "the bar took (%.0f, %.0f) of ${mark.toChar()}'s cell (shift ${off[0]},${off[1]})".format(x, y)); x += 6.0 }
                y += 3.0
            }
        }
    }

    private companion object { const val MAX_STEP = 2.0 }
}
