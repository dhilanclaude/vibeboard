// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import android.content.SharedPreferences
import dev.vibeboard.typing.VbTypingSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The swipe start allowance: a long press is final only after max(timeout, allowance); until then a swipe-like move closes the popup and swipes. */
class GestureGuardAllowanceTest {
    private val kw = 108
    // one popup row above the key at (500, 300): five keys of 108 x 130 px, the middle one right above the press (panel coordinates = main coordinates here)
    private val rects = intArrayOf(284, 100, 108, 130, 392, 100, 108, 130, 500 - 54, 100, 108, 130, 608, 100, 108, 130, 716, 100, 108, 130)
    private val counts = mutableListOf<String>()

    private fun guard(): GestureGuard {
        GestureGuard.count = { counts += it }
        return GestureGuard()
    }

    /** down at (500, 300) at t = 1000, rests until the long press fires at t = 1100 (timeout 100) with an allowance of [allow] */
    private fun pressed(allow: Int): GestureGuard {
        val g = guard()
        g.down(500, 300, 'g'.code, 1000L)
        assertTrue(g.restingAt(1100L, kw, true))
        g.longPressFired(100, allow)
        return g
    }

    @Test fun withoutAllowanceTheLongPressIsFinal() {
        val g = pressed(0)
        assertFalse(g.tentative)
        assertFalse(g.popupMoved(700, 300, 1120L, kw, false))     // sideways: still a long press, as before
        assertTrue(g.longPressed)
        assertFalse(g.mayStartSwipe())
        val g2 = pressed(100)                                       // an allowance not above the timeout is no allowance
        assertFalse(g2.tentative)
    }

    @Test fun aSidewaysMoveWithinTheAllowanceIsASwipe() {
        val g = pressed(300)
        assertTrue(g.tentative)
        assertTrue(g.longPressed)
        assertFalse(g.mayStartSwipe())
        assertFalse(g.popupMoved(505, 300, 1120L, kw, false))      // 5 px: the finger still rests
        assertTrue(g.popupMoved(560, 300, 1160L, kw, false))       // 60 px = more than 0.2 key, not toward a popup key
        assertFalse(g.longPressed)
        assertFalse(g.tentative)
        assertTrue(g.mayStartSwipe())
        assertFalse(g.mayLongPress())
        assertTrue(g.forceStart('h'.code))                          // the swipe starts on the next letter key
        assertTrue(counts.contains(GestureGuard.C_POPUP_TO_SWIPE))
    }

    @Test fun aFastMoveIsASwipeToo() {
        val g = pressed(300)
        assertFalse(g.popupMoved(501, 300, 1080L, kw, false))
        assertFalse(g.popupMoved(505, 300, 1100L, kw, false))
        assertTrue(g.popupMoved(520, 300, 1120L, kw, false))       // 19 px in 40 ms = 4.4 key widths a second, though only 0.19 key from the start
        assertTrue(g.mayStartSwipe())
    }

    @Test fun aSlideTowardAPopupKeyStaysALongPress() {
        val g = pressed(300)
        // straight up toward the middle popup key, 60 px up (a third of the way)
        val heading = g.headingToPopup(500f, 300f, 500f, 240f, rects, kw)
        assertTrue(heading)
        assertFalse(g.popupMoved(500, 240, 1150L, kw, heading))
        assertTrue(g.longPressed)
        assertFalse(g.tentative)                                    // final at once
        assertFalse(g.popupMoved(900, 300, 1200L, kw, false))      // later moves change nothing
        assertFalse(g.mayStartSwipe())
    }

    @Test fun headingToPopupKeysByDirectionAndDistance() {
        val g = guard()
        assertTrue(g.headingToPopup(500f, 300f, 530f, 260f, rects, kw))      // up and a little right: toward the keys above
        assertTrue(g.headingToPopup(500f, 300f, 500f, 200f, rects, kw))      // on the middle key
        assertTrue(g.headingToPopup(500f, 300f, 760f, 200f, rects, kw))      // on the far right key
        assertFalse(g.headingToPopup(500f, 300f, 600f, 300f, rects, kw))    // straight sideways
        assertFalse(g.headingToPopup(500f, 300f, 500f, 380f, rects, kw))    // down
        assertFalse(g.headingToPopup(500f, 300f, 560f, 330f, rects, kw))    // down and right
        assertFalse(g.headingToPopup(500f, 300f, 500f, 10f, rects, kw))     // far past the keys (more than half a key beyond)
        assertFalse(g.headingToPopup(500f, 300f, 530f, 260f, null, kw))     // no popup keys known
    }

    @Test fun theLongPressIsFinalAfterTheAllowance() {
        val g = pressed(200)
        assertFalse(g.popupMoved(502, 300, 1150L, kw, false))       // resting
        assertFalse(g.popupMoved(700, 300, 1210L, kw, false))       // 210 ms after the touch-down: too late, a long press for good
        assertFalse(g.tentative)
        assertTrue(g.longPressed)
        assertFalse(g.mayStartSwipe())
        // a move exactly at the end of the allowance is late too
        val h = pressed(200)
        assertFalse(h.popupMoved(700, 300, 1200L, kw, false))
        assertTrue(h.longPressed)
    }

