// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import dev.vibeboard.auto.AutoRules.ChooserState
import dev.vibeboard.auto.AutoRules.Evidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The framework rules of "Let the keyboard choose" with synthetic evidence: hysteresis, cooldown, no flapping, safety, the proposals of the device-measured items. */
class AutoRulesTest {
    private val base = 80

    @Test fun aSingleLookNeverChangesAnything() {
        val o = AutoRules.decide(ChooserState(), Evidence(100), base, 1000)
        assertNull(o.changedTo); assertEquals(AutoRules.LEARNING, o.state.phase)
        assertEquals(100, o.state.pending)
    }

    @Test fun theSameCandidateTwiceApartChanges() {
        var s = AutoRules.decide(ChooserState(), Evidence(100), base, 1000).state
        // a second look in the same window (less than MIN_GAP_WORDS later) is not a second look
        val same = AutoRules.decide(s, Evidence(100), base, 1000 + AutoRules.MIN_GAP_WORDS - 1)
        assertNull(same.changedTo)
        val o = AutoRules.decide(s, Evidence(100), base, 1000 + AutoRules.MIN_GAP_WORDS)
        assertEquals(100, o.changedTo); assertEquals(AutoRules.Reason.EVIDENCE, o.reason)
        assertEquals(AutoRules.DECIDED, o.state.phase); assertEquals(1, o.state.changes)
        assertEquals(100, o.state.effective(base))
    }

    @Test fun anotherCandidateRestartsTheConfirmation() {
        var s = AutoRules.decide(ChooserState(), Evidence(100), base, 0).state
        s = AutoRules.decide(s, Evidence(120), base, 600).state       // another candidate: counts from one again
        assertEquals(120, s.pending)
        val o = AutoRules.decide(s, Evidence(100), base, 1200)
        assertNull(o.changedTo)
    }

    @Test fun noEvidenceClearsThePendingCandidate() {
        var s = AutoRules.decide(ChooserState(), Evidence(100), base, 0).state
        s = AutoRules.decide(s, Evidence(null), base, 600).state
        assertEquals(AutoRules.NONE, s.pending)
        assertNull(AutoRules.decide(s, Evidence(100), base, 1200).changedTo)   // starts over
    }

    @Test fun keepingTheStandardIsADecisionButNoChange() {
        val o = AutoRules.decide(ChooserState(), Evidence(base), base, 300)
        assertNull(o.changedTo); assertEquals(AutoRules.Reason.KEEP_STANDARD, o.reason)
        assertEquals(AutoRules.DECIDED, o.state.phase); assertEquals(0, o.state.changes); assertEquals(base, o.state.effective(base))
    }

    @Test fun afterAChangeTheSettingRests() {
        var s = ChooserState()
        s = AutoRules.decide(s, Evidence(100), base, 0).state
        val ch = AutoRules.decide(s, Evidence(100), base, 600)
        s = ch.state; assertEquals(100, ch.changedTo)
        // the evidence now says 120 again and again, but the cooldown holds it
        var words = 600L
        while (words < 600 + AutoRules.COOLDOWN_WORDS - 1) { words += 500; val o = AutoRules.decide(s, Evidence(120), base, minOf(words, 600 + AutoRules.COOLDOWN_WORDS - 1)); assertNull(o.changedTo); s = o.state }
        // after the cooldown two confirmations change it
        s = AutoRules.decide(s, Evidence(120), base, 600 + AutoRules.COOLDOWN_WORDS).state
        val o = AutoRules.decide(s, Evidence(120), base, 600 + AutoRules.COOLDOWN_WORDS + AutoRules.MIN_GAP_WORDS)
        assertEquals(120, o.changedTo)
    }

    @Test fun noisyEvidenceDoesNotFlap() {
        // evidence that alternates between two candidates every window never reaches two in a row: no change in 1,000 windows
        var s = ChooserState(); var words = 0L; var changes = 0
        for (i in 0 until 1000) {
            words += 600
            val o = AutoRules.decide(s, Evidence(if (i % 2 == 0) 100 else 60), base, words)
            if (o.changedTo != null) changes++
            s = o.state
        }
        assertEquals(0, changes)
    }

    @Test fun aSteadySignalChangesOnceAndStays() {
        var s = ChooserState(); var words = 0L; var changes = 0
        for (i in 0 until 200) { words += 600; val o = AutoRules.decide(s, Evidence(100), base, words); if (o.changedTo != null) changes++; s = o.state }
        assertEquals(1, changes)
    }

    @Test fun aSafetyFallbackActsAtOnceEvenInCooldown() {
        var s = AutoRules.decide(AutoRules.decide(ChooserState(), Evidence(100), base, 0).state, Evidence(100), base, 600).state
        val o = AutoRules.decide(s, Evidence(120, urgent = true), base, 700)
        assertEquals(120, o.changedTo); assertEquals(AutoRules.Reason.SAFETY, o.reason)
    }

