// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import dev.vibeboard.auto.AutoRules.ChooserState
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rule of the automatic Forgiving space bar (pure). Evidence is the share of space taps that were missing spaces (saved touches, not counting the ones the person repeated) over a running window.
 *
 * The thresholds (docs/engine-decoder.md): a typist whose space taps land inside the bar has next to no saved touches (well under 0.1 % of space taps); a typist whose landing is cut off at the keyboard's
 * edge has 1 % or more. 0.3 % is the geometric middle of 0.1 % and 1 %, and the interval bound keeps a lucky streak from turning it on.
 */
class AutoSpaceTest {
    @Test fun nothingBeforeEnoughSpaceTaps() {
        assertNull(AutoSpace.propose(499, 50, false)); assertNull(AutoSpace.propose(0, 0, false)); assertNull(AutoSpace.propose(499, 0, true))
    }

    @Test fun aTypistWhoseTapsLandPastTheEdgeTurnsItOn() {
        // 1 % of 1,000 space taps; the cautious end of the estimates (0.9 %) at 1,500; 2.5 % at the minimum of 500
        assertEquals(1, AutoSpace.propose(1000, 10, false)); assertEquals(1, AutoSpace.propose(1500, 14, false)); assertEquals(1, AutoSpace.propose(500, 13, false))
        assertEquals(1, AutoSpace.propose(2000, 40, false))
    }

    @Test fun aTypistWhoseTapsLandOnTheBarNeverTurnsItOn() {
        // 0.1 % at the most, 0.05 % more typically: from 500 to 4,000 space taps
        for (taps in listOf(500L, 1000L, 2000L, 3000L, 4000L)) for (rate in listOf(0.0, 0.0005, 0.001)) {
            val needed = Math.round(taps * rate)
            assertNotEquals(1, AutoSpace.propose(taps, needed, false), "taps $taps needed $needed")
        }
    }

    @Test fun aFewEventsAreNoEvidenceEvenAtAHighShare() {
        assertNull(AutoSpace.propose(500, 5, false), "1 % but only 5 touches: under the minimum of 6")
        assertEquals(1, AutoSpace.propose(500, 6, false))
    }

    @Test fun theShareThresholdIsPointThreePercent() {
        assertNull(AutoSpace.propose(3000, 8, false), "0.27 %")
        assertEquals(1, AutoSpace.propose(3000, 9, false), "0.30 %: the lower end of the interval is above 0.1 %")
    }

    @Test fun onlyClearlyLowEvidenceTurnsItOffAgain() {
        assertEquals(1, AutoSpace.propose(3000, 3, true), "0.1 % is the level of a typist who lands on the bar but not clearly low: it stays on")
        assertEquals(1, AutoSpace.propose(1000, 0, true), "not enough space taps to say it dropped")
        assertEquals(1, AutoSpace.propose(2000, 0, true), "the upper end of the interval is still 0.19 %")
        assertEquals(0, AutoSpace.propose(4000, 0, true)); assertEquals(0, AutoSpace.propose(4000, 1, true)); assertEquals(1, AutoSpace.propose(3000, 1, true), "one in 3,000 is not yet clearly low")
        assertEquals(0, AutoSpace.propose(2600, 0, true), "none in 2,600 is")
        assertEquals(1, AutoSpace.propose(4000, 5, true))
    }

    @Test fun neverOnAndClearlyLowIsADecisionToKeepItOff() {
        assertEquals(0, AutoSpace.propose(4000, 0, false)); assertNull(AutoSpace.propose(1000, 0, false), "not yet")
    }

    @Test fun theBinsCoverTheLandingFromAboveTheBarToTheEdge() {
        assertEquals(0, AutoSpace.bin(-0.6)); assertEquals(0, AutoSpace.bin(-0.46)); assertEquals(1, AutoSpace.bin(-0.45)); assertEquals(1, AutoSpace.bin(-0.31))
        assertEquals(2, AutoSpace.bin(-0.2)); assertEquals(3, AutoSpace.bin(-0.01)); assertEquals(4, AutoSpace.bin(0.0)); assertEquals(4, AutoSpace.bin(0.14))
        assertEquals(5, AutoSpace.bin(0.2)); assertEquals(6, AutoSpace.bin(0.3)); assertEquals(7, AutoSpace.bin(0.45)); assertEquals(7, AutoSpace.bin(0.9))
        assertEquals(AutoSpace.BINS, AutoSpace.EDGES.size + 1)
    }

