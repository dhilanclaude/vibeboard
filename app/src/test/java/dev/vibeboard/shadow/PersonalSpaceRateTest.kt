// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CounterKey
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.learn.MissedSpaceRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The personal missed-space rate from a store's counters: evidence types, exposure, decay by week, the default switch (the learner itself: engine MissedSpaceRateTest). */
class PersonalSpaceRateTest {
    private val week = 202650 // ISO week 50 of 2026
    private fun store(vararg c: Triple<Int, String, Long>) = StatsStore().also { s -> for ((w, n, v) in c) s.counters[CounterKey(w, n)] = v }
    private val now = 1_797_000_000_000L // 2026-12-11

    @Test fun switchIsOffByDefault() {
        assertFalse(PersonalSpaceRate.DEFAULT)
        assertFalse(PersonalSpaceRate.enabled)
    }

    @Test fun emptyStoreIsThePrior() {
        assertEquals(MissedSpaceRate.PRIOR, PersonalSpaceRate.rateOf(StatsStore(), now), 1e-12)
    }

    @Test fun handFixesRaiseTheRateAndUndoneSplitsLowerIt() {
        val base = store(Triple(week, "words.exact", 5000L), Triple(week, "spacemiss.hand_glued", 40L))
        val high = PersonalSpaceRate.rateOf(base, now)
        assertTrue("rate $high", high > 0.004)
        val withUndone = store(Triple(week, "words.exact", 5000L), Triple(week, "spacemiss.hand_glued", 40L),
            Triple(week, "spacefix.decoder_split", 30L), Triple(week, "spacefix.restored", 25L))
        assertTrue(PersonalSpaceRate.rateOf(withUndone, now) < high)
    }

    @Test fun stripPicksCountLikeHandFixes() {
        val a = PersonalSpaceRate.rateOf(store(Triple(week, "words.exact", 5000L), Triple(week, "spacemiss.hand_glued", 20L)), now)
        val b = PersonalSpaceRate.rateOf(store(Triple(week, "words.exact", 5000L), Triple(week, PersonalSpaceRate.C_STRIP, 20L)), now)
        assertEquals(a, b, 1e-12)
    }

    @Test fun oldWeeksFadeAndTheOlderBucketIsOld() {
        val fresh = PersonalSpaceRate.evidence(store(Triple(week, "spacemiss.hand_glued", 100L)), week)
        val year = PersonalSpaceRate.evidence(store(Triple(202550, "spacemiss.hand_glued", 100L)), week)
        val older = PersonalSpaceRate.evidence(store(Triple(StatsStore.OLDER_WEEK, "spacemiss.hand_glued", 100L)), week)
        assertEquals(100.0, fresh.hand, 1e-9)
        assertEquals(25.0, year.hand, 0.5) // 52 weeks = two half-lives
        assertEquals(100 * MissedSpaceRate.decay(MissedSpaceRate.OLDER_AGE_WEEKS), older.hand, 1e-9)
    }

    @Test fun exposureIsTheWordsCounters() {
        val e = PersonalSpaceRate.evidence(store(Triple(week, "words.exact", 900L), Triple(week, "words.sub1", 100L), Triple(week, "backspaces", 7L)), week)
        assertEquals(1000.0, e.boundaries, 1e-9)
    }

    /** the decoder's price of an omitted space and its run pass for a typist whose personal rate is [rate] (the switch [on]); the setting is restored */
    private fun paramsFor(rate: Double, on: Boolean, eager: Boolean = true): dev.vibeboard.engine.decode.DecoderParams {
        val kg = dev.vibeboard.engine.decode.KeyboardGeometry.standard()
        val touch = ShadowTouchModel(dev.vibeboard.engine.decode.TouchModel.simple(kg, 0.25), false, dev.vibeboard.engine.decode.MoveModel(), 0.0, now, rate)
        val p = dev.vibeboard.engine.decode.LiveParams.decoderParams(ngram = true, eagerSplit = eager)
        val was = PersonalSpaceRate.enabled
        PersonalSpaceRate.enabled = on
        try { PersonalSpaceRate.apply(p, touch) } finally { PersonalSpaceRate.enabled = was }
        return p
    }

    @Test fun theRunPassForEveryoneReadsFourWordsOrMore() {
        val p = paramsFor(0.03, false)   // the switch off: the constant, whatever the typist's counters say
        assertEquals(MissedSpaceRate.PRIOR, p.pOmitSpace, 1e-12)
        assertEquals(5, p.runGaps); assertEquals(3, p.runMinGaps); assertEquals(0.02, p.runPOmit!!, 1e-12)
    }

    @Test fun theRunPassReadsThreeWordsOnlyWithTheSwitchOnAndAHighRate() {
        assertEquals(3, paramsFor(0.003, true).runMinGaps)
        val p = paramsFor(0.013, true)
        assertEquals(0.013, p.pOmitSpace, 1e-12)
        assertEquals(2, p.runMinGaps); assertEquals(8, p.runMinTaps); assertEquals(0.065, p.runPOmit!!, 1e-12)
        assertEquals(0.1, paramsFor(0.02, true).runPOmit!!, 1e-12)
    }

    @Test fun noRunPassWithoutTheRunTogetherSetting() {
        assertEquals(0, paramsFor(0.02, true, eager = false).runGaps)
        assertEquals(0, paramsFor(0.001, false, eager = false).runGaps)
    }

    @Test fun onPickCountsOnlySplitsOfTheTypedLetters() {
        // no collector in a unit test: the call must be a harmless no-op, never throw
        PersonalSpaceRate.onPick("justate", "just ate")
        PersonalSpaceRate.onPick("justate", "just eat")
        PersonalSpaceRate.onPick(null, "a b")
        PersonalSpaceRate.onRestore("justate")
    }
}
