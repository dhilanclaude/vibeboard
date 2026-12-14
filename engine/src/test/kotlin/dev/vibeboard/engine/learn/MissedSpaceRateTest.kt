// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import dev.vibeboard.engine.learn.MissedSpaceRate.Evidence
import dev.vibeboard.engine.learn.MissedSpaceRate.Reading
import dev.vibeboard.engine.learn.MissedSpaceRate.Verdict
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MissedSpaceRateTest {
    private val prior = MissedSpaceRate.PRIOR

    @Test fun noEvidenceIsThePrior() {
        assertEquals(prior, MissedSpaceRate.rate(Evidence()), 1e-12)
    }

    @Test fun fewObservationsStayNearThePrior() {
        // 3 hand fixes in 100 words would be 3 %: shrinkage keeps it close to the prior
        val r = MissedSpaceRate.rate(Evidence(hand = 3.0, boundaries = 100.0))
        assertTrue(r < 0.003, "rate $r")
        assertTrue(r > prior)
    }

    @Test fun manyObservationsApproachTheRate() {
        val r = MissedSpaceRate.rate(Evidence(hand = 300.0, boundaries = 10000.0))
        assertTrue(abs(r - 0.0233) < 0.002, "rate $r") // (3 + 300) / 13000
    }

    @Test fun capAndFloor() {
        assertEquals(MissedSpaceRate.MAX, MissedSpaceRate.rate(Evidence(hand = 5000.0, boundaries = 100.0)), 1e-12)
        assertEquals(MissedSpaceRate.MIN, MissedSpaceRate.rate(Evidence(boundaries = 1e6)), 1e-12)
    }

    @Test fun neverDroppingMovesBelowThePriorSlowly() {
        val a = MissedSpaceRate.rate(Evidence(boundaries = 1000.0))
        val b = MissedSpaceRate.rate(Evidence(boundaries = 20000.0))
        assertTrue(a < prior && a > b && b >= MissedSpaceRate.MIN)
    }

    @Test fun evidenceTypesWeigh() {
        val hand = MissedSpaceRate.rate(Evidence(hand = 20.0, boundaries = 5000.0))
        val strip = MissedSpaceRate.rate(Evidence(strip = 20.0, boundaries = 5000.0))
        val auto = MissedSpaceRate.rate(Evidence(auto = 20.0, boundaries = 5000.0))
        assertEquals(hand, strip, 1e-12)
        assertTrue(auto < hand && auto > prior * 0.9)
    }

    @Test fun undoneSplitsAreEvidenceAgainstAndNeverGoBelowZero() {
        val kept = MissedSpaceRate.rate(Evidence(hand = 10.0, auto = 40.0, boundaries = 5000.0))
        val undone = MissedSpaceRate.rate(Evidence(hand = 10.0, auto = 40.0, undone = 10.0, boundaries = 5000.0))
        assertTrue(undone < kept)
        val all = Evidence(auto = 5.0, undone = 50.0, boundaries = 5000.0)
        assertEquals(0.0, all.net, 0.0)
        assertTrue(MissedSpaceRate.rate(all) < prior)
    }

    @Test fun decayHalvesAtTheHalfLife() {
        assertEquals(1.0, MissedSpaceRate.decay(0), 1e-12)
        assertEquals(0.5, MissedSpaceRate.decay(MissedSpaceRate.HALF_LIFE_WEEKS.toInt()), 1e-9)
        assertTrue(MissedSpaceRate.decay(52) < 0.3)
        // old evidence fades: the same events a year ago give a rate nearer the prior than the same events now
        val now = Evidence(); now.add(Evidence(hand = 40.0, boundaries = 6000.0), MissedSpaceRate.decay(0))
        val old = Evidence(); old.add(Evidence(hand = 40.0, boundaries = 6000.0), MissedSpaceRate.decay(52))
        assertTrue(MissedSpaceRate.rate(old) < MissedSpaceRate.rate(now))
    }

    @Test fun deltaIsPositiveForHigherRatesAndScalesWithOmissions() {
        val d1 = MissedSpaceRate.deltaNats(1, 0.01, 1.6)
        assertEquals(1.6 * ln(10.0), d1, 1e-9)
        assertEquals(2 * d1, MissedSpaceRate.deltaNats(2, 0.01, 1.6), 1e-9)
        assertTrue(MissedSpaceRate.deltaNats(1, 0.0005, 1.6) < 0)
    }

    @Test fun verdictGainAndLost() {
        val lit = 0.0
        // a split 2 nats short of its margin (needed 2, lead -0.5... score -0.5 needs 2): a rate of 1 % adds 3.7 nats
        val h = Reading(score = 0.5, omitted = 1, needed = 2.0)
        assertEquals(Verdict.GAIN, MissedSpaceRate.verdict(lit, null, listOf(h), Double.NEGATIVE_INFINITY, 0.01, 1.6))
        // another one-word reading is better than the split even with the extra: no gain
        assertEquals(Verdict.NONE, MissedSpaceRate.verdict(lit, null, listOf(h), 5.0, 0.01, 1.6))
        // too far short
        assertEquals(Verdict.NONE, MissedSpaceRate.verdict(lit, null, listOf(Reading(-5.0, 1, 2.0)), Double.NEGATIVE_INFINITY, 0.01, 1.6))
        // a made split (lead 2.5 over its margin 2) is lost at a rate of 0.04 % (-1.4 nats x 1 = ... needs 0.6)
        val made = Reading(score = 2.2, omitted = 1, needed = 2.0)
        assertEquals(Verdict.LOST, MissedSpaceRate.verdict(lit, made, emptyList(), Double.NEGATIVE_INFINITY, MissedSpaceRate.MIN, 1.6))
        // a made split by tapped boundaries only is unaffected; the prior itself changes nothing
        assertEquals(Verdict.NONE, MissedSpaceRate.verdict(lit, Reading(2.2, 0, 2.0), emptyList(), Double.NEGATIVE_INFINITY, MissedSpaceRate.MIN, 1.6))
        assertEquals(Verdict.NONE, MissedSpaceRate.verdict(lit, made, emptyList(), Double.NEGATIVE_INFINITY, prior, 1.6))
    }
}