    @Test fun anotherRuleVersionStartsAgain() {
        val old = ChooserState(AutoRules.DECIDED, 120, 5000, ruleVersion = AutoRules.RULE_VERSION + 1, changes = 3)
        val o = AutoRules.decide(old, Evidence(null), base, 6000)
        assertEquals(AutoRules.LEARNING, o.state.phase); assertEquals(0, o.state.changes)
    }

    @Test fun theUpgradeRuleAStoredValueIsTheirs() {
        assertTrue(AutoRules.isManual(true))
        assertFalse(AutoRules.isManual(false))
    }

    // ---- the proposals

    /** a pool of [total] asked decisions whose cumulative in-time shares at 60, 80, 100 and 120 ms after the Space are the given ones (the rest never in time) */
    private fun pool(total: Int, s60: Double, s80: Double, s100: Double, s120: Double): Pair<IntArray, Int> {
        val h = IntArray(AutoRules.LAG_BOUNDS.size + 1)
        h[0] = (total * s60 * 0.85).toInt(); h[3] = (total * s60).toInt() - h[0]   // by the commit, and up to 60 ms
        h[4] = (total * s80).toInt() - (total * s60).toInt(); h[5] = (total * s100).toInt() - (total * s80).toInt(); h[6] = (total * s120).toInt() - (total * s100).toInt()
        return h to (total - h.sum())
    }

    @Test fun lagBuckets() {
        assertEquals(0, AutoRules.lagBucket(-30f)); assertEquals(0, AutoRules.lagBucket(0f)); assertEquals(1, AutoRules.lagBucket(0.1f)); assertEquals(1, AutoRules.lagBucket(20f))
        assertEquals(4, AutoRules.lagBucket(80f)); assertEquals(6, AutoRules.lagBucket(120f)); assertEquals(7, AutoRules.lagBucket(121f))
    }

    @Test fun waitNeedsAPooledMinimumOfAskedDecisions() {
        val (l, n) = pool(1400, 0.9, 0.95, 0.97, 0.98); assertNull(AutoRules.proposeWait(l, n, 80))
        val (l2, n2) = pool(1500, 0.9, 0.95, 0.97, 0.98); assertEquals(100, AutoRules.proposeWait(l2, n2, 80), "5 points more at 80 than at 60 is a gain from a longer wait only if it is at 80 to 100")
    }

    @Test fun aPhoneWithLittleGainAroundEightyStaysAtEighty() {
        // cumulative in-time shares of four phones: the gain from 60 to 80 is 0.5-1.3 points, from 80 to 100 about 0.3: no move from 80
        for (s in listOf(doubleArrayOf(.87, .875, .88, .88), doubleArrayOf(.89, .90, .90, .90), doubleArrayOf(.955, .965, .97, .975), doubleArrayOf(.90, .905, .907, .908))) {
            val (l, n) = pool(1800, s[0], s[1], s[2], s[3]); assertEquals(80, AutoRules.proposeWait(l, n, 80), s.joinToString())
        }
    }

    @Test fun thereIsNoAbsoluteTarget() {
        // 10 % of the answers never arrive whatever the wait: the old 97 % target made 120 the answer; now only what a longer wait buys counts
        val (l, n) = pool(1800, .8985, .899, .900, .901); assertEquals(60, AutoRules.proposeWait(l, n, 80), "a shorter wait loses nothing here")
    }

    @Test fun aLongerWaitNeedsAPointAndAShorterOneLosesAtMostAQuarterPoint() {
        val (up, nu) = pool(1800, .80, .85, .865, .87); assertEquals(100, AutoRules.proposeWait(up, nu, 80))
        val (down, nd) = pool(1800, .8995, .90, .902, .903); assertEquals(60, AutoRules.proposeWait(down, nd, 80))
        // between the two margins (a gain of half a point either way) nothing moves
        val (mid, nm) = pool(1800, .895, .90, .905, .906); assertEquals(80, AutoRules.proposeWait(mid, nm, 80))
        // one step at a time, never past the ends
        val (big, nb) = pool(1800, .5, .7, .9, .99); assertEquals(100, AutoRules.proposeWait(big, nb, 80)); assertEquals(120, AutoRules.proposeWait(big, nb, 100)); assertEquals(120, AutoRules.proposeWait(big, nb, 120))
        assertEquals(60, AutoRules.proposeWait(down, nd, 60))
    }

    @Test fun aKeepAlsoRestsForTwoThousandWords() {
        var s = AutoRules.decide(ChooserState(), Evidence(base), base, 300).state     // keep the standard: decided
        var words = 300L; var changed = 0
        while (words < 300 + AutoRules.COOLDOWN_WORDS - 600) { words += 500; val o = AutoRules.decide(s, Evidence(100), base, words); if (o.changedTo != null) changed++; s = o.state }
        assertEquals(0, changed, "no change while the keep rests")
    }

