// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SaveWarningPolicyTest {
    private val hour = 3_600_000L
    private val state = SaveWarningPolicy.State()
    private fun eval(h: SaveHealth, at: Long, enabled: Boolean = true) = SaveWarningPolicy.evaluate(state, h, at, enabled)

    @Test fun notSavedWarnsAtOnceThenAtMostEvery24Hours() {
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 1000))
        assertNull(eval(SaveHealth.NOT_SAVED, 1000 + 5 * hour))
        assertNull(eval(SaveHealth.NOT_SAVED, 1000 + 24 * hour - 1))
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 1000 + 24 * hour))
        assertNull(eval(SaveHealth.NOT_SAVED, 1000 + 30 * hour))
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 1000 + 48 * hour))
    }

    @Test fun unprotectedWarnsOnceAndNotAgainWhileItStays() {
        assertEquals(SaveWarningKind.UNPROTECTED, eval(SaveHealth.SAVED_UNPROTECTED, 0))
        for (d in 1..10) assertNull(eval(SaveHealth.SAVED_UNPROTECTED, d * 24 * hour))
    }

    @Test fun protectedNeverWarnsButResetsTheState() {
        assertNull(eval(SaveHealth.SAVED_PROTECTED, 0))
        assertEquals(SaveWarningKind.UNPROTECTED, eval(SaveHealth.SAVED_UNPROTECTED, hour))
        assertNull(eval(SaveHealth.SAVED_UNPROTECTED, 2 * hour))
        assertNull(eval(SaveHealth.SAVED_PROTECTED, 3 * hour))                        // lock screen set up
        assertEquals(SaveWarningKind.UNPROTECTED, eval(SaveHealth.SAVED_UNPROTECTED, 4 * hour)) // and removed again: the state changed back
    }

    @Test fun changingBetweenFailureAndFallbackWarnsAtOnce() {
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 0))
        assertEquals(SaveWarningKind.UNPROTECTED, eval(SaveHealth.SAVED_UNPROTECTED, hour))
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 2 * hour)) // a change: not held back by the 24 hours
    }

    @Test fun unknownDoesNotChangeTheRememberedState() {
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 0))
        assertNull(eval(SaveHealth.UNKNOWN, hour))
        assertNull(eval(SaveHealth.NOT_SAVED, 2 * hour))
        assertEquals(SaveHealth.NOT_SAVED, state.health)
    }

    @Test fun switchedOffTracksTheStateButShowsNothing() {
        assertNull(eval(SaveHealth.NOT_SAVED, 0, enabled = false))
        assertNull(eval(SaveHealth.SAVED_UNPROTECTED, hour, enabled = false))
        assertEquals(0L, state.lastWarnedMs)
        assertNull(eval(SaveHealth.SAVED_UNPROTECTED, 2 * hour))                        // switched on again: unchanged state, no warning
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 3 * hour))   // but a change warns
    }

    @Test fun aClockThatWentBackwardsDoesNotSilenceTheWarning() {
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 100 * hour))
        assertEquals(SaveWarningKind.NOT_SAVED, eval(SaveHealth.NOT_SAVED, 10 * hour))
    }
}