    @Test fun theTallyHalvesAndRoundTrips() {
        AutoSpace.clear()
        AutoSpace.wanted = true; AutoSpace.gate = { true }; AutoSpace.counter = { }
        repeat(30) { AutoSpace.keyDown(32, 100 + it, 100, 138, it * 1000L) }
        AutoSpace.keyDown(97, 0, 0, 138, 99_000L)
        repeat(4) { AutoSpace.rescued(false, 1_000_000L, 1_000_050L) }
        AutoSpace.rescued(true, 2_000_000L, 2_000_050L)
        val s = AutoSpace.snapshot()
        assertEquals(30L + 1L, s.taps, "29 space taps with the strip one"); // 30 downs + 1 strip tap
        assertEquals(4L, s.roll); assertEquals(1L, s.strip); assertEquals(5L, s.needed())
        val text = AutoSpace.encode(ChooserState(AutoRules.DECIDED, 1, 1200L, AutoRules.NONE, 0L, 0, AutoRules.RULE_VERSION, 1), 345L)
        AutoSpace.clear(); assertEquals(0L, AutoSpace.snapshot().taps)
        var got: ChooserState? = null; var ev = 0L
        assertTrue(AutoSpace.decode(text) { st, e -> got = st; ev = e })
        assertEquals(s.taps, AutoSpace.snapshot().taps); assertEquals(s.hist.toList(), AutoSpace.snapshot().hist.toList()); assertEquals(5L, AutoSpace.snapshot().needed())
        assertEquals(1, got!!.value); assertEquals(1200L, got!!.sinceWords); assertEquals(345L, ev)
        val h = AutoSpace.snapshot(); h.halve(); assertEquals(15L, h.taps); assertEquals(2L, h.roll)
        // a list of another length or version is not read
        AutoSpace.clear(); assertFalse(AutoSpace.decode(text.substringBeforeLast(',')) { _, _ -> }); assertFalse(AutoSpace.decode("2," + text.substringAfter(',')) { _, _ -> }); assertFalse(AutoSpace.decode("") { _, _ -> })
        assertEquals(0L, AutoSpace.snapshot().taps)
    }

    // ---------------------------------------------------------------- the rule over time, for simulated typists (with the real confirmation, rest and window rules)

    private class Run(val onAt: Long, val offAfterOn: Boolean)

    /** one typist who misses a share [p] of their space taps: [maxTaps] space taps in looks of 50; returns the space-tap count at which it first turned on (-1 never) and whether it went off again later */
    private fun typist(rng: Random, p: Double, maxTaps: Long, startOn: Boolean = false): Run {
        val t = AutoSpace.Tally()
        var st = ChooserState()
        var words = 0L; var onAt = -1L; var off = false
        if (startOn) st = ChooserState(AutoRules.DECIDED, 1, 0L, AutoRules.NONE, 0L, 0, AutoRules.RULE_VERSION, 1)
        while (words < maxTaps) {
            for (i in 0 until 50) { t.taps++; if (rng.nextDouble() < p) t.roll++ }
            words += 50
            val cur = st.effective(0)
            val o = AutoRules.decide(st, AutoRules.Evidence(AutoSpace.propose(t.taps, t.needed(), cur == 1)), 0, words)
            st = o.state
            if (o.changedTo == 1 && onAt < 0) onAt = words
            if (o.changedTo == 0 && (onAt >= 0 || startOn)) off = true
            if (t.taps >= AutoSpace.WINDOW_MAX) t.halve()
        }
        return Run(onAt, off)
    }

    private fun fraction(p: Double, people: Int, maxTaps: Long, seed: Long, startOn: Boolean = false, pred: (Run) -> Boolean): Double {
        val rng = Random(seed); var n = 0
        repeat(people) { if (pred(typist(rng, p, maxTaps, startOn))) n++ }
        return n.toDouble() / people
    }

    @Test fun simulatedTypistsWhoLandOnTheBarAlmostNeverTurnItOn() {
        // two years of typing (about 1,000 space taps a day would be 700,000; 20,000 is a month of heavy use): the false switch-on rate
        val low = fraction(0.0005, 1000, 20_000, 1) { it.onAt >= 0 }
        val up = fraction(0.001, 1000, 20_000, 2) { it.onAt >= 0 }
        val zero = fraction(0.0, 1000, 20_000, 3) { it.onAt >= 0 }
        println("SIM landing on the bar: false switch-on within 20,000 space taps: p=0.00% $zero, p=0.05% $low, p=0.10% $up")
        assertEquals(0.0, zero); assertTrue(low <= 0.005, "0.05 %: $low"); assertTrue(up <= 0.03, "0.10 %, the upper bound of a typist who lands on the bar: $up")
    }

    @Test fun simulatedTypistsWhoMissOnePercentOrMoreTurnItOnWithinAFewDays() {
        for ((p, within, need) in listOf(Triple(0.01, 3000L, 0.99), Triple(0.02, 2000L, 0.99), Triple(0.047, 1500L, 0.99), Triple(0.005, 10_000L, 0.90))) {
            val f = fraction(p, 500, 20_000, (p * 1e4).toLong()) { it.onAt in 0..within }
            println("SIM turn-on: p=${p * 100}% within $within space taps: ${f * 100}%")
            assertTrue(f >= need, "p=$p within $within: $f")
        }
    }

    @Test fun simulatedTypistsWhoKeepMissingStayOn() {
        val f = fraction(0.01, 300, 40_000, 7, startOn = true) { it.offAfterOn }
        println("SIM stays on: p=1%, goes off again within 40,000 space taps: ${f * 100}%")
        assertTrue(f <= 0.005, "$f")
    }

    @Test fun simulatedTypistsWhoStopMissingGoOffAgain() {
        val f = fraction(0.0, 300, 30_000, 8, startOn = true) { it.offAfterOn }
        println("SIM turns off: p=0%, off within 30,000 space taps: ${f * 100}%")
        assertTrue(f >= 0.99, "$f")
        val g = fraction(0.0005, 300, 30_000, 9, startOn = true) { it.offAfterOn }
        println("SIM turns off: p=0.05%, off within 30,000 space taps: ${g * 100}%")
        assertTrue(g >= 0.9, "$g")
    }
}
