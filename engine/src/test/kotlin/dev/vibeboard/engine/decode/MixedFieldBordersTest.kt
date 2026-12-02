// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Jagged key borders (owner's report: two sets of border lines on top of each other, the second one saw-toothed, until the next key is typed). The decision function
 * reads live inputs on every call (the acronym state of Shift and Caps Lock, settings, the posture), and a trace asks it thousands of times: when an input changes
 * during the trace, the trace follows the old function in part and the new one in the rest. Such a trace used to pass every check ([RegionBorders.verify] asks the
 * function as it is now, and each line is a border of it somewhere), so the mixed picture was drawn and kept. Now the trace asks a spread of its own labels again
 * at the end ([RegionBorders.sameField]) and a trace of a changed function is reported, so that it is never drawn.
 */
class MixedFieldBordersTest {
    private class Layout(val geo: KeyboardGeometry) {
        val w = geo.widthPx.toInt()
        val h = geo.keys.maxOf { it.cy + it.h / 2 }.toInt()
        fun printedAt(x: Int, y: Int): Int {
            val k = geo.keyAt(x.toDouble(), y.toDouble())
                ?: geo.keys.filter { y >= it.cy - it.h / 2 && y < it.cy + it.h / 2 }.minByOrNull { abs(x - it.cx) - it.w / 2 }
                ?: geo.keys.minByOrNull { k -> val dx = maxOf(0.0, abs(x - k.cx) - k.w / 2); val dy = maxOf(0.0, abs(y - k.cy) - k.h / 2); dx * dx + dy * dy }!!
            return k.code
        }
    }

    private val std = KeyboardGeometry.standard()
    private val layouts = listOf(Layout(std), Layout(KeyboardGeometry(std.widthPx * 0.75, std.pitch * 0.75, std.keys.map { Key(it.code, it.cx * 0.75, it.cy * 0.8, it.w * 0.75, it.h * 0.8) })))
    private val movers: (Int) -> Boolean = { it in 'a'.code..'z'.code }

    /** a Free field with strongly moved centers and a random context, as the app builds it */
    private fun field(l: Layout, seed: Int, g: Double): (Int, Int) -> Int {
        val rnd = Random(seed)
        val geo = l.geo
        val off = HashMap<Int, DoubleArray>()
        for (k in geo.keys) if (k.isLetter || k.isDigit) off[k.code] = doubleArrayOf((rnd.nextDouble() - 0.5) * 0.8 * geo.pitch, (rnd.nextDouble() - 0.5) * 0.8 * geo.pitch)
        val lexNext = DoubleArray(KeyPrior.CODES.size)
        repeat(1 + rnd.nextInt(4)) { lexNext[rnd.nextInt(KeyPrior.CODES.size)] += rnd.nextDouble() }
        val prior = KeyPrior.mix(lexNext, lexNext.sum(), 0.001 + 0.3 * rnd.nextDouble(), KeyPriorParams(), 1)
        val tf = TapField(geo, TapField.candidates(geo), { off[it] }, 0.2, prior, TapFieldParams.free(g), sigmaYP = 0.25, slip = 0.01)
        return { x, y -> tf.decide(x.toDouble(), y.toDouble(), l.printedAt(x, y)) }
    }

    private fun trace(l: Layout, f: (Int, Int) -> Int): RegionBorders {
        val sx = IntArray(l.geo.keys.size) { l.geo.keys[it].cx.toInt().coerceIn(0, l.w - 1) }
        val sy = IntArray(l.geo.keys.size) { l.geo.keys[it].cy.toInt().coerceIn(0, l.h - 1) }
        return RegionBorders.trace(l.w, l.h, sx, sy, { a, b -> movers(a) || movers(b) }) { x, y -> f(x, y) }
    }

    @Test fun aFunctionThatChangesDuringTheTraceIsReportedAtAnyMomentAndSize() {
        for (l in layouts) for (seed in 0 until 6) for (switchAt in listOf(300, 1500, 4000)) {
            val a = field(l, seed, 1.0); val b = field(l, seed + 100, 1.0)
            var calls = 0
            val tr = trace(l) { x, y -> if (calls++ < switchAt) a(x, y) else b(x, y) }
            // the old check passes such a picture: it asks the function as it is now
            val verified = RegionBorders.verify(tr, 60, 1L, { p, q -> movers(p) || movers(q) }, Decision { x, y -> b(x, y) })
            assertFalse(tr.sameField, "layout ${l.w}, seed $seed, switch after $switchAt calls: the trace mixes two functions and must be reported (verify says $verified bad, ${tr.lines.size} lines, ${tr.spikes()} spikes)")
        }
    }

    @Test fun aMixedTraceIsSpikyAndDoubledAndTheOldChecksMissIt() {
        val l = layouts[0]
        val a = field(l, 1, 1.0); val b = field(l, 101, 1.0)
        val clean = trace(l, a)
        var calls = 0
        val mixed = trace(l) { x, y -> if (calls++ < 3000) a(x, y) else b(x, y) }
        assertTrue(clean.sameField && clean.complete)
        assertTrue(mixed.complete, "the safety limits do not catch it")
        assertEquals(0, RegionBorders.verify(mixed, 60, 1L, { p, q -> movers(p) || movers(q) }, Decision { x, y -> b(x, y) }), "the self-check passes it")
        assertTrue(mixed.lines.size > clean.lines.size * 3 / 2, "two sets of borders: ${mixed.lines.size} lines against ${clean.lines.size}")
        assertTrue(mixed.spikes() >= 20 && clean.spikes() <= 4, "saw teeth: ${mixed.spikes()} against ${clean.spikes()}")
    }

    @Test fun aSteadyFunctionIsNeverReportedAtAnySizeOrSetting() {
        var worst = 0
        for (l in layouts) for (seed in 0 until 25) for (g in listOf(0.5, 1.0, 2.0)) {
            val tr = trace(l, field(l, seed, g))
            assertTrue(tr.sameField, "layout ${l.w}, seed $seed, g $g: a steady function reported as changed")
            assertTrue(tr.complete)
            worst = maxOf(worst, tr.spikes())
        }
        assertTrue(worst <= 4, "a clean trace has at most a few spikes: $worst")
    }
}
