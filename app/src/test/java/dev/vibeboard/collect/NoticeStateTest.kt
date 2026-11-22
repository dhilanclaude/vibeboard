// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoticeStateTest {
    @Test fun aNoticeMayShowUntilTheUserPressesAKey() {
        val s = NoticeState()
        assertTrue(s.canShow())
        s.userInput()
        assertFalse(s.canShow())
        s.startField()                                  // the next field
        assertTrue(s.canShow())
    }

    @Test fun aShownNoticeExpiresAfterSixSeconds() {
        val s = NoticeState()
        assertFalse(s.expired(10_000))                  // nothing shown
        s.shown(1000)
        assertTrue(s.isShowing)
        assertFalse(s.expired(1000 + 5999)); assertTrue(s.expired(1000 + 6000))
        s.cleared()
        assertFalse(s.isShowing); assertFalse(s.expired(100_000))
    }

    @Test fun startingAFieldDropsAShownNotice() {
        val s = NoticeState()
        s.shown(0); s.startField()
        assertFalse(s.isShowing)
    }

    // ---- the warning policy only moves when the notice was really shown

    private val hour = 3_600_000L

    @Test fun aWarningThatCouldNotBeShownStaysDue() {
        val state = SaveWarningPolicy.State()
        assertNull(SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.NOT_SAVED, 1000, true) { false })   // the user was already typing
        assertEquals(SaveHealth.UNKNOWN, state.health); assertEquals(0L, state.lastWarnedMs)
        assertEquals(SaveWarningKind.NOT_SAVED, SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.NOT_SAVED, 2000, true) { true })
        assertEquals(SaveHealth.NOT_SAVED, state.health); assertEquals(2000L, state.lastWarnedMs)
        assertNull(SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.NOT_SAVED, 2000 + hour, true) { error("not due") })
    }

    @Test fun stateWithoutAWarningIsTrackedWithoutAskingToShow() {
        val state = SaveWarningPolicy.State()
        assertNull(SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.SAVED_PROTECTED, 0, true) { error("nothing to show") })
        assertEquals(SaveHealth.SAVED_PROTECTED, state.health)
        assertNull(SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.NOT_SAVED, 1, false) { error("switched off") })
        assertEquals(SaveHealth.NOT_SAVED, state.health)
    }

    @Test fun theUnprotectedNoticeIsOnceAndTheSinkSeesTheRightKind() {
        val state = SaveWarningPolicy.State()
        val seen = ArrayList<SaveWarningKind>()
        repeat(3) { SaveWarningPolicy.evaluateAndCommit(state, SaveHealth.SAVED_UNPROTECTED, it * 24 * hour, true) { k -> seen.add(k); true } }
        assertEquals(listOf(SaveWarningKind.UNPROTECTED), seen)
    }
}
