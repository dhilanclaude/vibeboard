// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The ranking fit's additions (docs/engine-swipe.md, section 10): speed-dependent tolerances, stray points, the second search pass, the personal step. */
class SwipeTolerancesTest {
    private val geo = KeyboardGeometry.standard()

    /** a trace through the key centers of [word], a point every 9 px, [msPerPoint] ms apart; [stray] moves one middle point by that many px up */
    private fun trace(word: String, msPerPoint: Int = 8, stray: Int = 0, endDx: Int = 0): SwipeTrace {
        val ks = SwipeKeys.pathKeys(word)!!
        val xs = ArrayList<Int>(); val ys = ArrayList<Int>()
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(1, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 9).toInt())
            for (s in 0 until steps) { val f = s.toDouble() / steps; xs += Math.round(a.cx + f * (b.cx - a.cx)).toInt(); ys += Math.round(a.cy + f * (b.cy - a.cy)).toInt() }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        xs += Math.round(e.cx).toInt() + endDx; ys += Math.round(e.cy).toInt()
        if (stray != 0) ys[xs.size / 2] -= stray
        return SwipeTrace(xs.toIntArray(), ys.toIntArray(), IntArray(xs.size) { it * msPerPoint })
    }

    private fun ll(t: SwipeTrace, word: String, p: SwipeParams): Double {
        val r = Resampled.of(t, geo.pitch, p.step, p.minPoints, p.maxPoints, p.minLength)!!
        return SwipeScorer(SwipeKeys(geo, p), p).logLik(r, SwipeKeys.pathKeys(word)!!)
    }

    private fun off() = SwipeParams().also { it.speedExp = 0.0; it.tailEps = 0.0; it.endEps = 0.0 }

    @Test fun newParametersRoundTripThroughText() {
        val p = SwipeParams().also { it.speedExp = 0.42; it.tailEps = 0.0123; it.endEps = 0.05; it.retryBeam = 2500; it.retryMin = 3 }
        val q = SwipeParams.parse(p.toText())
        assertEquals(0.42, q.speedExp); assertEquals(0.0123, q.tailEps); assertEquals(0.05, q.endEps); assertEquals(2500, q.retryBeam); assertEquals(3, q.retryMin)
        assertEquals(p.toText(), q.toText())
    }

    @Test fun resampledTraceKnowsItsDrawingSpeed() {
        val t = trace("qp", msPerPoint = 8)
        val r = Resampled.of(t, geo.pitch, 0.25, 6, 96, 0.6)!!
        assertEquals(r.length / (t.durationMs / 1000.0), r.speed, 1e-9)
        assertEquals(0.0, Resampled(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 0.0), 1.0, 1.0).speed)
    }

    @Test fun speedScaleIsOneAtTheReferenceAndClamped() {
        val p = SwipeParams().also { it.speedExp = 0.3 }
        assertEquals(1.0, p.speedScale(SwipeParams.SPEED_REF), 1e-12)
        assertEquals(4.0.pow(0.3), p.speedScale(4 * SwipeParams.SPEED_REF), 1e-12)
        assertEquals(4.0.pow(0.3), p.speedScale(100 * SwipeParams.SPEED_REF), 1e-12)
        assertEquals(1.0, p.speedScale(0.0))
        assertEquals(1.0, off().speedScale(40.0))
    }

    @Test fun withEverythingOffTheSpeedDoesNotMatter() {
        val p = off()
        assertEquals(ll(trace("hello", 8), "hello", p), ll(trace("hello", 30), "hello", p), 1e-9)
        val q = off().also { it.speedExp = 0.3 }
        // a slow swipe (30 ms per 9 px = 2.8 keys/s) gets tighter tolerances than a fast one: a misfit word costs it more
        val slow = ll(trace("hello", 30), "jello", q) - ll(trace("hello", 30), "hello", q)
        val fast = ll(trace("hello", 3), "jello", q) - ll(trace("hello", 3), "hello", q)
        assertTrue(slow < fast, "slow $slow, fast $fast")
    }

    @Test fun aStrayPointCostsLessWithTheTail() {
        val clean = trace("hello"); val stray = trace("hello", stray = 300)
        val g = off(); val t = off().also { it.tailEps = 0.01 }
        val dropGauss = ll(stray, "hello", g) - ll(clean, "hello", g)
        val dropTail = ll(stray, "hello", t) - ll(clean, "hello", t)
        assertTrue(dropGauss < 0 && dropTail < 0)
        assertTrue(dropTail > dropGauss, "with the tail $dropTail, Gaussian $dropGauss")
        // and on a clean trace the tail changes little
        assertTrue(abs(ll(clean, "hello", t) - ll(clean, "hello", g)) < 0.05 * abs(ll(clean, "hello", g)) + 1.0)
    }

    @Test fun aFarLiftOffCostsLessWithTheEndTail() {
        val far = trace("hello", endDx = 250)
        val g = off(); val e = off().also { it.endEps = 0.05 }
        assertTrue(ll(far, "hello", e) - ll(trace("hello"), "hello", e) > ll(far, "hello", g) - ll(trace("hello"), "hello", g))
    }

    @Test fun theSecondPassRunsWhenTheFirstFindsTooLittle() {
        val lex = Lexicon.of("hello" to 50, "help" to 80, "jello" to 5, "hell" to 40, "yellow" to 30, "the" to 1000)
        val narrow = off().also { it.beam = 1; it.retryBeam = 0 }
        val retry = off().also { it.beam = 1; it.retryBeam = 600; it.retryMin = 1000 }
        val a = SwipeDecoder(lex, geo, narrow).shortlist(trace("hello"))
        val b = assertNotNull(SwipeDecoder(lex, geo, retry).shortlist(trace("hello")))
        assertTrue("hello" in b.words, "second pass: ${b.words}")
        assertTrue((a?.words?.size ?: 0) <= b.words.size)
        // with the second pass off nothing changes
        val c = SwipeDecoder(lex, geo, narrow.copy()).shortlist(trace("hello"))
        assertEquals(a?.words, c?.words)
    }

    @Test fun thePersonalStepCarriesTheUsersDifferenceOverToTheDefaults() {
        val ref = SwipeParams.mlReference()
        val d = SwipeParams()
        val p = ref.copy().also { it.muY = 0.3 }                     // this user swipes below the keys
        val s = DoubleArray(SwipeSums.SIZE)
        for (w in listOf("hello", "world", "type", "quiet", "help", "they", "then", "word", "well", "tire", "quit", "tie")) {
            val t = trace(w); val shifted = SwipeTrace(t.xs, IntArray(t.size) { t.ys[it] + 30 }, t.times)
            SwipeSums.add(s, assertNotNull(SwipeSums.of(shifted, w, geo, p)))
        }
        val plain = SwipePersonal.fit(s, ref, reference = ref).params
        val carried = SwipePersonal.fit(s, d, reference = ref).params
        assertEquals(plain.muY - ref.muY, carried.muY - d.muY, 1e-9)
        assertEquals(plain.sX / ref.sX, carried.sX / d.sX, 1e-9)
        assertEquals(plain.sAlong / ref.sAlong, carried.sAlong / d.sAlong, 1e-9)
        assertEquals(1.0, carried.trans.sum(), 1e-9)
        assertTrue(carried.muY > d.muY)
    }
}
