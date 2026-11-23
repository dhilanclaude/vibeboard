// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.shadow.AdaptiveWait.Kind
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rule of the adaptive commit wait (AdaptiveWait), on synthetic answer times. The clock-driven path through CascadeLive is in LlmFastGlueTest. */
class AdaptiveWaitTest {
    private fun of(vararg answered: Float) = AdaptiveWait().apply { answered.forEach { answered(it) } }

    @Test fun withoutHistoryTheWholeBudgetIsWaited() {
        val w = of(3000f, 3000f, 3000f)   // fewer than MIN_SAMPLES requests seen
        val p = w.plan(0f, 40)
        assertEquals(Kind.NO_HISTORY, p.kind); assertEquals(40L, p.waitMs)
    }

    @Test fun aDeviceWhoseAnswersComeSecondsLaterIsNotWaitedFor() {
        val p = of(2500f, 3000f, 2800f, 3500f, 2900f).plan(60f, 40)
        assertEquals(Kind.SKIP, p.kind); assertEquals(0L, p.waitMs); assertEquals(5, p.misses)
    }

    @Test fun requestsThatEndedWithoutAnAnswerCountAsLateOnlyWhenTheyOutlivedTheWait() {
        val w = AdaptiveWait()
        repeat(5) { w.noAnswer(400f) }      // replaced by the next word after 400 ms: the answer would have taken longer than that
        assertEquals(Kind.SKIP, w.plan(50f, 40).kind)
        val v = AdaptiveWait()
        repeat(5) { v.noAnswer(70f) }       // replaced after 70 ms: says nothing about a window that ends at 90 ms
        assertEquals(Kind.GRACE, v.plan(50f, 40).kind)
        assertEquals(10L, v.plan(50f, 40).waitMs)
    }

    @Test fun manyShortUnansweredRequestsDoNotCrowdOutTheAnswerTimes() {
        // a slow device: every key's request replaces the waiting one ~150 ms later, and the one that runs answers after ~3 s
        val w = of(3000f, 3100f, 2900f)
        repeat(40) { w.noAnswer(150f) }
        val p = w.plan(150f, 40)
        assertEquals(Kind.SKIP, p.kind); assertEquals(3, p.misses)
    }

    @Test fun aFastDeviceWaitsOnlyUntilTheAnswerIsDue() {
        val w = of(60f, 70f, 80f, 65f)
        val p = w.plan(50f, 40)             // all four would arrive within 50..90 ms: wait until 80 + 4
        assertEquals(Kind.WAIT, p.kind); assertEquals(34L, p.waitMs)
        val q = w.plan(30f, 40)             // three of four within 30..70: wait until 70 + 4, capped at the budget
        assertEquals(Kind.WAIT, q.kind); assertEquals(40L, q.waitMs)
    }

    @Test fun answersThatCameSoonerThanThisRequestHasWaitedSayNothing() {
        val p = of(10f, 12f, 15f, 11f).plan(50f, 40)   // this request is slower than every recent one: a short grace only
        assertEquals(Kind.GRACE, p.kind); assertEquals(AdaptiveWait.GRACE_MS, p.waitMs)
    }

    @Test fun oneHitInSixIsNotEnough() {
        assertEquals(Kind.SKIP, of(60f, 3000f, 3000f, 3000f, 3000f, 3000f).plan(40f, 40).kind)
        assertEquals(Kind.WAIT, of(60f, 3000f, 3000f, 3000f).plan(40f, 40).kind)   // one in four: 25 % >= 20 %
    }

    @Test fun theRuleFollowsTheDeviceBothWays() {
        val w = of(3000f, 3000f, 3000f, 3000f)
        assertEquals(Kind.SKIP, w.plan(20f, 40).kind)
        repeat(AdaptiveWait.SIZE) { w.answered(30f) }
        assertEquals(Kind.WAIT, w.plan(20f, 40).kind)
        repeat(AdaptiveWait.SIZE) { w.answered(5000f) }
        assertEquals(Kind.SKIP, w.plan(20f, 40).kind)
    }

    @Test fun theWaitIsNeverLongerThanTheBudgetAndZeroBudgetMeansNoWait() {
        val r = Random(7)
        repeat(2000) {
            val w = AdaptiveWait()
            repeat(r.nextInt(0, 20)) { if (r.nextBoolean()) w.answered(r.nextFloat() * 200f) else w.noAnswer(r.nextFloat() * 400f) }
            val max = r.nextLong(0, 80)
            val p = w.plan(r.nextFloat() * 100f, max)
            assertTrue(p.waitMs in 0..max, "wait ${p.waitMs} budget $max")
            assertEquals(p.kind == Kind.SKIP, p.waitMs == 0L)
        }
    }
}
