// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The posture detector (docs/engine-decoder.md, "Posture") on synthetic tap sequences: a typist whose two-thumb pairs across the halves are
 * fast whatever the distance and whose one-thumb pairs follow a movement law, with touch-ellipse angles that differ by thumb. Generic numbers only.
 */
class PostureTest {
    /** one synthetic tap: half, angle, word start, gap, cross, distance, rollover */
    private class F(val half: Int, val theta: Double, val ws: Boolean, val gap: Long, val cross: Boolean, val dist: Double, val roll: Boolean)

    private val xs = doubleArrayOf(0.5, 1.5, 2.5, 3.5, 4.5, 5.5, 6.5, 7.5, 8.5, 9.5)

    /** [n] taps in [posture]; key columns drawn uniformly; words of 5 letters */
    private fun seq(rnd: Random, posture: Posture, n: Int, startX: Double = 5.0): List<F> {
        val out = ArrayList<F>(); var px = startX; var pthumb = -1
        for (i in 0 until n) {
            val x = xs[rnd.nextInt(xs.size)] + rnd.nextGaussian() * 0.2
            val half = if (x < 5.0) 0 else 1
            val thumb = when (posture) { Posture.TWO -> half; Posture.RIGHT -> 1; Posture.LEFT -> 0 }
            val d = Math.abs(x - px) + 0.3
            val gap = if (posture == Posture.TWO && thumb != pthumb) exp(ln(100.0) + 0.45 * rnd.nextGaussian())
                else exp(ln(130.0) + 0.25 * ln(1 + d) / ln(2.0) + 0.3 * rnd.nextGaussian())
            // the right thumb's ellipse leans one way, the left thumb's the other (generic, mirrored)
            val theta = (if (thumb == 1) 1.0 else -1.0) * (0.9 + 0.25 * rnd.nextGaussian())
            val roll = posture == Posture.TWO && thumb != pthumb && gap < 90 && rnd.nextDouble() < 0.1
            out.add(F(half, theta.coerceIn(-PI / 2 + 1e-6, PI / 2 - 1e-6), i % 5 == 0, gap.toLong().coerceAtLeast(15), i > 0 && (half != (if (px < 5.0) 0 else 1)), d, roll))
            px = x; pthumb = thumb
        }
        return out
    }

    private fun run(det: PostureDetector, s: List<F>): List<DoubleArray> = s.map { det.tap(it.half, it.theta, true, it.ws, it.gap, it.cross, it.dist, it.roll) }

    /** a detector that has learned the angles of each half from two-thumb typing (as the phone does in its first days) */
    private fun trained(rnd: Random): PostureDetector {
        val d = PostureDetector()
        run(d, seq(rnd, Posture.TWO, 3000))
        return d
    }

    @Test fun twoThumbsStayTwo() {
        val rnd = Random(1)
        val d = trained(rnd)
        val p = run(d, seq(rnd, Posture.TWO, 3000))
        val wrong = p.count { PostureDetector.deciding(it) != Posture.TWO }
        assertTrue(wrong <= 15, "two-thumb taps decided as one thumb: $wrong of 3000")
    }

    @Test fun oneThumbFoundWithinAFewWordsAndTheThumbIsRight() {
        for ((post, seed) in listOf(Posture.RIGHT to 2L, Posture.LEFT to 3L)) {
            val rnd = Random(seed)
            val d = trained(rnd)
            val p = run(d, seq(rnd, post, 200))
            val first = p.indexOfFirst { PostureDetector.deciding(it) == post }
            assertTrue(first in 0..25, "$post found after ${first} taps")
            val later = p.drop(40).count { PostureDetector.deciding(it) == post }
            assertTrue(later >= 150, "$post held on $later of 160 later taps")
        }
    }

    @Test fun withoutLearnedAnglesOneThumbIsSeenButNotWhichThumb() {
        val rnd = Random(4)
        val d = PostureDetector(learn = false)
        val p = run(d, seq(rnd, Posture.RIGHT, 200))
        val oneThumb = p.drop(40).count { it[0] < 0.5 }
        assertTrue(oneThumb >= 140, "one thumb on $oneThumb of 160")
        // no angle evidence before learning: right and left stay at the base ratio
        assertTrue(p.drop(40).all { Math.abs(it[1] - it[2]) < 1e-9 })
    }

    @Test fun rolloverIsTwoThumbs() {
        val d = PostureDetector(learn = false)
        repeat(30) { d.tap(it % 2, 0.0, false, false, 250, true, 6.0, false) }   // slow wide cross pairs: one thumb
        assertTrue(d.posterior()[0] < 0.2)
        repeat(3) { d.tap(it % 2, 0.0, false, true, 60, true, 6.0, true) }
        assertTrue(d.posterior()[0] > 0.8, "after rollovers: ${d.posterior().toList()}")
    }

