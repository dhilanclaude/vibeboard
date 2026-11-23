// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.typing.VbSpaceSwipe.Decision.GO
import dev.vibeboard.typing.VbSpaceSwipe.Decision.STOCK
import dev.vibeboard.typing.VbSpaceSwipe.Decision.WAIT
import dev.vibeboard.typing.SpaceSwipeMode.CAREFUL
import dev.vibeboard.typing.SpaceSwipeMode.INSTANT
import dev.vibeboard.typing.SpaceSwipeMode.NORMAL
import dev.vibeboard.typing.SpaceSwipeMode.OFF
import kotlin.test.Test
import kotlin.test.assertEquals

class VbSpaceSwipeTest {
    // px values as on a 420 dpi screen: key 108, character step 26, vertical dead zone 94, line 73
    private val key = 108
    private val step = 26
    private fun starts(mode: SpaceSwipeMode, dx: Int, ms: Long) = VbSpaceSwipe.horizontalStarts(mode, dx, key, step, ms)
    private fun decide(mode: SpaceSwipeMode, dx: Int, dy: Int = 0, ms: Long = 500, swiping: Boolean = false) =
        VbSpaceSwipe.decide(mode, swiping, dx, dy, key, step, ms)
    private fun plan(mode: SpaceSwipeMode, dx: Int, dy: Int = 0, ms: Long = 500, ax: Boolean = false, ay: Boolean = false) =
        VbSpaceSwipe.plan(mode, ax, ay, dx, dy, key, step, 94, 73, ms)

    @Test fun `default mode is normal, an unknown value too`() {
        assertEquals(NORMAL, SpaceSwipeMode.of(null))
        assertEquals(NORMAL, SpaceSwipeMode.of("bogus"))
        for (m in SpaceSwipeMode.entries) assertEquals(m, SpaceSwipeMode.of(m.id))
        assertEquals(true, VbTypingSettings.DEFAULT_SPACE_SWIPE_VERTICAL)
        assertEquals(VbTypingSettings.SPACE_LONG_PRESS_NOTHING, VbTypingSettings.DEFAULT_SPACE_LONG_PRESS)
    }

    @Test fun `old switch migrates - off stays HeliBoard timing, on or never set gives normal, the new setting wins`() {
        assertEquals(OFF, SpaceSwipeMode.migrate(null, false))
        assertEquals(NORMAL, SpaceSwipeMode.migrate(null, true))
        assertEquals(NORMAL, SpaceSwipeMode.migrate(null, null))
        assertEquals(CAREFUL, SpaceSwipeMode.migrate("careful", false))
        assertEquals(INSTANT, SpaceSwipeMode.migrate("instant", true))
    }

    @Test fun `instant - one step starts the swipe at any time`() {
        assertEquals(false, starts(INSTANT, 25, 0))
        for (ms in listOf(0L, 30L, 80L, 500L)) for (dx in listOf(26, -26, 40, -200)) assertEquals(true, starts(INSTANT, dx, ms), "$dx $ms")
    }

    @Test fun `normal - one step after the guard time, only more than a key width before it`() {
        assertEquals(false, starts(NORMAL, 25, 500)) // under one step
        assertEquals(false, starts(NORMAL, 30, 99)) // inside the guard
        assertEquals(false, starts(NORMAL, 60, 80))
        assertEquals(false, starts(NORMAL, 108, 99)) // exactly a key width is not more than a key width
        assertEquals(true, starts(NORMAL, 109, 20)) // a flick is never delayed
        assertEquals(true, starts(NORMAL, -120, 80))
        assertEquals(true, starts(NORMAL, 30, 100)) // guard over: one step is enough
        assertEquals(true, starts(NORMAL, -26, 400))
    }

    @Test fun `careful - more than a key width, any time`() {
        assertEquals(false, starts(CAREFUL, 108, 500))
        assertEquals(false, starts(CAREFUL, 60, 500))
        assertEquals(true, starts(CAREFUL, 109, 0))
        assertEquals(true, starts(CAREFUL, -200, 500))
    }

    @Test fun `off - never, stock timing`() {
        assertEquals(false, starts(OFF, 500, 500))
        assertEquals(STOCK, decide(OFF, 500))
        assertEquals(STOCK, decide(OFF, 500, swiping = true))
    }

    @Test fun `decide - wait, go, vertical stock`() {
        assertEquals(WAIT, decide(NORMAL, 40, ms = 50))
        assertEquals(GO, decide(NORMAL, 40, ms = 150))
        assertEquals(GO, decide(INSTANT, -30, ms = 10))
        assertEquals(WAIT, decide(CAREFUL, 100))
        assertEquals(GO, decide(NORMAL, 0, swiping = true))
        assertEquals(STOCK, decide(NORMAL, 10, 80))
        assertEquals(WAIT, decide(INSTANT, 20, 10)) // horizontal intent but under a step
    }

