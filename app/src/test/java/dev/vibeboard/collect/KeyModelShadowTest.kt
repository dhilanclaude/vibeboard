// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.KeyTargetShadow
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The model-mixed key-target shadow's counters (mode "mix"/"mixon", availability per word). Snapshots without candidates make the rule return each tap's
 * static key, so the counts are known in advance; the decision itself is the engine's (ModelKeyPriorTest, KeyVizTest). Synthetic taps only.
 */
class KeyModelShadowTest {
    private class Fake : KeyTargetHook {
        val jobs = ArrayList<KeyTargetJob>()
        override fun capture(typed: String): Any? = null
        override fun evaluate(job: KeyTargetJob) { jobs.add(job) }
    }
    private val g = KeyboardGeometry.standard()
    private val tm = TouchModel.simple(g, 0.25)
    private val ng = KeyPrior.flat(KeyPriorParams())
    private val other = KeyPrior.flat(KeyPriorParams(flatEnd = 0.3))
    /** [model]: null = no table for the word; [live]: the switch */
    private fun snap(model: KeyPrior?, live: Boolean = false) =
        KeyPriors.Snapshot(1, "s", if (live && model != null) model else ng, tm, g, ng, model, live, IntArray(0))

    private fun job(r: Rig, typed: String, final: String): KeyTargetJob {
        val f = Fake(); r.c.keyTargets = f
        r.word(typed, final); r.c.flush()
        return f.jobs.single()
    }

    @Test fun theMixedRuleIsCountedBesideModeOnWithItsAvailability() {
        val r = Rig()
        val j = job(r, "hrllo", "hello")
        // every tap had the model's table; the slipped r: the static rule (= what b returns here) had e, the prior changed it to r
        for (t in j.taps) { t.priorState = KeyPriors.READY_SAME; t.priorSnap = snap(other) }
        j.taps[1].priorState = KeyPriors.READY_CHANGED; j.taps[1].staticCode = 'e'.code
        KeyTargetShadow.modelShadowForTest(j, KeyTargetTally.staticCodes(j))
        assertEquals(1L, r.counter("keymodel.words")); assertEquals(5L, r.counter("keymodel.taps")); assertEquals(5L, r.counter("keymodel.taps_model"))
        assertEquals(1L, r.counter("keymodel.words_all")); assertEquals(1L, r.counter("keymodel.first_model"))
        assertEquals(1L, r.counter("keyshadow.mix.words"))
        assertEquals(5L, r.counter("keyshadow.mix.auto.edge.taps"))
        assertEquals(1L, r.counter("keyshadow.mix.auto.edge.a_wrong_only"))
        assertEquals(0L, r.counter("keyshadow.mix.auto.edge.b_wrong_only"))
        assertEquals(1L, r.counter("keyshadow.mix.auto.edge.differ"))
        assertEquals(0L, r.counter("keyshadow.mix.check_differ"))
    }

    @Test fun aTapWhereTheCommaOrPeriodTakesPartCountsInItsOwnZone() {
        val r = Rig()
        val j = job(r, "hello", "hello")
        for (t in j.taps) { t.priorState = KeyPriors.READY_SAME; t.priorSnap = snap(other) }
        // the last tap: the static rule had the period there (the prior changed it to o): b = the period, wrong, in zone punct
        j.taps[4].priorState = KeyPriors.READY_CHANGED; j.taps[4].staticCode = '.'.code
        KeyTargetShadow.modelShadowForTest(j, KeyTargetTally.staticCodes(j))
        assertEquals(1L, r.counter("keyshadow.mix.plain.punct.taps"))
        assertEquals(1L, r.counter("keyshadow.mix.plain.punct.b_wrong_only"))
        assertEquals(4L, r.counter("keyshadow.mix.plain.edge.taps"))
        // mode on is unchanged: no punct zone there
        KeyTargetTally.count(j, KeyTargetTally.staticCodes(j), KeyTargetTally.MODE_ON)
        assertEquals(0L, r.counter("keyshadow.on.plain.punct.taps"))
    }

    @Test fun tapsWithoutATableAreLeftOutAndTheWordCountsAsPartial() {
        val r = Rig()
        val j = job(r, "hello", "hello")
        for ((i, t) in j.taps.withIndex()) { t.priorState = KeyPriors.READY_SAME; t.priorSnap = if (i < 2) snap(null) else snap(other) }
        KeyTargetShadow.modelShadowForTest(j, KeyTargetTally.staticCodes(j))
        assertEquals(3L, r.counter("keymodel.taps_model")); assertEquals(1L, r.counter("keymodel.words_some")); assertEquals(0L, r.counter("keymodel.first_model"))
        assertEquals(3L, r.counter("keyshadow.mix.plain.edge.taps"))
    }

    @Test fun noTableAtAllCountsTheWordOnly() {
        val r = Rig()
        val j = job(r, "hello", "hello")
        for (t in j.taps) { t.priorState = KeyPriors.NOT_READY; t.priorSnap = null }
        KeyTargetShadow.modelShadowForTest(j, KeyTargetTally.staticCodes(j))
        assertEquals(1L, r.counter("keymodel.words_none")); assertEquals(0L, r.counter("keyshadow.mix.words"))
    }

    @Test fun withTheSwitchOnTheModeIsMixonAndTheCheckCatchesADecisionThatShouldHaveBeenTheSame() {
        val r = Rig()
        val j = job(r, "hrllo", "hello")
        for (t in j.taps) { t.priorState = KeyPriors.READY_SAME; t.priorSnap = snap(other, live = true) }
        KeyTargetShadow.modelShadowForTest(j, KeyTargetTally.staticCodes(j))
        assertEquals(1L, r.counter("keyshadow.mixon.words")); assertEquals(0L, r.counter("keyshadow.mix.words"))
        // a table with nothing for the letters (the mixed prior IS the n-gram's) and yet another key: the check counts it
        val r2 = Rig()
        val j2 = job(r2, "hrllo", "hello")
        for (t in j2.taps) { t.priorState = KeyPriors.READY_SAME; t.priorSnap = snap(ng) }
        j2.taps[1].priorState = KeyPriors.READY_CHANGED; j2.taps[1].staticCode = 'e'.code
        KeyTargetShadow.modelShadowForTest(j2, KeyTargetTally.staticCodes(j2))
        assertEquals(1L, r2.counter("keyshadow.mix.check_differ"))
    }
}
