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

    private fun lag(inTimeBy: Map<Int, Int>, never: Int = 0): Pair<IntArray, Int> {
        val h = IntArray(AutoRules.LAG_BOUNDS.size + 1); for ((b, n) in inTimeBy) h[b] = n
        return h to never
    }

    @Test fun lagBuckets() {
        assertEquals(0, AutoRules.lagBucket(-30f)); assertEquals(0, AutoRules.lagBucket(0f)); assertEquals(1, AutoRules.lagBucket(0.1f)); assertEquals(1, AutoRules.lagBucket(20f))
        assertEquals(4, AutoRules.lagBucket(80f)); assertEquals(6, AutoRules.lagBucket(120f)); assertEquals(7, AutoRules.lagBucket(121f))
    }

    @Test fun waitNeedsEnoughAskedDecisions() {
        val (l, n) = lag(mapOf(0 to 100)); assertNull(AutoRules.proposeWait(l, n))
    }

    @Test fun aFastPhoneKeepsTheShortestWait() {
        val (l, n) = lag(mapOf(0 to 300, 1 to 5, 2 to 0, 3 to 0)); assertEquals(60, AutoRules.proposeWait(l, n))
    }

    @Test fun aSlowerPhoneGetsALongerWaitOnlyWhereItBuysSomething() {
        // 90 % by the Space, 5 % within 60 to 80, 3 % within 80 to 100, 2 % never: 60 ms gives 90 %, 80 gives 95 % (+5), 100 gives 98 % (+3): target reached at 100
        val (l, n) = lag(mapOf(0 to 270, 3 to 0, 4 to 15, 5 to 9), never = 6)
        assertEquals(100, AutoRules.proposeWait(l, n))
        // a long tail that buys under half a point per step stops at the first candidate
        val (l2, n2) = lag(mapOf(0 to 280, 4 to 1, 5 to 1, 6 to 1), never = 17)
        assertEquals(60, AutoRules.proposeWait(l2, n2))
    }

    @Test fun theWaitNeverExceedsTheCap() {
        val (l, n) = lag(mapOf(0 to 100, 1 to 50, 2 to 50, 3 to 50, 4 to 50, 5 to 50, 6 to 50)); val w = AutoRules.proposeWait(l, n)!!
        assertTrue(w in 60..120)
    }

    @Test fun theShadowRateFollowsTheInTimeShare() {
        assertNull(AutoRules.proposeSample(10, 100))
        assertEquals(AutoRules.SAMPLE_SLOW, AutoRules.proposeSample(270, 300))
        assertEquals(AutoRules.SAMPLE_DEFAULT, AutoRules.proposeSample(295, 300))
    }

    private fun arm(words: Long = 600, asked: Int = 300, inTime: Int = 290, cpu: Long = 600_000, bucket: Int = 3, n: Int = 300): AutoRules.ArmStats =
        AutoRules.ArmStats(words, asked, inTime, cpu, IntArray(AutoRules.ANS_BOUNDS.size + 1).also { it[bucket] = n })

    @Test fun anArmNeedsEvidence() {
        assertNull(AutoRules.proposeArm(listOf(arm(), arm(), arm(words = 100))))
    }

    @Test fun theStandardStaysWithoutAClearWin() {
        // challenger: same p90 -> stays standard
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(), arm(), arm())))
        // challenger 1: p90 better but 10 % more processor time per word -> rejected
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(bucket = 4), arm(bucket = 2, cpu = 660_000), arm(bucket = 4))))
    }

    @Test fun aFasterCheaperArmWins() {
        // standard p90 50 ms (bucket 4), the fast-cores arm 30 ms (bucket 2) at the same CPU and in-time share
        assertEquals(AutoRules.ARMS[1].id, AutoRules.proposeArm(listOf(arm(bucket = 4), arm(bucket = 2), arm(bucket = 4))))
    }

    @Test fun anArmThatLosesInTimeShareIsRejected() {
        assertEquals(AutoRules.ARMS[0].id, AutoRules.proposeArm(listOf(arm(bucket = 4, inTime = 290), arm(bucket = 2, inTime = 270), arm(bucket = 4))))
    }

    @Test fun p90ReadsTheBucket() {
        val h = IntArray(AutoRules.ANS_BOUNDS.size + 1); h[0] = 80; h[3] = 10; h[5] = 10
        assertEquals(40, AutoRules.p90(h))        // 90 of 100 by bucket 3 (40 ms)
        assertEquals(-1, AutoRules.p90(IntArray(11)))
    }

    @Test fun theEvaluationIsPaced() {
        assertTrue(AutoRules.due(-1, 0)); assertFalse(AutoRules.due(100, 120)); assertTrue(AutoRules.due(100, 150)); assertTrue(AutoRules.due(500, 10))   // a counter that restarted
    }
}
