// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.settings.DefaultGenerations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Comma and period can grow when likely" (docs/engine-decoder.md, section "Comma and period can grow when likely"; [KeyPriors.punctContextLead], on by default, a correction of
 * defaults generation 6): the switch, its effect on the parameters of the modes and the release guards: with no context the switch changes nothing, with context only the marks gain.
 */
class PunctContextLeadGuardTest {
    private val comma = ','.code; private val period = '.'.code
    private val modes = listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)

    private inline fun <T> withSwitch(on: Boolean, body: () -> T): T {
        val old = KeyPriors.punctContextLead
        KeyPriors.punctContextLead = on
        try { return body() } finally { KeyPriors.punctContextLead = old }
    }

    private fun points(): List<DoubleArray> {
        val g = AtRest.geo
        val top = g.keys.minOf { it.cy - it.h / 2 }; val bot = g.keys.maxOf { it.cy + it.h / 2 } - 1.0
        val out = ArrayList<DoubleArray>()
        var y = top
        while (y < bot) { var x = 1.0; while (x < g.widthPx) { out.add(doubleArrayOf(x, y)); x += 5.0 }; y += 5.0 }
        return out
    }

    private fun field(mode: TapMode, tail: Boolean, on: Boolean, x: AtRest.Ctx?): TapField = withSwitch(on) {
        val c = AtRest.Config(mode, tail, AtRest.shippedGamma(mode, tail))
        val p = c.params()!!
        assertEquals(if (on && p.punctByTouch) TapFieldParams.MARK_ALLOWANCE else 0.0, p.markAllowance, "the allowance is the switch's: mode $mode")
        KeyPriors.buildFieldWith(c.layout.geo, c.touch ?: c.layout.touch, AtRest.offsets(c.offsets), if (x == null) null else AtRest.prior(x), p)
    }

    @Test fun theSwitchIsOnByDefaultAFollowedCorrectionAndItsKeyIsTheOne() {
        assertEquals("vb_punct_context_lead", KeyPriors.PREF_PUNCT_CONTEXT_LEAD)
        assertTrue(KeyPriors.DEFAULT_PUNCT_CONTEXT_LEAD); assertTrue(KeyPriors.punctContextLead)
        val row = DefaultGenerations.GENERATIONS.single { it.id == 6 }.changes.single()
        assertEquals(KeyPriors.PREF_PUNCT_CONTEXT_LEAD, row.key)
        assertTrue(row.correction, "existing installs follow the new default")
        assertEquals(false, row.old); assertEquals(true, row.new)
        // an install made before: nothing is frozen at the old value for a correction; an explicitly stored value stays
        assertTrue(KeyPriors.PREF_PUNCT_CONTEXT_LEAD !in DefaultGenerations.freezeWrites(emptyMap(), 5))
        assertTrue(KeyPriors.PREF_PUNCT_CONTEXT_LEAD !in DefaultGenerations.freezeWrites(mapOf(KeyPriors.PREF_PUNCT_CONTEXT_LEAD to false), 5))
        assertEquals(16, DefaultGenerations.CURRENT)
    }

    @Test fun theSwitchSetsTheAllowanceOfEveryModeAndTheCachesSeeIt() {
        for (m in modes) for (tail in listOf(false, true)) {
            val on = withSwitch(true) { KeyPriors.fieldParams(m, tail) }; val off = withSwitch(false) { KeyPriors.fieldParams(m, tail) }
            assertEquals(TapFieldParams.MARK_ALLOWANCE, on.markAllowance, "$m"); assertEquals(0.0, off.markAllowance, "$m")
            assertNotEquals(on, off)
            assertEquals(on.copyOtherThanAllowance(), off.copyOtherThanAllowance())
        }
        assertEquals(0, withSwitch(false) { KeyPriors.switchBits() } and 16); assertEquals(16, withSwitch(true) { KeyPriors.switchBits() } and 16)
        // the rule needs comma and period by touch: without it the switch has no parameter to set
        val oldPunct = KeyPriors.punctByTouch
        try { KeyPriors.punctByTouch = false
            for (m in modes) assertEquals(0.0, withSwitch(true) { KeyPriors.fieldParams(m, false) }.markAllowance, "$m without comma and period by touch")
            assertEquals(0, withSwitch(true) { KeyPriors.switchBits() } and 16) } finally { KeyPriors.punctByTouch = oldPunct }
    }

    private fun TapFieldParams.copyOtherThanAllowance() = listOf(gamma, capNats, core, reach, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead)

    @Test fun withNoContextTheSwitchChangesNothingAtRest() {
        val pts = points(); var compared = 0
        for (m in modes) for (tail in listOf(false, true)) {
            val off = field(m, tail, false, null); val on = field(m, tail, true, null)
            for (p in pts) { val s = AtRest.geo.printedKey(p[0], p[1]).code; compared++; assertEquals(off.decide(p[0], p[1], s), on.decide(p[0], p[1], s), "$m tail $tail no context at ${p[0]},${p[1]}") }
        }
        println("PUNCTLEAD no context: $compared decisions, 0 differ")
    }

    @Test fun withContextOnlyTheMarksGain() {
        val pts = points(); var gained = 0; var compared = 0
        for (m in modes) for (tail in listOf(false, true)) for (x in AtRest.CONTEXTS) {
            val off = field(m, tail, false, x); val on = field(m, tail, true, x)
            for (p in pts) {
                val s = AtRest.geo.printedKey(p[0], p[1]).code
                val a = off.decide(p[0], p[1], s); val b = on.decide(p[0], p[1], s); compared++
                if (a != b) { gained++; assertTrue(b == comma || b == period, "only a mark gains: $m tail $tail ${x.name} at ${p[0]},${p[1]}: ${a.toChar()} -> ${b.toChar()}"); assertFalse(a == comma || a == period) }
            }
        }
        assertTrue(gained > 0, "a likely mark gains some points")
        println("PUNCTLEAD with context: $gained of $compared decisions go to a mark (modes x tail x contexts)")
    }
}
