// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals

/** The comma and period model's two sides scored against the person's own text ("Let the keyboard choose"): what a deletion followed by a key says. */
class PunctScoreTest {
    private fun watch(live: Boolean = false) = PunctShadow.Watch(Keys.COMMA, 0L, live, 0, StatsStore(), 0, 0).also { it.alt = Keys.PERIOD }

    @Test fun aKeptKeyCountsForTheSideThatCommittedIt() {
        val w = watch()
        PunctShadow.advance(w, Keys.SPACE, 100); PunctShadow.advance(w, Keys.PERIOD, 200); PunctShadow.advance(w, Keys.SPACE, 300)
        assertEquals(PunctShadow.KEPT, w.outcome)
        assertEquals(1, PunctShadow.scoreOf(w.outcome, w.next, w.alt))
    }

    @Test fun aDeletedKeyFollowedByTheOtherSidesKeyCountsForTheOtherSide() {
        val w = watch()
        PunctShadow.advance(w, Keys.BACKSPACE, 100)
        assertEquals(PunctShadow.UNDONE, w.outcome, "the window itself is settled at the deletion, as before")
        kotlin.test.assertTrue(w.awaitingNext)
        PunctShadow.advance(w, Keys.SHIFT, 150)   // a shift types nothing: not the key
        kotlin.test.assertTrue(w.awaitingNext)
        PunctShadow.advance(w, Keys.PERIOD, 200)
        kotlin.test.assertFalse(w.awaitingNext); assertEquals(Keys.PERIOD, w.next)
        assertEquals(2, PunctShadow.scoreOf(w.outcome, w.next, w.alt))
    }

    @Test fun aDeletedKeyFollowedBySomethingElseCountsForNeither() {
        val w = watch()
        PunctShadow.advance(w, Keys.BACKSPACE, 100); PunctShadow.advance(w, Keys.SPACE, 200)
        assertEquals(3, PunctShadow.scoreOf(w.outcome, w.next, w.alt))
    }

    @Test fun aLateKeyAfterTheDeletionIsNoEvidence() {
        val w = watch()
        PunctShadow.advance(w, Keys.BACKSPACE, 100)
        PunctShadow.advance(w, Keys.PERIOD, 100 + PunctShadow.EXPIRE_MS + 1)
        assertEquals(PunctShadow.UNDONE, w.outcome); assertEquals(-1, w.next)
        assertEquals(3, PunctShadow.scoreOf(w.outcome, w.next, w.alt), "undone, and no key said which side: neither")
        assertEquals(0, PunctShadow.scoreOf(PunctShadow.EXPIRED, -1, Keys.PERIOD))
        assertEquals(0, PunctShadow.scoreOf(PunctShadow.OPEN, -1, Keys.PERIOD))
    }
}
