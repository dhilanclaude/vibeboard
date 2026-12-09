// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** time the test screen is away (another app, the notification shade, the screen off) in the middle of a phrase is not typing time */
class TypingAwayTest {
    private var clock = 0L
    private fun run(): TypingTestRun = TypingTestRun(1, 3, 0, TypingTestRun.Meta(202649, 300, 1, 2, 77, 12345, 3)) { clock }

    @Test fun awayTimeInAPhraseIsNotActiveTime() {
        clock = 1000
        val t = TypingTestTracker("the cat sat") { clock }
        t.onSetComposing("t")
        clock += 2000; t.onForeground(false)
        clock += 120_000; t.onForeground(true)           // two minutes in another app
        clock += 1000; t.onSetComposing("th")
        assertEquals(123_000L, t.totalMs)
        assertEquals(3000L, t.activeMs)
    }

    @Test fun anAwaySpanStillGoingOnEndsAtTheLastCall() {
        clock = 0
        val t = TypingTestTracker("the cat sat") { clock }
        t.onSetComposing("t"); clock += 1000; t.onSetComposing("th")
        t.onForeground(false); clock += 50_000
        assertEquals(1000L, t.activeMs)
    }

    @Test fun twoAwaySpansAndNoneAreSummed() {
        clock = 0
        val t = TypingTestTracker("the cat sat") { clock }
        t.onSetComposing("t")
        clock += 1000; t.onForeground(false); clock += 10_000; t.onForeground(true)
        clock += 1000; t.onForeground(false); clock += 20_000; t.onForeground(true)
        clock += 1000; t.onSetComposing("th")
        assertEquals(33_000L, t.totalMs); assertEquals(3000L, t.activeMs)
        val u = TypingTestTracker("a b") { clock }
        u.onSetComposing("a"); clock += 400; u.onSetComposing("ab")
        assertEquals(400L, u.activeMs); assertEquals(400L, u.totalMs)
    }

    @Test fun anAwaySpanBeforeTheFirstCallIsIgnored() {
        clock = 0
        val t = TypingTestTracker("a b") { clock }
        t.onForeground(false); clock += 9000; t.onForeground(true)
        clock += 100; t.onSetComposing("a"); clock += 500; t.onSetComposing("ab")
        assertEquals(500L, t.activeMs)
    }

    @Test fun theRecordedMsAndSpeedUseActiveTime() {
        clock = 0
        val r = run()
        val p0 = r.target
        r.tracker().onSetComposing("x"); clock += 3000
        r.setResumed(false); clock += 300_000; r.setResumed(true)   // the screen was off for five minutes
        r.tracker().onSetComposing("xy"); clock += 3000; r.tracker().onSetComposing("xyz")
        r.next(p0)
        val ms = r.result(null).rows[0][TypingTestStore.P_MS]
        assertEquals(6000, ms)
        val slow = 60_000 * (p0.length / 5.0) / 6000      // the speed in words per minute of the typed characters over active time
        assertTrue(r.result(null).rows[0][22] > 0)
        assertTrue("speed from active time, not from ${300_000 + 6000} ms", r.result(null).rows[0][22] >= (slow * 10 * 0.9).toInt())
    }

    @Test fun focusLossCountsLikeLeavingAndBothMustBeBack() {
        clock = 0
        val r = run()
        r.tracker().onSetComposing("x")
        clock += 1000; r.setFocused(false); clock += 5000; r.setResumed(false); clock += 5000; r.setFocused(true); clock += 5000; r.setResumed(true)
        clock += 1000; r.tracker().onSetComposing("xy")
        assertEquals(2000L, r.tracker().activeMs)
    }

    @Test fun aPhraseStartedWhileAwayStartsAway() {
        clock = 0
        val r = run()
        r.setResumed(false); clock += 4000
        r.tracker().onSetComposing("x")                  // a call arrives while the screen is away: the span is not counted
        clock += 4000; r.setResumed(true); clock += 1000; r.tracker().onSetComposing("xy")
        assertEquals(1000L, r.tracker().activeMs)
    }
}
