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
        assertEquals(4, plan(CAREFUL, 120).stepsX) // careful: the jump after the key width is the old behavior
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

    @Test fun `a straight vertical drag arms the vertical axis alone`() {
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, -1), plan(NORMAL, 0, -95))
        assertEquals(VbSpaceSwipe.Plan(false, true, 0, 2), plan(INSTANT, 3, 150)) // a few pixels of drift sideways move no characters
    }

    @Test fun `the axes are independent like a trackpad`() {
        assertEquals(VbSpaceSwipe.Plan(true, true, 6, 2), plan(INSTANT, 160, 150)) // diagonal: both move
        assertEquals(VbSpaceSwipe.Plan(true, false, 5, 0), plan(INSTANT, 140, -60)) // under the vertical dead zone: sideways only
        assertEquals(VbSpaceSwipe.Plan(true, true, 1, -1), plan(INSTANT, 30, -100, ay = true)) // sideways while going up
    }

    @Test fun `a tap with a tiny slide up types a space - nothing arms`() {
        for (mode in listOf(INSTANT, NORMAL, CAREFUL)) {
            assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(mode, 4, -20, ms = 60), "$mode")
            assertEquals(VbSpaceSwipe.Plan(false, false, 0, 0), plan(mode, 10, -40, ms = 90), "$mode")
        }
    }

    // text "abcdefgh\nij\nklmnopqr" with the cursor at the offset marked by the bar
    private fun move(text: String, cursor: Int, steps: Int, pref: Int = -1) =
        VbSpaceSwipe.lineMove(text.substring(0, cursor), text.substring(cursor), steps, pref, false, false)

    @Test fun `line moves keep the column over a short line and back`() {
        val t = "abcdefgh\nij\nklmnopqr"
        val a = move(t, 5, 1)!! // column 5 of line 1, down onto "ij" (length 2): its end, offset 11
        assertEquals(6, a.delta)
        assertEquals(5, a.column)
        val b = move(t, 11, 1, a.column)!! // on to "klmnopqr", column 5 again: offset 12 + 5
        assertEquals(17 - 11, b.delta)
        val c = move(t, 17, -1, b.column)!! // and back up through the short line
        assertEquals(11 - 17, c.delta)
        assertEquals(5 - 11, move(t, 11, -1, c.column)!!.delta) // up again: column 5 of line 1 (offset 5)
    }

    @Test fun `line moves start from the cursor's own column and go to the ends at the first and last line`() {
        val t = "abcdefgh\nij\nklmnopqr"
        assertEquals(2, move(t, 2, 1)!!.column)
        assertEquals(-3, move(t, 3, -1)!!.delta) // first line: the start of the text
        assertEquals(t.length - 14, move(t, 14, 1)!!.delta) // last line: the end of the text
    }

    @Test fun `line moves of several steps at once and the editor's own layout for long lines`() {
        val t = "ab\ncd\nef\ngh"
        assertEquals(VbSpaceSwipe.LineMove(6, 1), move(t, 1, 2)) // 1 -> 7 (line 3, column 1)
        // a long line may wrap: the editor moves
        assertEquals(null, move("x".repeat(40) + "\nabc", 3, 1))
        assertEquals(null, move("abc\n" + "x".repeat(40), 2, 1))
        // the window ended inside the line: unknown
        assertEquals(null, VbSpaceSwipe.lineMove("abc", "def\nghi", 1, -1, true, false))
        assertEquals(null, VbSpaceSwipe.lineMove("abc\ndef", "gh", 1, -1, false, true))
    }

    @Test fun `single line fields show no lines, wrapped chat boxes do`() {
        val none = 1; val done = 6; val send = 4; val text = true
        // multi-line flag
        assertEquals(true, VbSpaceSwipe.fieldShowsLines(true, text, 0, done, 0, false))
        // line break in the text
        assertEquals(true, VbSpaceSwipe.fieldShowsLines(false, text, 0, done, 5, true))
        // chat box without the flag, long enough to wrap
        assertEquals(true, VbSpaceSwipe.fieldShowsLines(false, text, 0x40, none, 60, false))
        assertEquals(true, VbSpaceSwipe.fieldShowsLines(false, text, 0, send, 40, false))
        // too short to have wrapped, or the single-line default action: single line
        assertEquals(false, VbSpaceSwipe.fieldShowsLines(false, text, 0, none, 10, false))
        assertEquals(false, VbSpaceSwipe.fieldShowsLines(false, text, 0, done, 80, false))
        // url, e-mail, password, filter, search: never, whatever the text; a web text area carries the flag
        for (v in listOf(0x10, 0x20, 0x80, 0x90, 0xb0, 0xe0)) assertEquals(false, VbSpaceSwipe.fieldShowsLines(false, text, v, none, 80, true), "$v")
        assertEquals(true, VbSpaceSwipe.fieldShowsLines(true, text, 0xa0, done, 5, false))
        // not the text class (number, phone, date)
        assertEquals(false, VbSpaceSwipe.fieldShowsLines(false, false, 0, none, 80, true))
    }
}
