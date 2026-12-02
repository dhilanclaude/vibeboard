// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Comma and period odds from the language model" (docs/engine-decoder.md sections 134 and "The base-rate rule for comma and period odds"; [KeyPriors.punctModel], off by default): the release
 * guards of the switch. With it off nothing is in play; with it on and no context (no key prior) nothing changes; with a context the rule moves only the border between the space bar and the marks
 * (the bar never takes a point of a mark's printed cell, letters and function keys are decided as before), the model's odds or the bundled ones alike.
 */
class PunctModelGuardTest {
    private val comma = ','.code; private val period = '.'.code; private val space = KeyPrior.SPACE
    private val modes = listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)
    private fun inGroup(c: Int) = c == comma || c == period || c == space

    private inline fun <T> withSwitch(on: Boolean, body: () -> T): T {
        val old = KeyPriors.punctModel
        KeyPriors.punctModel = on
        try { return body() } finally { KeyPriors.punctModel = old }
    }

    private fun points(): List<DoubleArray> {
        val g = AtRest.geo
        val top = g.keys.minOf { it.cy - it.h / 2 }; val bot = g.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < g.widthPx) { out.add(doubleArrayOf(x, y)); x += 5.0 }; y += 5.0 }
        return out
    }

    private fun field(mode: TapMode, tail: Boolean, on: Boolean, prior: KeyPrior?): TapField = withSwitch(on) {
        val c = AtRest.Config(mode, tail, AtRest.shippedGamma(mode, tail))
        val p = c.params()!!
        assertEquals(on && p.punctByTouch, p.groupLead > 0.0 && p.markLead > 0.0, "the leads are the switch's alone: mode $mode")
        KeyPriors.buildFieldWith(c.layout.geo, c.touch ?: c.layout.touch, AtRest.offsets(c.offsets), prior, p)
    }

    @Test fun theSwitchIsOffByDefaultAndOffMeansNoLead() {
        assertFalse(KeyPriors.DEFAULT_PUNCT_MODEL)
        assertFalse(KeyPriors.punctModel)
        for (m in modes) for (tail in listOf(false, true)) {
            val p = dev.vibeboard.engine.AtRest.Config(m, tail, AtRest.shippedGamma(m, tail)).params()!!
            assertEquals(0.0, p.markLead, "no allowance with the switch off: $m")
            assertEquals(0.0, p.groupLead, "no base-rate lead with the switch off: $m")
            assertEquals(0, KeyPriors.switchBits() and 8)
        }
        withSwitch(true) {
            assertEquals(KeyPriors.punctByTouch, (KeyPriors.switchBits() and 8) != 0)
            assertEquals(KeyPriors.GROUP_LEAD, AtRest.Config(TapMode.BALANCED, false, 1.0).params()!!.groupLead)
        }
    }

    @Test fun withNoContextTheSwitchChangesNothing() {
        val pts = points(); var compared = 0
        for (m in modes) for (tail in listOf(false, true)) {
            val off = field(m, tail, false, null); val on = field(m, tail, true, null)
            for (p in pts) { val s = AtRest.geo.printedKey(p[0], p[1]).code; compared++; assertEquals(off.decide(p[0], p[1], s), on.decide(p[0], p[1], s), "$m tail $tail no context at ${p[0]},${p[1]}") }
        }
        println("PUNCTMODEL without a context: $compared decisions, 0 differ")
    }

    @Test fun withAContextTheSwitchOnlyMovesTheBorderBetweenTheBarAndTheMarksAndTheBarNeverEntersThem() {
        val pts = points(); var compared = 0; var moved = 0; var outside = 0; var barInMark = 0
        val g = AtRest.geo
        for (m in modes) for (tail in listOf(false, true)) for (x in AtRest.CONTEXTS) for (odds in listOf(null, doubleArrayOf(0.93, 0.001, 0.06), doubleArrayOf(0.02, 0.02, 0.9))) {
            val base = AtRest.prior(x)
            val prior = if (odds == null) base else PunctuationPrior.applyWordEnd(base, odds)
            val off = field(m, tail, false, prior); val on = field(m, tail, true, prior)
            for (p in pts) {
                val s = g.printedKey(p[0], p[1]).code; compared++
                val a = off.decide(p[0], p[1], s); val b = on.decide(p[0], p[1], s)
                if (a != b) { moved++; if (!inGroup(a) || !inGroup(b)) outside++ }
                if (b == space) for (mk in listOf(comma, period)) { val k = g.byCode[mk]!!; if (Math.abs(p[0] - k.cx) <= k.w / 2 && Math.abs(p[1] - k.cy) <= k.h / 2) barInMark++ }
            }
        }
        println("PUNCTMODEL with a context: $compared decisions, $moved moved, $outside of them leave or enter the group; bar inside a mark's cell: $barInMark")
        assertTrue(moved > 0, "the rule moves some borders")
        assertEquals(0, outside, "no key outside the group changes")
        assertEquals(0, barInMark, "the bar never takes a point of a mark's printed cell")
    }

    @Test fun withTheModelsOddsASureMarkGainsOnlyFromTheBar() {
        val pts = points(); var gained = 0
        val sureComma = doubleArrayOf(0.93, 0.001, 0.06)
        for (m in modes) for (tail in listOf(false, true)) {
            val prior = PunctuationPrior.applyWordEnd(AtRest.prior(AtRest.AFTER_WORD), sureComma)
            assertTrue(prior.modelMarks)
            val off = field(m, tail, false, prior); val on = field(m, tail, true, prior)
            for (p in pts) {
                val s = AtRest.geo.printedKey(p[0], p[1]).code
                val a = off.decide(p[0], p[1], s); val b = on.decide(p[0], p[1], s)
                if (a != b) { gained++; assertEquals(space, a, "only the bar loses: $m at ${p[0]},${p[1]}"); assertTrue(b == comma || b == period, "only a mark gains: $m at ${p[0]},${p[1]}") }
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
