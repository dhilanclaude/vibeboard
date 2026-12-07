// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The forced start (a swipe the guard started at the long-press timer, on another letter key) obeys the start distance like HeliBoard's own start does:
 * a long touch that drifts or jitters onto a neighbor key is a tap, a slow swipe that has gone the whole distance still starts.
 */
class GestureGuardForcedStartTest {
    private val kw = 100   // key width in px

    private fun down(percent: Int): GestureGuard = GestureGuard().also { it.down(500, 300, 'g'.code, 0L, false, percent) }

    @Test fun aDriftingLongTouchAtOneHundredPercentDoesNotStart() {
        val g = down(100)
        g.moved(520, 300, kw, true, 100L); g.moved(545, 300, kw, true, 200L)       // 0.45 key from the touch-down, now on the next key
        assertFalse(g.restingAt(300L, kw, true))                                  // past the timer's rest limit (0.4 key): the guard marks the swipe as started
        assertTrue(g.forceStart('h'.code))                                       // ... and the old rule started it on the neighbor key
        assertFalse(g.forceStart('h'.code, kw))                                  // now the distance (a whole key) has to be reached too
    }

    @Test fun aJitterThatOnlyLooksFastAtTheTimerDoesNotStartEither() {
        val g = down(100)
        g.moved(505, 300, kw, true, 260L); g.moved(520, 300, kw, true, 300L)      // 15 px in 40 ms: 3.75 key widths a second, 0.2 key from the touch-down
        assertFalse(g.restingAt(300L, kw, true))                                  // marked moving by speed alone
        assertTrue(g.forceStart('h'.code))
        assertFalse(g.forceStart('h'.code, kw))
    }

    @Test fun aRealSlowSwipePastTheDistanceStillStarts() {
        val g = down(100)
        g.moved(520, 300, kw, true, 100L); g.moved(545, 300, kw, true, 200L)
        assertFalse(g.restingAt(300L, kw, true))
        assertFalse(g.forceStart('h'.code, kw))                                  // 0.45 key: not yet
        g.moved(590, 300, kw, true, 400L)
        assertFalse(g.forceStart('h'.code, kw))                                  // 0.9 key: not yet
        g.moved(602, 300, kw, true, 500L)
        assertTrue(g.forceStart('h'.code, kw))                                   // a key and more, on another letter: starts
        assertFalse(g.forceStart('g'.code, kw))                                  // still on the key of the touch-down: no
    }

    @Test fun theDistanceOfTheSettingIsTheTestAtEveryValue() {
        for (percent in intArrayOf(50, 75, 150)) {
            val lim = percent  // px at a key width of 100
            val g = down(percent)
            g.moved(500 + lim - 1, 300, kw, true, 100L)                          // one pixel short of the distance, past the timer's rest limit
            assertFalse("percent $percent", g.restingAt(300L, kw, true))        // the timer marks the swipe as started
            assertFalse("percent $percent", g.forceStart('h'.code, kw))
            g.moved(500 + lim, 300, kw, true, 400L)
            assertTrue("percent $percent", g.forceStart('h'.code, kw))
        }
    }

    @Test fun anUnknownKeyWidthAppliesNoDistanceTest() {
        val g = down(100)
        g.moved(545, 300, kw, true, 200L)
        g.restingAt(300L, kw, true)
        assertTrue(g.forceStart('h'.code, 0))
    }
}
