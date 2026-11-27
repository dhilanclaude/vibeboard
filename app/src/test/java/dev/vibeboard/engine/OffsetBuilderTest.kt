// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OffsetBuilderTest {
    private val f = 'f'.code
    private fun near(a: Float, b: Double, tol: Double = 0.01) = assertTrue(abs(a - b) < tol, "$a vs $b")

    @Test fun aKeyIsShrunkTowardItsGroupAndTheGroupTowardZero() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, f, 10f, -20f, 8)
        val t = OffsetBuilder.build(stats, g)
        // the group (row a s d f g.., left half) has the 8 taps of f only: group mean (10, -20) shrunk by 8/(8+20)
        val groupX = 10.0 * 8 / 28; val groupY = -20.0 * 8 / 28
        // f: weight 8/(8+8) = 0.5 on its own mean
        near(t[f]!!.x, 0.5 * 10 + 0.5 * groupX); near(t[f]!!.y, 0.5 * -20 + 0.5 * groupY)
        assertEquals(8, t[f]!!.n)
        // a key of the group without data takes the group's value
        near(t['s'.code]!!.x, groupX); near(t['s'.code]!!.y, groupY); assertEquals(0, t['s'.code]!!.n)
        // other rows and the other half have no data: zero
        assertEquals(0f, t['q'.code]!!.x); assertEquals(0f, t['l'.code]!!.y)
    }

    @Test fun manyTapsHardlyShrinkAndLongOffsetsAreClampedToHalfAKey() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, f, 0f, -30f, 400)
        val t = OffsetBuilder.build(stats, g)
        assertTrue(t[f]!!.y < -28f && t[f]!!.y > -30f, "${t[f]!!.y}")
        val big = StatsStore(); feed(big, g, f, 100f, -90f, 1000)       // 134 px away from the center: more than half a key
        val c = OffsetBuilder.build(big, g)[f]!!
        near(hypot(c.x, c.y), 54.0, 0.01)                               // half of the smaller side (108 px)
        assertTrue(c.x > 0 && c.y < 0)                                  // the direction is kept
    }

    @Test fun noDataMeansNoOffsetAndEveryKeyIsInTheTable() {
        val g = testGeometry()
        val t = OffsetBuilder.build(StatsStore(), g)
        assertEquals(g.keyCodes().size, t.offsets.size)
        assertTrue(t.offsets.all { it.x == 0f && it.y == 0f && it.n == 0 })
        assertTrue(t[Keys.SPACE] != null && t['5'.code] != null)       // space and digits take part
    }

    @Test fun digitsLearnLikeLettersAndFunctionKeysKeepAZeroOffsetWithTheirTapCount() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, Keys.SPACE, 0f, 12f, 40); feed(stats, g, '5'.code, 6f, 0f, 24); feed(stats, g, Keys.SHIFT, 9f, 9f, 30)
        val t = OffsetBuilder.build(stats, g)
        assertTrue(t['5'.code]!!.x > 3f && t['5'.code]!!.x < 6f)                  // digits take part like letters
        assertEquals(0f, t[Keys.SPACE]!!.x); assertEquals(0f, t[Keys.SPACE]!!.y); assertEquals(40, t[Keys.SPACE]!!.n)    // space, shift, ... never move
        assertEquals(0f, t[Keys.SHIFT]!!.y); assertEquals(30, t[Keys.SHIFT]!!.n)
        // and their taps do not shape the group of the letters in the same row (shift is in the row of z x c v b n m)
        val withShift = OffsetBuilder.build(stats.also { feed(it, g, 'z'.code, 0f, 0f, 8) }, g)
        assertTrue(kotlin.math.abs(withShift['x'.code]!!.y) < 1e-4, "x has the group of its row, which only z (no offset) is in: ${withShift['x'.code]!!.y}")
    }

    @Test fun profilesWithTheSameKeyCentresArePooledKeyByKey() {
        val now = testGeometry("sigNow")
        val periodMoved = testGeometry("sigOld", shiftKey = '.'.code to 30f)             // an older layout: same letters, the period key elsewhere
        val allMoved = testGeometry("sigFar", shiftKey = f to 5f)                       // f center 5 px off: another geometry for f
        val stats = StatsStore()
        feed(stats, now, f, 4f, 0f, 100)
        feed(stats, periodMoved, f, 4f, 0f, 100); feed(stats, periodMoved, '.'.code, 50f, 0f, 100)
        feed(stats, allMoved, f, 4f, 0f, 100)
        val t = OffsetBuilder.build(stats, now)
        assertEquals(200, t[f]!!.n)                                                       // sigNow + sigOld; sigFar's f is not the same key
        assertEquals(0, t['.'.code]!!.n)                                                  // the old period key was somewhere else
        assertEquals(listOf(0, 1), t.profilesUsed)
    }

    @Test fun aKeyWithinAPixelOrTwoIsTheSameKey() {
        val now = testGeometry("sigNow")
        val near = testGeometry("sigNear", shiftKey = f to 2f)
        val stats = StatsStore()
        feed(stats, near, f, 4f, 0f, 50)
        assertEquals(50, OffsetBuilder.build(stats, now)[f]!!.n)
    }

    @Test fun dataFromBeforeTheSignatureCountsForLettersIfTheScalarGeometryIsTheSame() {
        val now = testGeometry("sigNow")
        val old = testGeometry("")                                                        // no signature, no key table
        val wider = testGeometry("", width = 1100)
        val renamed = testGeometry("", layout = "swiftkey")
        val stats = StatsStore()
        feed(stats, old, f, 4f, 0f, 30); feed(stats, old, '.'.code, 9f, 0f, 30); feed(stats, old, Keys.SPACE, 9f, 0f, 30); feed(stats, old, '5'.code, 3f, 0f, 10)
        feed(stats, wider, f, 4f, 0f, 30); feed(stats, renamed, f, 4f, 0f, 30)
        val t = OffsetBuilder.build(stats, now)
        assertEquals(30, t[f]!!.n)                                                        // only the profile with the same layout, size, pitch and row height
        assertEquals(0, t['.'.code]!!.n); assertEquals(0, t[Keys.SPACE]!!.n)              // layout-dependent keys are not taken from data without a key table
        assertEquals(10, t['5'.code]!!.n)                                                 // digits are
    }

    @Test fun thePooledMeanOfSeveralProfilesIsTheTapWeightedMean() {
        val now = testGeometry("sigNow"); val other = testGeometry("sigOther")
        val stats = StatsStore()
        feed(stats, now, f, 10f, 0f, 300); feed(stats, other, f, 20f, 0f, 100)           // identical key tables: pooled
        val o = assertNotNull(OffsetBuilder.build(stats, now)[f])
        assertEquals(400, o.n)
        assertTrue(o.x > 12.4f && o.x < 12.5f, "${o.x}")                                  // (300*10 + 100*20)/400 = 12.5, a little shrunk
    }

    @Test fun olderWeeksCountLessSoTheCenterFollowsADrift() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, f, 0f, 0f, 400, week = 202647); feed(stats, g, f, 0f, 12f, 400, week = 202648)   // the newer week lands 12 px lower
        val t = OffsetBuilder.build(stats, g)
        // weights 0.5 (older) and 1 (newer): (0.5 x 0 + 1 x 12) / 1.5 = 8 px, a little shrunk; equal weights would give 6
        assertTrue(t[f]!!.y > 7.5f && t[f]!!.y < 8f, "${t[f]!!.y}")
        assertEquals(800, t[f]!!.n)                                                        // the count is the plain number of taps
        val flat = OffsetBuilder.build(stats, g, OffsetBuilder.Params(halfLifeWeeks = Double.POSITIVE_INFINITY))
        assertTrue(flat[f]!!.y > 5.5f && flat[f]!!.y < 6f, "${flat[f]!!.y}")
        // one week only: the same table as without the decay
        val one = StatsStore(); feed(one, g, f, 3f, -9f, 50)
        assertEquals(OffsetBuilder.build(one, g)[f]!!.y, OffsetBuilder.build(one, g, OffsetBuilder.Params(halfLifeWeeks = Double.POSITIVE_INFINITY))[f]!!.y)
    }
}