    @Test fun halvingKeepsHalfOfThePool() {
        val a = intArrayOf(10, 7, 1); AutoRules.halve(a); assertEquals(listOf(5, 3, 0), a.toList())
    }

    @Test fun theShadowRateHasADeadBand() {
        assertNull(AutoRules.proposeSample(100, 1000, 4))
        assertEquals(4, AutoRules.proposeSample(1400, 1500, 4), "93 % at the default stays")
        assertEquals(8, AutoRules.proposeSample(1350, 1500, 4), "90 % goes to 1 in 8")
        assertEquals(8, AutoRules.proposeSample(1425, 1500, 8), "95 % stays at 1 in 8")
        assertEquals(4, AutoRules.proposeSample(1470, 1500, 8), "98 % goes back to 1 in 4")
        assertEquals(4, AutoRules.proposeSample(1440, 1500, 4), "94 % at the default stays")
    }

    /** a histogram of [n] answers: [fast] of them at the bucket of [fastMs], the rest at [slowMs] (ms upper bounds) */
    private fun hist(n: Int, fast: Double, fastMs: Int, slowMs: Int): IntArray {
        val h = IntArray(AutoRules.ANS_BOUNDS.size + 1); val f = (n * fast).toInt()
        h[AutoRules.ansBucket(fastMs.toFloat())] += f; h[AutoRules.ansBucket(slowMs.toFloat())] += n - f; return h
    }
    private fun arm(inTime: Int, hist: IntArray, cpu: Long = 600_000, words: Long = 600): AutoRules.ArmStats = AutoRules.ArmStats(words, hist.sum(), inTime, cpu, hist)

    @Test fun anArmNeedsEvidence() {
        val h = hist(400, .9, 40, 65)
        assertNull(AutoRules.proposeArm(listOf(arm(360, h), arm(360, h), arm(360, h, words = 100))))
        val h2 = hist(100, .9, 40, 65); assertNull(AutoRules.proposeArm(listOf(arm(90, h2), arm(90, h2), arm(90, h2))))
    }

    @Test fun identicalArmsKeepTheStandard() {
        val h = hist(400, .9, 40, 65); assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(360, h), arm(360, h), arm(360, h))))
    }

    @Test fun aClearlyFasterCheaperArmWins() {
        val base = hist(400, .9, 40, 65); val fast = hist(400, .97, 40, 65)
        assertEquals(AutoRules.ARMS[1].id, AutoRules.proposeArm(listOf(arm(360, base), arm(360, fast), arm(360, base))))
    }

    @Test fun aWinOnTheShareInTimeCountsToo() {
        // the answer times look alike but 94 % are in time against 87.5 %: the tail gain that the old p90 test could not earn
        val h = hist(400, .9, 40, 65)
        assertEquals(AutoRules.ARMS[2].id, AutoRules.proposeArm(listOf(arm(350, h), arm(350, h), arm(376, h))))
    }

    @Test fun aSmallDifferenceIsNotAWin() {
        // 90 % to 93 % within the standard's 90th-percentile time is a gain of 3 points: under the 4 points asked
        val base = hist(400, .9, 40, 65); val slightly = hist(400, .93, 40, 65)
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(360, base), arm(360, slightly), arm(360, base))))
    }

    @Test fun anArmThatCostsMoreProcessorTimeIsRejected() {
        val base = hist(400, .9, 40, 65); val fast = hist(400, .97, 40, 65)
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(360, base), arm(360, fast, cpu = 720_000), arm(360, base))))
    }

    @Test fun anArmThatLosesInTimeShareIsRejected() {
        val base = hist(400, .9, 40, 65); val fast = hist(400, .97, 40, 65)
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(360, base), arm(340, fast), arm(360, base))))
    }

    @Test fun answerTimeBucketsAreFinerNearTheNinetiethPercentile() {
        assertEquals(0, AutoRules.ansBucket(5f)); assertEquals(7, AutoRules.ansBucket(40f)); assertEquals(8, AutoRules.ansBucket(41f)); assertEquals(AutoRules.ANS_BOUNDS.size, AutoRules.ansBucket(500f))
        val h = IntArray(AutoRules.ANS_BOUNDS.size + 1); h[AutoRules.ansBucket(10f)] = 80; h[AutoRules.ansBucket(40f)] = 12; h[AutoRules.ansBucket(70f)] = 8
        assertEquals(40, AutoRules.p90(h)); assertEquals(-1, AutoRules.p90(IntArray(AutoRules.ANS_BOUNDS.size + 1)))
    }

    @Test fun theEvaluationIsPaced() {
        assertTrue(AutoRules.due(-1, 0)); assertFalse(AutoRules.due(100, 120)); assertTrue(AutoRules.due(100, 150)); assertTrue(AutoRules.due(500, 10))   // a counter that restarted
    }
}