    @Test fun learnedSumsRoundTripAndParametersComeFromThem() {
        val rnd = Random(5)
        val d = trained(rnd)
        val v = d.learned.v.clone()
        val again = PostureDetector(PostureLearned(v))
        assertEquals(d.params.a1, again.params.a1, 1e-12)
        assertEquals(d.params.a2, again.params.a2, 1e-12)
        assertTrue(again.params.base[0] > 0.9, "base ${again.params.base.toList()}")
        assertTrue(Math.abs(again.params.a2 - ln(100.0)) < 0.15, "two-thumb cross law learned: ${exp(again.params.a2)} ms")
    }

    @Test fun centresStartAtThePooledOnesAndMoveOnlyWithData() {
        val pooled = doubleArrayOf(1.0, 2.0, -3.0, 0.5, 0.0, 0.0)
        val group = intArrayOf(0, 0, 1)
        val lim = doubleArrayOf(50.0, 50.0, 50.0)
        val none = PostureCentres.derive(pooled, group, DoubleArray(3), DoubleArray(3), DoubleArray(3), lim)
        for (i in pooled.indices) assertEquals(pooled[i], none[i], 1e-12)
        // 200 taps of key 0 landing 10 px right of the pooled center: key 0 moves most of the way, key 1 (same group, no taps) the group's shrunk difference, key 2 not at all
        val n = doubleArrayOf(200.0, 0.0, 0.0); val sx = doubleArrayOf(200.0 * 11.0, 0.0, 0.0); val sy = doubleArrayOf(200.0 * 2.0, 0.0, 0.0)
        val out = PostureCentres.derive(pooled, group, n, sx, sy, lim)
        assertTrue(out[0] > 10.0 && out[0] < 11.0, "key 0 x ${out[0]}")
        assertEquals(2.0, out[1], 1e-9)
        assertEquals(-3.0 + 2000.0 / 220.0, out[2], 1e-9)   // a key of the group without taps takes the group's (shrunk) difference
        assertEquals(0.0, out[4], 1e-12)
        // the limit holds
        val capped = PostureCentres.derive(pooled, group, n, sx, sy, doubleArrayOf(5.0, 5.0, 5.0))
        assertTrue(Math.hypot(capped[0], capped[1]) <= 5.0 + 1e-9)
    }

    @Test fun decidingIsTwoThumbsUnlessSure() {
        assertEquals(Posture.TWO, PostureDetector.deciding(doubleArrayOf(0.5, 0.45, 0.05)))
        assertEquals(Posture.TWO, PostureDetector.deciding(doubleArrayOf(0.3, 0.55, 0.15)))
        assertEquals(Posture.RIGHT, PostureDetector.deciding(doubleArrayOf(0.3, 0.65, 0.05)))
        assertEquals(Posture.LEFT, PostureDetector.deciding(doubleArrayOf(0.1, 0.2, 0.7)))
    }

    @Test fun oneThumbWithTheSideUnknownIsItsOwnState() {
        // one thumb likely, neither side at the threshold: the mixture state; a side past the threshold or two thumbs: not
        assertTrue(PostureDetector.oneSideUnknown(doubleArrayOf(0.2, 0.4, 0.4)))
        assertTrue(PostureDetector.oneSideUnknown(doubleArrayOf(0.2, 0.5, 0.3)))
        assertTrue(!PostureDetector.oneSideUnknown(doubleArrayOf(0.2, 0.7, 0.1)), "a side past DECIDE_MIN decides as that thumb")
        assertTrue(!PostureDetector.oneSideUnknown(doubleArrayOf(0.5, 0.25, 0.25)), "one thumb not likely enough")
        assertTrue(!PostureDetector.oneSideUnknown(doubleArrayOf(0.4, 0.3, 0.3)))
        assertEquals(0.5, PostureDetector.rightShare(doubleArrayOf(1.0, 0.0, 0.0)), 1e-12)
        assertEquals(0.75, PostureDetector.rightShare(doubleArrayOf(0.2, 0.6, 0.2)), 1e-12)
    }

    @Test fun sideUnknownMixtureIsBetweenTheOneThumbCentresAndShrunkTowardTwoThumbs() {
        assertEquals(10.0, PostureCentres.mixUnknown(10.0, 30.0, -10.0, 0.5, 0.0), 1e-12)        // no shrink room: two thumbs
        assertEquals(30.0, PostureCentres.mixUnknown(10.0, 30.0, -10.0, 1.0, 1.0), 1e-12)        // full weight on the right thumb
        assertEquals(-10.0, PostureCentres.mixUnknown(10.0, 30.0, -10.0, 0.0, 1.0), 1e-12)
        assertEquals(15.0, PostureCentres.mixUnknown(10.0, 30.0, 0.0, 0.5, 1.0), 1e-12)         // equal weights: their mean
        assertEquals(10.0 + PostureDetector.UNKNOWN_SHRINK * (20.0 - 10.0), PostureCentres.mixUnknown(10.0, 30.0, -10.0, 0.75, PostureDetector.UNKNOWN_SHRINK), 1e-12)
        // identical one-thumb centers (no side evidence in the data): the same as that posture, whatever the weights
        assertEquals(10.0 + 0.75 * 15.0, PostureCentres.mixUnknown(10.0, 25.0, 25.0, 0.3, 0.75), 1e-12)
    }