    @Test fun theAllowanceCountsFromTheTouchDownEvenWithALongTimeout() {
        val g = guard()
        g.down(500, 300, 'g'.code, 1000L)
        assertTrue(g.restingAt(1300L, kw, true))
        g.longPressFired(300, 200)                                  // the timeout is the later: no allowance left
        assertFalse(g.tentative)
    }

    @Test fun anAllowanceDoesNotTouchOtherKeys() {
        val g = guard()
        g.down(500, 300, ' '.code, 1000L)                           // the space bar is not guarded
        assertTrue(g.restingAt(1100L, kw, true))
        g.longPressFired(100, 300)
        assertFalse(g.tentative)
        assertFalse(g.popupMoved(700, 300, 1120L, kw, false))
    }

    @Test fun aSingleCharacterLongPressWaitsForTheAllowance() {
        val g = guard()
        g.down(500, 300, 'n'.code, 1000L)
        assertTrue(g.restingAt(1100L, kw, true))
        assertEquals(200, g.deferLongPress(1100L, 100, 300))        // wait until 300 ms after the touch-down
        assertEquals(0, g.deferLongPress(1100L, 100, 300))          // only once
        assertTrue(g.takeDeferPending())                             // a lift now is that long press
        assertFalse(g.takeDeferPending())
        // the timer fires again at 300 ms: resting types the character; moving is a swipe
        assertTrue(g.restingAt(1300L, kw, true))
        assertEquals(1, counts.count { it == GestureGuard.C_TIMER_RESTING })   // counted once
        val h = guard()
        h.down(500, 300, 'n'.code, 1000L)
        assertTrue(h.restingAt(1100L, kw, true))
        assertEquals(200, h.deferLongPress(1100L, 100, 300))
        h.moved(520, 300, kw, true, 1200L)                          // 0.19 key: not a swipe yet, but ...
        h.moved(525, 300, kw, true, 1250L)
        assertFalse(h.restingAt(1300L, kw, true))                   // ... more than 0.2 key at the end
        assertTrue(h.mayStartSwipe())
        assertFalse(h.takeDeferPending())
    }

    @Test fun noDeferralWithoutAllowanceOrLateTimer() {
        val g = guard()
        g.down(500, 300, 'n'.code, 1000L)
        assertEquals(0, g.deferLongPress(1100L, 100, 0))
        assertEquals(0, g.deferLongPress(1100L, 300, 300))
        assertEquals(0, g.deferLongPress(1400L, 100, 300))          // the allowance is over already
    }

    @Test fun aSwipeStartedByThePopupIsLogged() {
        val loggedKinds = mutableListOf<Int>()
        val g = pressed(300)
        assertTrue(g.popupMoved(600, 300, 1150L, kw, false))
        // SwipeLog.started is the sink for how the swipe began: the new kind is distinct from the timer's
        assertEquals(3, SwipeLog.START_GUARD_POPUP)
        assertTrue(SwipeLog.START_GUARD_POPUP != SwipeLog.START_GUARD_TIMER)
        loggedKinds.clear()
    }

    private fun prefsWith(value: Any?): SharedPreferences = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, args ->
        when (m.name) {
            "getString" -> if (value is String) value else if (value == null) args!![1] else throw ClassCastException()
            else -> throw UnsupportedOperationException(m.name)
        }
    } as SharedPreferences

    @Test fun theSettingReads200ByDefaultAndEveryOldStoredValue() {
        assertEquals(200, VbTypingSettings.swipeStartMs(prefsWith(null)))   // the default since generation 1
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith("off")))
        assertEquals(150, VbTypingSettings.swipeStartMs(prefsWith("150")))
        assertEquals(200, VbTypingSettings.swipeStartMs(prefsWith("200")))
        assertEquals(300, VbTypingSettings.swipeStartMs(prefsWith("300")))
        assertEquals(250, VbTypingSettings.swipeStartMs(prefsWith("250")))   // the slider's steps are read too
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith("0")))
        assertEquals(500, VbTypingSettings.swipeStartMs(prefsWith("500")))
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith("501")))
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith("garbage")))
        assertEquals("off", VbTypingSettings.swipeStartToStored(0))
        assertEquals("150", VbTypingSettings.swipeStartToStored(150))
        for (ms in 0..500 step 50) assertEquals(ms, VbTypingSettings.swipeStartFromStored(VbTypingSettings.swipeStartToStored(ms)))
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith("-1")))
        assertEquals(0, VbTypingSettings.swipeStartMs(prefsWith(7)))
        assertEquals("vb_swipe_start_ms", VbTypingSettings.PREF_SWIPE_START_MS)
    }
}
