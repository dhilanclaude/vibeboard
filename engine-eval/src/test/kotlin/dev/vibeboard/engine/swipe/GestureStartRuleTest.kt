// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GestureStartRuleTest {
    private val rule = GestureStartRule(108)

    /** a straight move of [keys] key widths to the right at [keysPerSec], a point every 8 ms, after [restMs] at the touch-down point */
    private fun move(keys: Double, keysPerSec: Double, restMs: Int = 0): Triple<IntArray, IntArray, IntArray> {
        val xs = ArrayList<Int>(); val ts = ArrayList<Int>()
        var t = 0
        while (t < restMs) { xs += 500; ts += t; t += 8 }
        val dur = (keys / keysPerSec * 1000).toInt(); var s = 0
        while (s <= dur) { xs += 500 + Math.round(108 * keys * s / maxOf(1, dur)).toInt(); ts += t + s; s += 8 }
        xs += xs.last(); ts += ts.last() + 8                                   // the up point
        return Triple(xs.toIntArray(), IntArray(xs.size) { 300 }, ts.toIntArray())
    }

    @Test fun aStillTapNeverStarts() {
        val (x, y, t) = move(0.0, 1.0, restMs = 120)
        assertEquals(-1, rule.startIndex(x, y, t, 10_000))
    }

    @Test fun aSmallSlideStaysATap() {
        val (x, y, t) = move(0.25, 4.0)
        assertEquals(-1, rule.startIndex(x, y, t, 10_000))
    }

    @Test fun aKeyWideSlideStartsUnlessRightAfterATap() {
        val (x, y, t) = move(1.0, 6.0)
        assertTrue(rule.startIndex(x, y, t, 10_000) > 0)
        assertEquals(-1, rule.startIndex(x, y, t, 100))                        // within the fast-typing cooldown the threshold starts at 6 keys
        val (x2, y2, t2) = move(8.0, 12.0)
        assertTrue(rule.startIndex(x2, y2, t2, 100) > 0)                       // a real swipe starts anyway
    }
}