    @Test fun `the cursor follows the finger from the first character - slow slide of 30, 60, 120 px`() {
        for (mode in listOf(INSTANT, NORMAL)) {
            assertEquals(1, plan(mode, 30).stepsX, "$mode 30") // 30 / 26
            assertEquals(2, plan(mode, 60).stepsX, "$mode 60")
            assertEquals(4, plan(mode, 120).stepsX, "$mode 120")
            assertEquals(-1, plan(mode, -30).stepsX)
        }
        assertEquals(0, plan(CAREFUL, 30).stepsX)
        assertEquals(4, plan(CAREFUL, 120).stepsX) // careful: the jump after the key width is the old behaviour
    }

    @Test fun `normal - the cursor catches up when the guard passes`() {
        assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(NORMAL, 52, ms = 60)) // ignored inside the guard
        assertEquals(VbSpaceSwipe.Plan(true, false, 2, 0), plan(NORMAL, 52, ms = 100)) // two characters at once: travel / step
    }

    @Test fun `no dead zone jump once armed - steps are travel over step`() {
        var dx = 26
        val p = plan(INSTANT, dx)
        assertEquals(1, p.stepsX)
        // the caller moves the reference on by the steps it used: the next 26 px give one more character
        dx -= p.stepsX * step
        assertEquals(0, plan(INSTANT, dx + 10, ax = true).stepsX)
        assertEquals(1, plan(INSTANT, dx + 26, ax = true).stepsX)
    }

    @Test fun `vertical keeps its dead zone and step in every mode`() {
        for (mode in listOf(INSTANT, NORMAL, CAREFUL)) {
            assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(mode, 0, 93), "$mode")
            assertEquals(VbSpaceSwipe.Plan(false, true, 0, -1), plan(mode, 0, -95, ms = 10), "$mode")
            assertEquals(2, plan(mode, 0, 150, ms = 10).stepsY)
        }
        // a horizontal swipe whose finger drifts under the dead zone moves no lines
        assertEquals(VbSpaceSwipe.Plan(true, false, 6, 0), plan(INSTANT, 160, 80))
        // diagonal
        assertEquals(VbSpaceSwipe.Plan(true, true, 6, 2), plan(NORMAL, 160, 150))
    }

    @Test fun `armed axes stay armed`() {
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, 0), plan(NORMAL, 5, 20, ay = true))
        assertEquals(VbSpaceSwipe.Plan(true, true, 1, 0), plan(NORMAL, 30, 10, ax = true, ay = true, ms = 5))
    }

    @Test fun `two dimensional only when all conditions hold`() {
        assertEquals(true, VbSpaceSwipe.twoDimensional(true, NORMAL, true, true))
        assertEquals(true, VbSpaceSwipe.twoDimensional(true, INSTANT, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(false, NORMAL, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, OFF, true, true))
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, NORMAL, false, true)) // horizontal action is not Move cursor (None: cursor movement off)
        assertEquals(false, VbSpaceSwipe.twoDimensional(true, NORMAL, true, false))
    }

    @Test fun `line moves never leave the field`() {
        assertEquals(false, VbSpaceSwipe.mayMoveLine(false, -1, true, true))
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, -1, false, true))
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, 1, true, false))
        assertEquals(true, VbSpaceSwipe.mayMoveLine(true, -1, true, false))
        assertEquals(true, VbSpaceSwipe.mayMoveLine(true, 1, false, true))
        assertEquals(false, VbSpaceSwipe.mayMoveLine(true, 0, true, true))
    }

    @Test fun `counter - a slide of at least one step that ended as a space`() {
        assertEquals(false, VbSpaceSwipe.slideEndedAsSpace(25, step, false))
        assertEquals(true, VbSpaceSwipe.slideEndedAsSpace(26, step, false))
        assertEquals(true, VbSpaceSwipe.slideEndedAsSpace(90, step, false))
        assertEquals(false, VbSpaceSwipe.slideEndedAsSpace(90, step, true)) // it was a swipe, no space typed
        assertEquals(false, VbSpaceSwipe.slideEndedAsSpace(0, step, false)) // a plain tap
    }

    @Test fun `counter - a swipe that moved the cursor`() {
        assertEquals(true, VbSpaceSwipe.swipeMovedCursor(true, true))
        assertEquals(false, VbSpaceSwipe.swipeMovedCursor(true, false)) // e.g. a line move refused in a single line field
        assertEquals(false, VbSpaceSwipe.swipeMovedCursor(false, true))
    }

    @Test fun `counter names`() {
        assertEquals("space_slide_typed_space", dev.vibeboard.collect.Counter.SPACE_SLIDE_TYPED_SPACE)
        assertEquals("space_swipe_cursor_moved", dev.vibeboard.collect.Counter.SPACE_SWIPE_CURSOR_MOVED)
    }
}
