// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The tap test of the Forgiving space bar (pure): a tap is short, small, not cancelled, without motion upward and with one finger; a gesture is none of that. */
class SpaceTapTest {
    private val kh = 138   // key height in px (the emulator's: 17 px padding and 138 px rows)

    private fun track(travelKh: Double = SpaceTap.STRIP_TRAVEL_KH) = SpaceTap.Track(500, 2300, 1000L, kh, travelKh)

    @Test fun aPlainTapPasses() {
        val t = track()
        assertTrue(t.lift(500, 2300, 1073L), "an ordinary tap lasts well under 100 ms")
        assertTrue(t.alive)
    }

    @Test fun theSlowestOrdinaryTapsPass() {
        assertTrue(track().lift(503, 2304, 1108L), "a slow tap")
        assertTrue(track().lift(500, 2300, 1300L), "a hesitant tap")
        assertTrue(track().lift(500, 2300, 1400L), "the limit itself")
    }

    @Test fun aLongRestFails() {
        val t = track()
        assertFalse(t.lift(500, 2300, 1401L))
        assertEquals(SpaceTap.SLOW, t.why)
    }

    @Test fun aWobbleOfAFewMillimetersPasses() {
        val t = track()
        assertTrue(t.move(512, 2306, 1020L)); assertTrue(t.move(520, 2312, 1040L)); assertTrue(t.lift(522, 2314, 1070L))
        // about a quarter of a key width (26 px) in any direction: an ordinary slide of a space tap
        assertTrue(track().lift(526, 2300, 1070L)); assertTrue(track().lift(474, 2300, 1070L)); assertTrue(track().lift(500, 2326, 1070L))
    }

    @Test fun aSwipeUpToHomeFailsAtItsFirstMoves() {
        // gesture navigation: a swipe up from the bottom edge, 150 ms, 700 px: about 40 px per 8 ms event
        val t = SpaceTap.Track(500, 2395, 5000L, kh, SpaceTap.STRIP_TRAVEL_KH)
        assertTrue(t.alive)
        assertFalse(t.move(500, 2355, 5008L), "one event up by 40 px: already more than 0.2 key heights")
        assertEquals(SpaceTap.UPWARD, t.why)
        assertFalse(t.lift(500, 1700, 5150L)); assertFalse(t.alive)
    }

    @Test fun aSlowSwipeUpFailsToo() {
        val t = SpaceTap.Track(500, 2395, 5000L, kh, SpaceTap.STRIP_TRAVEL_KH)
        var y = 2395; var ms = 5000L; var ok = true
        while (ok && y > 1900) { y -= 6; ms += 16; ok = t.move(500, y, ms) }   // 6 px per 16 ms: a slow drag
        assertFalse(ok); assertTrue(2395 - y <= (SpaceTap.UP_KH * kh).toInt() + 6, "it failed within 0.2 key heights of travel: $y")
    }

    @Test fun aBackSwipeFromTheSideFailsByItsDistance() {
        val t = SpaceTap.Track(3, 2300, 5000L, kh, SpaceTap.STRIP_TRAVEL_KH)
        assertTrue(t.move(40, 2300, 5008L), "37 px in the first event is still inside half a key height")
        assertFalse(t.move(120, 2300, 5016L)); assertEquals(SpaceTap.TRAVEL, t.why)
    }

    @Test fun aDragDownTheNavigationBarFailsByItsDistance() {
        val t = SpaceTap.Track(500, 2300, 5000L, kh, SpaceTap.STRIP_TRAVEL_KH)
        assertFalse(t.move(500, 2300 + (0.6 * kh).toInt(), 5030L)); assertEquals(SpaceTap.TRAVEL, t.why)
    }

    @Test fun aCancelAndASecondFingerFail() {
        val a = track(); a.cancel(); assertFalse(a.lift(500, 2300, 1050L)); assertEquals(SpaceTap.CANCELLED, a.why)
        val b = track(); b.secondFinger(); assertFalse(b.lift(500, 2300, 1050L)); assertEquals(SpaceTap.SECOND_FINGER, b.why)
    }

    @Test fun theFirstReasonStays() {
        val t = track(); t.cancel(); t.secondFinger(); t.move(0, 0, 9999L)
        assertEquals(SpaceTap.CANCELLED, t.why)
    }

    @Test fun aRollOffTheBottomMayTravelFarButNotUpOrSlowly() {
        val t = SpaceTap.Track(500, 2200, 1000L, kh, SpaceTap.ROLL_TRAVEL_KH)
        assertTrue(t.move(500, 2290, 1030L)); assertTrue(t.lift(500, 2380, 1080L))
        assertTrue(SpaceTap.rollTap(80, 0, kh)); assertTrue(SpaceTap.rollTap(400, 10, kh))
        assertFalse(SpaceTap.rollTap(401, 0, kh), "too slow"); assertFalse(SpaceTap.rollTap(80, 40, kh), "went up 40 px = 0.29 key heights")
        assertFalse(SpaceTap.rollTap(80, 0, 0), "no key height known")
    }

    @Test fun underTheSpaceBarMeansItsSpanWithASmallMargin() {
        val left = 300; val right = 700; val m = Math.round(SpaceTap.SIDE_MARGIN_KH * kh).toInt()
        assertTrue(SpaceTap.underSpace(500, left, right, kh))
        assertTrue(SpaceTap.underSpace(left - m, left, right, kh)); assertFalse(SpaceTap.underSpace(left - m - 1, left, right, kh))
        assertTrue(SpaceTap.underSpace(right + m - 1, left, right, kh)); assertFalse(SpaceTap.underSpace(right + m, left, right, kh))
        assertEquals(left + 1, SpaceTap.intoSpace(left - m, left, right)); assertEquals(right - 2, SpaceTap.intoSpace(right + m - 1, left, right)); assertEquals(500, SpaceTap.intoSpace(500, left, right))
    }
}