    @Test fun withoutLearnedAnglesOneThumbIsDecidedWithTheMixtureAndTwoThumbsAreLeftAlone() {
        val rnd = Random(11)
        val d = PostureDetector(learn = false)
        val one = run(d, seq(rnd, Posture.RIGHT, 300)).drop(40)
        val unknown = one.count { PostureDetector.oneSideUnknown(it) }
        assertTrue(unknown >= one.size * 9 / 10, "side unknown on $unknown of ${one.size}")
        assertTrue(one.none { PostureDetector.deciding(it) != Posture.TWO }, "no side can be named without angle evidence")
        val t = trained(Random(12))
        val two = run(t, seq(Random(13), Posture.TWO, 3000))
        val wrong = two.count { PostureDetector.oneSideUnknown(it) || PostureDetector.deciding(it) != Posture.TWO }
        assertTrue(wrong <= 15, "two-thumb taps decided as one thumb: $wrong of 3000")
    }

    /** a side model whose right thumb leans one way and whose left thumb the other (as [seq] draws them) */
    private fun sideModel(rnd: Random): SideModel {
        val n = 60
        val thumb = IntArray(2 * n) { if (it < n) 0 else 1 }; val half = IntArray(2 * n) { rnd.nextInt(2) }
        val th = DoubleArray(2 * n) { ((if (thumb[it] == 0) 1.0 else -1.0) * (0.9 + 0.25 * rnd.nextGaussian())).coerceIn(-1.5, 1.5) }
        return SideModel.build(thumb, half, th, DoubleArray(2 * n), DoubleArray(2 * n))!!
    }

    @Test fun withACalibratedSideModelEachThumbIsNamedAndTwoThumbsStayTwo() {
        for ((post, seed) in listOf(Posture.RIGHT to 21L, Posture.LEFT to 22L)) {
            val rnd = Random(seed)
            val d = trained(rnd); d.side = sideModel(rnd)
            val p = run(d, seq(rnd, post, 200)).drop(40)
            val named = p.count { PostureDetector.deciding(it) == post }
            val wrong = p.count { PostureDetector.deciding(it) != post && PostureDetector.deciding(it) != Posture.TWO }
            assertTrue(named >= 140, "$post named on $named of 160")
            assertTrue(wrong <= 5, "the other thumb named on $wrong of 160")
        }
        val rnd = Random(23)
        val d = trained(rnd); d.side = sideModel(rnd)
        val two = run(d, seq(rnd, Posture.TWO, 3000))
        assertTrue(two.count { PostureDetector.oneSideUnknown(it) || PostureDetector.deciding(it) != Posture.TWO } <= 15)
    }

    @Test fun sideEvidenceOnlySplitsTheOneThumbProbability() {
        val rnd = Random(24)
        val s = seq(rnd, Posture.LEFT, 120)
        val a = PostureDetector(learn = false); a.side = sideModel(rnd)
        val b = PostureDetector(learn = false)                               // no side evidence at all (nothing learned)
        for (f in s) {
            val pa = a.tap(f.half, f.theta, true, f.ws, f.gap, f.cross, f.dist, f.roll); val pb = b.tap(f.half, f.theta, true, f.ws, f.gap, f.cross, f.dist, f.roll)
            assertEquals(pb[0], pa[0], 1e-9, "P(two thumbs) is timing alone")
        }
        assertTrue(a.posterior()[2] > 0.6 && b.posterior()[2] == b.posterior()[1], "the side model names the left thumb, the detector without it cannot")
    }

    @Test fun withoutCalibrationOnlyTheRightHalfSaysWhichThumb() {
        // a right thumb whose angles on the left half (far) are spread over the whole half turn must never be taken for the left thumb
        val rnd = Random(25)
        val d = trained(rnd)
        val s = seq(rnd, Posture.RIGHT, 300).map { if (it.half == 0) F(0, (rnd.nextDouble() - 0.5) * PI * 0.98, it.ws, it.gap, it.cross, it.dist, it.roll) else it }
        val p = run(d, s).drop(40)
        assertTrue(p.count { PostureDetector.deciding(it) == Posture.LEFT } == 0, "the right thumb called left")
        // while a left thumb reaching to the right half (angles unlike the right half's) is found
        val q = run(trained(Random(26)), seq(Random(27), Posture.LEFT, 300)).drop(40)
        assertTrue(q.count { PostureDetector.deciding(it) == Posture.LEFT } >= 140, "left thumb found on ${q.count { PostureDetector.deciding(it) == Posture.LEFT }} of 260")
    }

    @Test fun cheap() {
        val rnd = Random(6); val s = seq(rnd, Posture.TWO, 20000); val d = PostureDetector()
        run(d, s.take(2000))
        val scale = dev.vibeboard.testing.LoadScale.span()
        val t0 = System.nanoTime(); run(d, s); val ns = (System.nanoTime() - t0) / s.size
        assertTrue(ns < scale.bound(20_000L), "$ns ns per tap")
    }
}
