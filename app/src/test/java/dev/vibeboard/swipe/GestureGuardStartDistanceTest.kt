// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import android.content.SharedPreferences
import dev.vibeboard.typing.VbTypingSettings
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The setting vb_swipe_start_distance (percent of a key width): its default is what the guard always did, and a smaller or larger value moves the boundary. */
class GestureGuardStartDistanceTest {
    private val kw = 100   // key width in px

    private fun guard(percent: Int?): GestureGuard = GestureGuard().also {
        if (percent == null) it.down(500, 300, 'g'.code) else it.down(500, 300, 'g'.code, 0L, false, percent)
    }

    /** the smallest move to the right (px from the touch-down) that starts the swipe before the timer */
    private fun boundary(percent: Int?): Int {
        for (d in 1..300) if (guard(percent).moved(500 + d, 300, kw, true)) return d
        return -1
    }

    @Test fun theGuardsReferenceIsHalfAKeyAndTheSettingsDefaultIsThreeQuarters() {
        assertEquals(100, VbTypingSettings.DEFAULT_SWIPE_START_DISTANCE); assertEquals(75, VbTypingSettings.OLD2_SWIPE_START_DISTANCE); assertEquals(50, VbTypingSettings.OLD_SWIPE_START_DISTANCE)
        assertEquals(50, GestureGuard.DEFAULT_START_PERCENT)
        assertEquals(50, (GestureGuard.START_KEY_WIDTHS * 100).toInt())
        assertEquals(50, boundary(null))
        assertEquals(100, boundary(VbTypingSettings.DEFAULT_SWIPE_START_DISTANCE))
        // at the timer: the rest limit is the old fifth of a key, and HeliBoard's own start is not held back
        assertEquals(GestureGuard.SLOP_KEY_WIDTHS, guard(null).slopKeyWidths(), 1e-9)
        assertTrue(guard(null).distanceMet(kw))
    }

    @Test fun aSmallerValueStartsTheSwipeSoonerAndALargerOneLater() {
        assertEquals(25, boundary(25))
        assertEquals(30, boundary(30))
        assertEquals(100, boundary(100))
        assertEquals(150, boundary(150))
        assertTrue(boundary(25) < boundary(50) && boundary(50) < boundary(100) && boundary(100) < boundary(150))
    }

    @Test fun theTimersRestLimitFollowsALargerValueAndNeverExceedsASmallerOne() {
        // a finger 30 px (0.3 key) from the touch-down at the long-press timer: moving at the default (limit 0.2), resting with a start distance of 100 percent (limit 0.4)
        fun resting(percent: Int): Boolean { val g = guard(percent); g.moved(530, 300, kw, true, 10L); return g.restingAt(400L, kw, true) }
        assertFalse(resting(50))
        assertTrue(resting(100))
        // 15 px (0.15 key) is resting at the default; with 20 percent it is still below the start distance, so the limit stays at 0.2
        val g = guard(20); assertEquals(0.2, g.slopKeyWidths(), 1e-9)
        assertEquals(0.1, guard(10).slopKeyWidths(), 1e-9)
    }

    @Test fun aLargerValueHoldsBackHeliBoardsFastMoveStartUntilTheDistanceIsReached() {
        val g = guard(100)
        g.moved(570, 300, kw, true)
        assertFalse(g.distanceMet(kw))
        g.moved(601, 300, kw, true)
        assertTrue(g.distanceMet(kw))
        // keys that are not guarded (space bar and the like) are not held back
        val s = GestureGuard(); s.down(500, 300, ' '.code, 0L, false, 150)
        assertTrue(s.distanceMet(kw))
    }

    private fun prefsWith(value: Any?): SharedPreferences = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, args ->
        when (m.name) {
            "getInt" -> if (value is Int) value else if (value == null) args!![1] else throw ClassCastException()
            else -> throw UnsupportedOperationException(m.name)
        }
    } as SharedPreferences

    @Test fun theSettingReadsOneHundredByDefaultAndStaysInItsRange() {
        assertEquals("vb_swipe_start_distance", VbTypingSettings.PREF_SWIPE_START_DISTANCE)
        assertEquals(100, VbTypingSettings.swipeStartDistancePercent(prefsWith(null)))
        assertEquals(35, VbTypingSettings.swipeStartDistancePercent(prefsWith(35)))
        assertEquals(20, VbTypingSettings.swipeStartDistancePercent(prefsWith(1)))
        assertEquals(150, VbTypingSettings.swipeStartDistancePercent(prefsWith(900)))
        assertEquals(100, VbTypingSettings.swipeStartDistancePercent(prefsWith("x")))
    }
}
