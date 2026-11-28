// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The key decision with the user's own context weight ("Custom context weight", app: ContextWeight): with the setting off the parameters are main's
 * (gamma 0.5) and every decision is main's; with it on the decision is the argmax of the definition at the given gamma. Synthetic geometry, priors, offsets.
 */
class ContextGammaDecisionTest {
    private val geo = KeyboardGeometry.standard()
    private val cands = TapField.candidates(geo)
    private val top = geo.keys.minOf { it.cy - it.h / 2 }; private val bottom = geo.keys.maxOf { it.cy + it.h / 2 }

    private fun randomPrior(rnd: Random): KeyPrior {
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        if (rnd.nextInt(3) == 0) lexNext[KeyPrior.indexOf(32)] += 2 * rnd.nextDouble()
        return KeyPrior.mix(lexNext, lexNext.sum(), 0.001 + 0.3 * rnd.nextDouble(), KeyPriorParams(), 1)
    }
    private fun printed(x: Double, y: Double): Key = geo.keyAt(x, y) ?: geo.keys.minByOrNull { k -> (k.cx - x) * (k.cx - x) + (k.cy - y) * (k.cy - y) }!!

    /** the same synthetic field (offsets, width, prior from [seed]) under different parameters */
    private fun field(seed: Int, p: TapFieldParams): TapField {
        val r = Random(seed)
        val m = HashMap<Int, DoubleArray>()
        for (k in geo.keys) if (k.isLetter || k.isDigit) m[k.code] = doubleArrayOf((r.nextDouble() - 0.5) * 0.3 * geo.pitch, (r.nextDouble() - 0.5) * 0.3 * geo.pitch)
        return TapField(geo, cands, { m[it] }, 0.15 + 0.2 * r.nextDouble(), randomPrior(r), p)
    }

    @Test fun offIsMainsDecisionOnALargeSample() {
        val rnd = Random(31); var n = 0; var moved = 0
        for (f in 0 until 100) {
            val mode = if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE
            val main = field(f, if (mode == TapMode.FREE) TapFieldParams.free(0.5) else TapFieldParams.protected(0.5))
            val off = field(f, TapFieldParams.of(mode)!!)   // what the app uses with the setting off: the defaults
            repeat(2000) {
                val x = -20 + rnd.nextDouble() * (geo.widthPx + 40); val y = top - 20 + rnd.nextDouble() * (bottom - top + 40)
                val p = printed(x, y).code
                val d = off.decide(x, y, p)
                assertEquals(main.decide(x, y, p), d, "at $x,$y"); n++; if (d != p) moved++
            }
        }
        println("CONTEXTGAMMA off: $n points, $moved decided away from the printed key, 0 differences from main")
        assertTrue(moved > 1000)
    }

    @Test fun onIsTheArgmaxAtTheGivenGamma() {
        val rnd = Random(32); var n = 0; var differFromHalf = 0
        for (g in listOf(0.0, 0.25, 1.0, 1.7, 2.0)) for (f in 0 until 40) {
            val mode = if (f % 2 == 0) TapMode.PROTECTED else TapMode.FREE
            val a = field(f, TapFieldParams.of(mode, g)!!); val half = field(f, TapFieldParams.of(mode, 0.5)!!)
            repeat(1500) {
                val x = -20 + rnd.nextDouble() * (geo.widthPx + 40); val y = top - 20 + rnd.nextDouble() * (bottom - top + 40)
                val p = printed(x, y).code
                val d = a.decide(x, y, p)
                assertEquals(a.decideBrute(x, y, p), d, "gamma $g at $x,$y")
                if (d != half.decide(x, y, p)) differFromHalf++
                n++
            }
            // the definition's terms: Free has no cap, so each key's context term is exactly g / 0.5 times the one at 0.5 (gamma 0: none)
            if (mode == TapMode.FREE) for (k in cands) assertEquals(maxOf(g / 0.5 * half.term(k), -TapFieldParams.FREE_CAP), a.term(k), 1e-9, "term of $k at gamma $g (Free caps the lead at FREE_CAP)")
        }
        println("CONTEXTGAMMA on: $n points equal to the brute-force argmax at gamma 0, 0.25, 1, 1.7, 2; $differFromHalf differ from gamma 0.5")
        assertTrue(differFromHalf > 0)
    }
}
