// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.typing.VbSpaceSwipe.Decision.GO
import dev.vibeboard.typing.VbSpaceSwipe.Decision.STOCK
import dev.vibeboard.typing.VbSpaceSwipe.Decision.WAIT
import kotlin.test.Test
import kotlin.test.assertEquals

class VbSpaceSwipeTest {
    private val key = 108 // letter key width in px (1080 px wide screen)
    private fun decide(dx: Int, dy: Int = 0, immediate: Boolean = true, swiping: Boolean = false) = VbSpaceSwipe.decide(immediate, swiping, dx, dy, key)

    @Test fun `on by default`() {
        assertEquals(true, VbTypingSettings.DEFAULT_SPACE_SWIPE_IMMEDIATE)
    }

    @Test fun `a tap or a short slide stays a tap`() {
        for (dx in listOf(0, 3, -5, 20, 40, -60, 108, -108)) assertEquals(WAIT, decide(dx), "dx $dx")
        assertEquals(WAIT, decide(60, 30))
    }

    @Test fun `more than a key width horizontally starts the swipe, either direction, with no timing input`() {
        for (dx in listOf(109, -109, 150, -400)) assertEquals(GO, decide(dx), "dx $dx")
        assertEquals(GO, decide(120, 100)) // mostly horizontal
    }

    @Test fun `once swiping it goes on`() {
        assertEquals(GO, decide(0, swiping = true))
        assertEquals(GO, decide(5, 60, swiping = true))
    }

    @Test fun `vertical movement keeps the stock rule`() {
        assertEquals(STOCK, decide(10, 80))
        assertEquals(STOCK, decide(-10, -300))
        assertEquals(STOCK, decide(0, 30))
    }

    @Test fun `switch off - always stock`() {
        for ((dx, dy) in listOf(0 to 0, 200 to 0, -300 to 10, 0 to 100)) assertEquals(STOCK, decide(dx, dy, immediate = false), "dx $dx")
        assertEquals(STOCK, decide(500, 0, immediate = false, swiping = true))
    }

    @Test fun `threshold follows the key width and is at least one pixel`() {
        assertEquals(WAIT, VbSpaceSwipe.decide(true, false, 80, 0, 80))
        assertEquals(GO, VbSpaceSwipe.decide(true, false, 81, 0, 80))
        assertEquals(1, VbSpaceSwipe.thresholdFor(0))
    }

    // ---- two dimensions (px values as on a 420 dpi screen: step 26, dead zone 94, line 73, key 108)
    private fun plan(dx: Int, dy: Int, ax: Boolean = false, ay: Boolean = false) = VbSpaceSwipe.plan(ax, ay, dx, dy, 108, 26, 94, 73)

    @Test fun `defaults - vertical on, long press does nothing`() {
        assertEquals(true, VbTypingSettings.DEFAULT_SPACE_SWIPE_VERTICAL)
        assertEquals(VbTypingSettings.SPACE_LONG_PRESS_NOTHING, VbTypingSettings.DEFAULT_SPACE_LONG_PRESS)
    }

    @Test fun `a tap or a drift stays quiet on both axes`() {
        assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(0, 0))
        assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(100, 60)) // under a key width, under the dead zone
        assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(-40, -93))
    }

    @Test fun `ordinary horizontal swipe with a few millimetres of drift moves no lines`() {
        assertEquals(VbSpaceSwipe.Plan(true, false, 6, 0), plan(160, 80)) // 80 px = 4.8 mm up or down
        assertEquals(VbSpaceSwipe.Plan(true, false, -10, 0), plan(-270, -60))
    }

    @Test fun `a mostly vertical slide starts the swipe, up is negative`() {
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, -1), plan(10, -95))
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, 2), plan(-20, 150))
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, 1), plan(0, 94)) // the dead zone itself is a whole line
    }

    @Test fun `a diagonal slide moves both axes`() {
        assertEquals(VbSpaceSwipe.Plan(true, true, 6, 2), plan(160, 150))
    }

    @Test fun `armed axes stay armed - no lock to one axis`() {
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, 0), plan(5, 20, ay = true)) // vertical running, finger back near the reference
        assertEquals(VbSpaceSwipe.Plan(true, true, 1, 0), plan(30, 10, ax = true, ay = true))
        assertEquals(VbSpaceSwipe.Plan(true, false, 1, 0), plan(30, 60, ax = true)) // horizontal running: line step only after the dead zone
    }

    @Test fun `two dimensional only when all conditions hold`() {
        assertEquals(true, VbSpaceSwipe.twoDimensional(true, true, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(false, true, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, false, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, true, false, true)) // horizontal action is not Move cursor
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, true, true, false)) // the user chose another vertical action
    }

    @Test fun `line moves never leave the field`() {
        assertEquals(false, VbSpaceSwipe.mayMoveLine(false, -1, true, true)) // single line field: nothing
        assertEquals(false, VbSpaceSwipe.mayMoveLine(false, 1, true, true))
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, -1, false, true)) // up at the very start
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, 1, true, false)) // down at the very end
        assertEquals(true, VbSpaceSwipe.mayMoveLine(true, -1, true, false))
        assertEquals(true, VbSpaceSwipe.mayMoveLine(true, 1, false, true))
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, 0, true, true))
    }
}
