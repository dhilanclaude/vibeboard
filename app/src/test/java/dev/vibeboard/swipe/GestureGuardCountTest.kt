// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The counters of [GestureGuard]: what the long-press timer found, and what followed a long press on a letter (a slide down = a swipe it took). */
class GestureGuardCountTest {
    private val counts = ArrayList<String>()
    private val w = 100

    @BeforeTest fun hook() { GestureGuard.count = { counts.add(it) } }
    @AfterTest fun unhook() { GestureGuard.count = { try { dev.vibeboard.collect.VbCollect.countOnly(it) } catch (_: Throwable) {} } }

    @Test fun aRestingFingerThenASlideDownIsCountedAsALongPressThatSlid() {
        val g = GestureGuard()
        g.down(500, 300, 'e'.code, 0L)
        g.moved(502, 301, w, true, 50L)
        assertEquals(true, g.restingAt(100L, w, true))
        g.longPressFired()
        g.movedOnPopup(520, 360, 150L); g.movedOnPopup(560, 420, 200L); g.movedOnPopup(640, 520, 260L)
        g.lifted(w)
        assertEquals(listOf(GestureGuard.C_TIMER_RESTING, GestureGuard.C_LP, GestureGuard.C_LP_SLID1, GestureGuard.C_LP_SLID2, GestureGuard.C_LP_DOWN1), counts)
    }

    @Test fun aLongPressThatChoosesAboveIsOnlyALongPress() {
        val g = GestureGuard()
        g.down(500, 300, 'e'.code, 0L)
        assertEquals(true, g.restingAt(100L, w, true))
        g.longPressFired()
        g.movedOnPopup(540, 230, 200L)          // up and a little sideways, into the popup
        g.lifted(w)
        assertEquals(listOf(GestureGuard.C_TIMER_RESTING, GestureGuard.C_LP), counts)
    }

    @Test fun aMovingFingerAtTheTimerIsASwipeAndNoLongPress() {
        val g = GestureGuard()
        g.down(500, 300, 'e'.code, 0L)
        g.moved(530, 300, w, true, 60L)
        assertEquals(false, g.restingAt(100L, w, true))
        g.lifted(w)
        assertEquals(listOf(GestureGuard.C_TIMER_MOVING), counts)
    }

    @Test fun keysThatAreNotGuardedCountNothing() {
        val g = GestureGuard()
        g.down(500, 600, ' '.code, 0L)
        g.restingAt(100L, w, true); g.longPressFired(); g.lifted(w)
        assertEquals(emptyList(), counts)
    }
}
