// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which Backspace taps of a composing word qualify as a possible missed letter (docs/engine-decoder.md, "A Backspace tap read as a missed letter"), and the counters at the commit. */
class BkspCollectTest {
    /** Backspace sent at the release (vb_backspace_on_press off): the tap first, then the deletion */
    private fun Rig.bkspAtRelease() { tapKey(Keys.BACKSPACE); c.backspaceKey(false); c.backspaceComposing(); c.eventDone() }
    /** Backspace sent at the touch-down (the default): the deletion first, the tap at the release */
    private fun Rig.bkspAtPress() { c.backspaceKey(false); c.backspaceComposing(); c.eventDone(); tapKey(Keys.BACKSPACE); c.eventDone() }

    @Test fun aSingleBackspaceInsideAWordQualifiesEitherWay() {
        for (atPress in listOf(false, true)) {
            val r = Rig()
            r.type("hel"); if (atPress) r.bkspAtPress() else r.bkspAtRelease(); r.type("o")
            val b = r.c.composingBksp("heo")
            assertEquals(1, b.size, "at press: $atPress")
            assertEquals(2, b[0].pos); assertEquals('l'.code, b[0].deleted.code); assertEquals(Keys.BACKSPACE, b[0].bksp.code)
            assertTrue(r.c.composingBksp("hex").isEmpty(), "another string: not this word's taps")
        }
    }

    @Test fun heldRunsOfDeletionsAndTheFirstLetterDoNotQualify() {
        val held = Rig()
        held.type("hel"); held.c.backspaceKey(false); held.c.backspaceComposing(); held.c.eventDone()
        held.c.backspaceKey(true); held.c.backspaceComposing(); held.c.eventDone(); held.tapKey(Keys.BACKSPACE); held.type("lo")
        assertTrue(held.c.composingBksp("hlo").isEmpty(), "a held Backspace")
        val run = Rig()
        run.type("help"); run.bkspAtRelease(); run.bkspAtRelease(); run.type("lo")
        assertTrue(run.c.composingBksp("helo").isEmpty(), "two deletions in a row: deliberate")
        val first = Rig()
        first.type("hj"); first.bkspAtRelease(); first.type("i")
        assertEquals(1, first.c.composingBksp("hi").size)
        val alone = Rig()
        alone.type("j"); alone.bkspAtRelease(); alone.type("hi")
        assertTrue(alone.c.composingBksp("hi").isEmpty(), "the deleted letter was the word's first: nothing before it")
    }

    @Test fun theCommitCountsTheNoteAndAHandFixIsCompared() {
        val r = Rig()
        r.type("hel"); r.bkspAtRelease(); r.type("o")
        r.c.bkspNote = BkspNote("heo", "hello", wins = true, live = false, considered = 1, inReach = 1, lead = 7.0)
        r.commitWord("heo", typed = "heo")
        assertEquals(1L, r.counter("bksp.qualified")); assertEquals(1L, r.counter("bksp.would_win")); assertEquals(0L, r.counter("bksp.won"))
        assertEquals(1L, r.counter("bksp.lead.p10"))
        // the user re-opens the word and picks the reading's word: the hand fix agrees
        r.c.composingRestarted("heo")
        r.c.onCommit("hello", CommitSource.PICK, false, typed = "heo"); r.c.eventDone()
        r.c.flush()
        assertEquals(1L, r.counter("bksp.fix_agreed")); assertEquals(0L, r.counter("bksp.fix_other"))
        // a note for another string is dropped
        val o = Rig()
        o.type("cat"); o.c.bkspNote = BkspNote("cqt", "cart", wins = false, live = false); o.commitWord("cat", typed = "cat")
        assertEquals(0L, o.counter("bksp.qualified"))
    }
}
