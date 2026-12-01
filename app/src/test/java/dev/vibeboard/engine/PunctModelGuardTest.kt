// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.TapMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Comma and period odds from the language model" (docs/engine-decoder.md section 134; [KeyPriors.punctModel], off by default): the release guards of the switch.
 * At rest, without a model's word-end odds in the prior (no model installed, no answer yet, the answer late), turning the switch on changes no decision at any point;
 * with odds, only marks gain, and only where the model is sure.
 */
class PunctModelGuardTest {
    private val comma = ','.code; private val period = '.'.code
    private val modes = listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)

    private inline fun <T> withSwitch(on: Boolean, body: () -> T): T {
        // the model switch is measured on its own: "Comma and period can grow when likely" (0.3.2-dev32) is off here, so that the model's allowance is the only lead of a mark
        val old = KeyPriors.punctModel; val oldLead = KeyPriors.punctContextLead
        KeyPriors.punctModel = on; KeyPriors.punctContextLead = false
        try { return body() } finally { KeyPriors.punctModel = old; KeyPriors.punctContextLead = oldLead }
    }

    private fun points(): List<DoubleArray> {
        val g = AtRest.geo
        val top = g.keys.minOf { it.cy - it.h / 2 }; val bot = g.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < g.widthPx) { out.add(doubleArrayOf(x, y)); x += 5.0 }; y += 5.0 }
        return out
    }

    private fun field(mode: TapMode, tail: Boolean, on: Boolean, prior: KeyPrior): TapField = withSwitch(on) {
        val c = AtRest.Config(mode, tail, AtRest.shippedGamma(mode, tail))
        val p = c.params()!!
        assertEquals(on && p.punctByTouch, p.markLead > 0.0, "the allowance is the switch's alone: mode $mode")
        KeyPriors.buildFieldWith(c.layout.geo, c.touch ?: c.layout.touch, AtRest.offsets(c.offsets), prior, p)
    }

    @Test fun theSwitchIsOffByDefaultAndOffMeansNoAllowance() {
        assertFalse(KeyPriors.DEFAULT_PUNCT_MODEL)
        assertFalse(KeyPriors.punctModel)
        for (m in modes) for (tail in listOf(false, true)) {
            val p = AtRest.Config(m, tail, AtRest.shippedGamma(m, tail)).params()!!
            assertEquals(0.0, p.markLead, "no allowance with the switch off: $m")
            assertEquals(0, KeyPriors.switchBits() and 8)
        }
        withSwitch(true) { assertEquals(KeyPriors.punctByTouch, (KeyPriors.switchBits() and 8) != 0) }
    }

    @Test fun atRestWithoutAModelTheSwitchChangesNothing() {
        val pts = points(); var compared = 0
        for (m in modes) for (tail in listOf(false, true)) for (x in AtRest.CONTEXTS) {
            val prior = AtRest.prior(x)
            assertFalse(prior.modelMarks, "the bundled prior carries no model odds")
            val off = field(m, tail, false, prior); val on = field(m, tail, true, prior)
            for (p in pts) { val s = AtRest.geo.printedKey(p[0], p[1]).code; compared++; assertEquals(off.decide(p[0], p[1], s), on.decide(p[0], p[1], s), "$m tail $tail ${x.name} at ${p[0]},${p[1]}") }
        }
        println("PUNCTMODEL at rest without odds: $compared decisions, 0 differ")
    }

    @Test fun withTheModelsOddsOnlyMarksGainAndOnlyWhereItIsSure() {
        val pts = points(); var gained = 0
        val sureComma = doubleArrayOf(0.93, 0.001, 0.06); val unsure = doubleArrayOf(0.3, 0.1, 0.55)
        for (m in modes) for (tail in listOf(false, true)) {
            val base = AtRest.prior(AtRest.AFTER_WORD)
            for (odds in listOf(sureComma, unsure)) {
                val prior = PunctuationPrior.applyWordEnd(base, odds)
                assertTrue(prior.modelMarks)
                val off = field(m, tail, false, prior); val on = field(m, tail, true, prior)
                for (p in pts) {
                    val s = AtRest.geo.printedKey(p[0], p[1]).code
                    val a = off.decide(p[0], p[1], s); val b = on.decide(p[0], p[1], s)
                    if (odds === unsure) assertEquals(a, b, "an unsure model gives no lead: $m at ${p[0]},${p[1]}")
                    else if (a != b) { gained++; assertEquals(comma, b, "only the sure mark gains: $m at ${p[0]},${p[1]}") }
                }
            }
        }
        assertTrue(gained > 0, "a sure comma gains some taps")
        println("PUNCTMODEL a sure comma gains $gained of the points over all modes")
    }

    @Test fun theOddsPutInPlaceKeepTheMassOfTheThreeKeys() {
        val base = AtRest.prior(AtRest.AFTER_WORD)
        val own = base.prob(comma) + base.prob(period) + base.prob(KeyPrior.SPACE)
        val q = PunctuationPrior.applyWordEnd(base, doubleArrayOf(0.5, 0.25, 0.25))
        assertEquals(own, q.prob(comma) + q.prob(period) + q.prob(KeyPrior.SPACE), 1e-9)
        assertEquals(0.5 * own, q.prob(comma), 1e-9)
        assertTrue(base === PunctuationPrior.applyWordEnd(base, doubleArrayOf(0.0, 0.0, 0.0)), "no mass: the prior itself")
    }
}
