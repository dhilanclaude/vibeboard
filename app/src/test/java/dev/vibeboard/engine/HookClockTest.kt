// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.content.Context
import androidx.core.content.edit
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The hidden test hook switches itself off one hour after it was turned on: the pure rule with a fake clock, and the hook with real preferences. */
@RunWith(RobolectricTestRunner::class)
class HookClockTest {
    private val h = HookClock.LIMIT_MS
    private val t0 = 1_700_000_000_000L

    @AfterTest fun after() { TestHook.set(false) }

    @Test fun offStaysOffAndClearsTheStamp() {
        assertEquals(HookClock.Result(false, 0L), HookClock.step(false, 0L, t0))
        assertEquals(HookClock.Result(false, 0L), HookClock.step(false, t0 - 5, t0))
    }

    @Test fun onWithoutAStampStampsNow() {
        assertEquals(HookClock.Result(true, t0), HookClock.step(true, 0L, t0))
    }

    @Test fun onWithinTheHourKeepsTheStamp() {
        assertEquals(HookClock.Result(true, t0), HookClock.step(true, t0, t0))
        assertEquals(HookClock.Result(true, t0), HookClock.step(true, t0, t0 + h - 1))
    }

    @Test fun onForAnHourSwitchesOffAndClears() {
        assertEquals(HookClock.Result(false, 0L), HookClock.step(true, t0, t0 + h))
        assertEquals(HookClock.Result(false, 0L), HookClock.step(true, t0, t0 + 5 * h))
    }

    @Test fun clockSetBackwardsRestamps() {
        assertEquals(HookClock.Result(true, t0), HookClock.step(true, t0 + 10 * h, t0))
        assertEquals(HookClock.Result(true, t0), HookClock.step(true, t0 + 1, t0))
    }

    @Test fun offThenOnAgainGetsAFreshHour() {
        var r = HookClock.step(true, 0L, t0)
        r = HookClock.step(true, r.since, t0 + h - 1)
        assertTrue(r.on)
        r = HookClock.step(false, r.since, t0 + h - 1)
        assertEquals(0L, r.since)
        r = HookClock.step(true, r.since, t0 + h + 10)
        assertEquals(HookClock.Result(true, t0 + h + 10), r)
        assertTrue(HookClock.step(true, r.since, t0 + 2 * h + 9).on)
        assertFalse(HookClock.step(true, r.since, t0 + 2 * h + 10).on)
    }

    @Test fun theHookStampsAtStartAndSwitchesItselfOff() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("hookclock", Context.MODE_PRIVATE)
        p.edit(commit = true) { clear() }
        TestHook.apply(p, null)
        assertFalse(TestHook.on, "off by default")
        assertFalse(p.contains(TestHook.SINCE_PREF), "no stamp while off")

        // a step sets the pref directly, without a stamp: the start stamps now
        val before = System.currentTimeMillis()
        p.edit(commit = true) { putBoolean(TestHook.PREF, true) }
        TestHook.apply(p, null)
        assertTrue(TestHook.on)
        val stamp = p.getLong(TestHook.SINCE_PREF, 0L)
        assertTrue(stamp >= before && stamp <= System.currentTimeMillis(), "stamped now")

        // within the hour: stays on, the stamp is kept
        TestHook.apply(p, null)
        assertTrue(TestHook.on)
        assertEquals(stamp, p.getLong(TestHook.SINCE_PREF, 0L))

        // a stamp older than an hour: off, the pref is off and the stamp is cleared
        p.edit(commit = true) { putLong(TestHook.SINCE_PREF, System.currentTimeMillis() - h - 1000) }
        TestHook.apply(p, null)
        assertFalse(TestHook.on)
        assertFalse(p.getBoolean(TestHook.PREF, true), "the pref is off")
        assertFalse(p.contains(TestHook.SINCE_PREF), "the stamp is cleared")

        // turned off and on again: a fresh hour
        p.edit(commit = true) { putBoolean(TestHook.PREF, true) }
        TestHook.apply(p, null)
        assertTrue(TestHook.on)
        p.edit(commit = true) { putBoolean(TestHook.PREF, false) }
        TestHook.apply(p, null)
        assertFalse(TestHook.on)
        assertFalse(p.contains(TestHook.SINCE_PREF), "seen off: the stamp is cleared")
    }

    @Test fun theUseTimeCheckSwitchesItOffWithoutARestart() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("hookclock2", Context.MODE_PRIVATE)
        p.edit(commit = true) { clear(); putBoolean(TestHook.PREF, true) }
        TestHook.apply(p, null)
        assertTrue(TestHook.on)
        // the cached stamp is the only thing the touch path reads: age it through a start with an old stamp that is still on, then let the pure rule decide
        TestHook.ageForTest(System.currentTimeMillis() - h - 1)
        assertFalse(TestHook.on, "the check at use switches it off")
        assertFalse(p.getBoolean(TestHook.PREF, true))
        assertFalse(p.contains(TestHook.SINCE_PREF))
    }
}
