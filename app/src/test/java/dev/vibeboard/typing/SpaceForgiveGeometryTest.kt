// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The geometry decisions of the forgiving space bar (vb_space_forgiving), as pure functions. */
class SpaceForgiveGeometryTest {
    @Test fun aFingerWithinOneAndAHalfKeyHeightsKeepsTheSpaceBar() {
        assertTrue(SpaceForgive.keeps(0, 0, 100))
        assertTrue(SpaceForgive.keeps(0, 150, 100))
        assertTrue(SpaceForgive.keeps(90, 120, 100))     // 150 px away on the diagonal
        assertFalse(SpaceForgive.keeps(0, 151, 100))
        assertFalse(SpaceForgive.keeps(100, 120, 100))   // 156 px
        assertFalse(SpaceForgive.keeps(0, 0, 0), "no key height known: nothing is forgiven")
    }

    @Test fun theStripReachIsTheSmallerOfTheStripAndSixTenthsOfAKeyHeight() {
        assertEquals(60, SpaceForgive.stripReach(100, 126))
        assertEquals(40, SpaceForgive.stripReach(100, 40))
        assertEquals(0, SpaceForgive.stripReach(100, 0))
        assertEquals(0, SpaceForgive.stripReach(100, -5))
    }

    @Test fun aTouchInTheTopOfTheStripUnderTheKeyboardIsForwarded() {
        // keyboard view [0,1080) x ..2274, window to 2400, key height 150 px: the reach is 90 px
        fun hit(x: Int, y: Int) = SpaceForgive.inStrip(x, y, 0, 1080, 2274, 150, 2400)
        assertTrue(hit(500, 2274))
        assertTrue(hit(500, 2363))
        assertFalse(hit(500, 2364), "below the reach")
        assertFalse(hit(500, 2273), "inside the keyboard view")
        assertFalse(hit(-1, 2300))
        assertFalse(hit(1080, 2300), "the right edge is outside")
        assertTrue(hit(1079, 2300))
    }

    @Test fun aStripTouchIsPutOnTheLastPixelRowOfTheKeys() {
        assertEquals(2273, SpaceForgive.forwardY(2274, 2274))   // the keys reach the bottom of the view
        assertEquals(204, SpaceForgive.forwardY(205, 216))      // the keys end above the bottom of the view: the part under them belongs to no key
        assertEquals(215, SpaceForgive.forwardY(400, 216))      // never below the view
        assertEquals(0, SpaceForgive.forwardY(0, 216))
    }

    @Test fun aWindowWithNoStripForwardsNothing() {
        assertFalse(SpaceForgive.inStrip(500, 2274, 0, 1080, 2274, 150, 2274))
        assertFalse(SpaceForgive.inStrip(500, 2280, 0, 1080, 2274, 0, 2400))
    }

    @Test fun theSettingIsOffByDefault() {
        assertFalse(VbTypingSettings.DEFAULT_SPACE_FORGIVING)
    }
}
