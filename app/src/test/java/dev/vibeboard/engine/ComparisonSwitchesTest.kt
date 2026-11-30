// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The two comparison aids of the number-row fix (KeyPriors.numberRowByTouch, KeyPriors.freeRestLimits; Developer screen; docs/engine-decoder.md section 123; they may
 * be removed later). Both on is the shipped rule (main's: the parameters are the very objects the modes had); "number row" off is the rule of 0.3.1-rc2 for the digits,
 * "Free rest limits" off is Free before 0.3.1-rc4; both off is the whole rule before the fix. Each acts at once: the decision function built for a state follows the
 * switches without a new state (the function cache is indexed by them).
 */
@RunWith(RobolectricTestRunner::class)
class ComparisonSwitchesTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val digits = "1234567890".map { it.code }

    @BeforeTest @AfterTest fun reset() {
        KeyPriors.numberRowByTouch = KeyPriors.DEFAULT_NUMBER_ROW_TOUCH; KeyPriors.freeRestLimits = KeyPriors.DEFAULT_FREE_REST_LIMITS
        KeyPriors.touchTail = KeyPriors.DEFAULT_TOUCH_TAIL; ContextWeight.setCustom(null)
    }

    private fun same(a: TapFieldParams, b: TapFieldParams, what: String) {
        assertEquals(b.gamma, a.gamma, "$what gamma"); assertEquals(b.capNats, a.capNats, "$what cap"); assertEquals(b.core, a.core, "$what core")
        assertEquals(b.reach, a.reach, "$what reach"); assertEquals(b.spaceFloor, a.spaceFloor, "$what spaceFloor"); assertEquals(b.softReach, a.softReach, "$what softReach")
        assertEquals(b.taper, a.taper, "$what taper"); assertEquals(b.taperEnd, a.taperEnd, "$what taperEnd"); assertEquals(b.tailWeight, a.tailWeight, "$what tail")
        assertEquals(b.digitsByTouch, a.digitsByTouch, "$what digitsByTouch"); assertEquals(b.digitLead, a.digitLead, "$what digitLead")
        assertEquals(b.restLimits, a.restLimits, "$what restLimits")
    }

    /** the parameters of the mode with the shipped starting weights, as main builds them (switches on) or as before 0.3.1-rc4 (both off), or one switch off */
    private fun expected(m: TapMode, tail: Boolean, row: Boolean, rest: Boolean): TapFieldParams {
        val g = KeyPriors.defaultGamma(m, tail)
        val base = when (m) {
            TapMode.PROTECTED -> TapFieldParams.protected(g, digitsByTouch = row)
            TapMode.FREE -> TapFieldParams.free(g, digitsByTouch = row, restLimits = rest)
            else -> TapFieldParams.balanced(g, digitsByTouch = row)
        }
        return base.withTail(tail)
    }

    @Test fun theShippedDefaultsAreTheNumberRowByTouchAndFreeWithoutRestLimits() {
        // the number row is decided by touch in every mode; Free has no limits at a word start (as before 0.3.1-rc4); Protected and Balanced are main's
        assertTrue(KeyPriors.DEFAULT_NUMBER_ROW_TOUCH); assertEquals(false, KeyPriors.DEFAULT_FREE_REST_LIMITS)
        assertTrue(KeyPriors.numberRowByTouch); assertEquals(false, KeyPriors.freeRestLimits)
        for (tail in listOf(false, true)) {
            val free = KeyPriors.fieldParams(TapMode.FREE, tail)
            assertTrue(free.digitsByTouch); assertEquals(false, free.restLimits)
            same(free, expected(TapMode.FREE, tail, row = true, rest = false), "Free tail $tail")
            same(KeyPriors.fieldParams(TapMode.BALANCED, tail), expected(TapMode.BALANCED, tail, true, true), "Balanced tail $tail")
            same(KeyPriors.fieldParams(TapMode.PROTECTED, tail), expected(TapMode.PROTECTED, tail, true, true), "Protected tail $tail")
        }
    }

    @Test fun theParametersFollowTheSwitchesAndBothOnIsMain() {
        for (m in listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)) for (tail in listOf(false, true)) {
            KeyPriors.numberRowByTouch = true; KeyPriors.freeRestLimits = true
            val on = KeyPriors.fieldParams(m, tail)
            same(on, expected(m, tail, row = true, rest = true), "$m tail $tail, both on")
            assertTrue(on.digitsByTouch); assertEquals(m == TapMode.FREE, on.restLimits)
            for (row in listOf(true, false)) for (rest in listOf(true, false)) {
                KeyPriors.numberRowByTouch = row; KeyPriors.freeRestLimits = rest
                val p = KeyPriors.fieldParams(m, tail)
                same(p, expected(m, tail, row, rest), "$m tail $tail row $row rest $rest")
                assertSame(p, KeyPriors.fieldParams(m, tail), "one object per state (the caches compare by identity)")
                if (row && rest) assertSame(on, p)
                if (!row || (!rest && m == TapMode.FREE)) assertNotSame(on, p)
            }
        }
        // the old rule: no number row by touch, Free without rest limits
        KeyPriors.numberRowByTouch = false; KeyPriors.freeRestLimits = false
        for (m in listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)) { assertEquals(false, KeyPriors.fieldParams(m, true).digitsByTouch); assertEquals(false, KeyPriors.fieldParams(m, true).restLimits) }
    }

    /** a word-start prior of the shape the lexicon gives at an empty field: a few likely first letters, the digits at the flat floor */
    private fun fieldStart(): KeyPrior {
        val p = DoubleArray(KeyPrior.CODES.size) { 0.002 }
        for ((c, v) in listOf('i' to 0.17, 't' to 0.16, 'w' to 0.10, 'h' to 0.08, 'a' to 0.07, 'c' to 0.06, 's' to 0.05, 'y' to 0.035)) p[KeyPrior.indexOf(c.code)] = v
        for (d in digits) p[KeyPrior.indexOf(d)] = 1e-4
        return KeyPrior(p, 0.05, 0)
    }

    private fun field(p: TapFieldParams, prior: KeyPrior?) = TapField(geo, codes, { null }, 0.25, prior, p, sigmaYP = 0.25 * 1.14, slip = 0.01)

    /** the decisions of [f] on a grid over the whole keyboard, as one list */
    private fun decisions(f: TapField): List<Int> {
        val out = ArrayList<Int>()
        for (k in geo.keys) { var dx = -0.5; while (dx <= 0.5) { var dy = -0.5; while (dy <= 0.5) { out.add(f.decide(k.cx + dx * k.w, k.cy + dy * k.h, k.code)); dy += 0.125 }; dx += 0.125 } }
        return out
    }

    @Test fun theDecisionWithEachSwitchOffIsTheDecisionBeforeTheFix() {
        val prior = fieldStart()
        for (m in listOf(TapMode.BALANCED, TapMode.FREE, TapMode.PROTECTED)) for (tail in listOf(false, true)) {
            // main's decision: the parameters exactly as the modes build them
            val main = decisions(field(expected(m, tail, row = true, rest = true), prior))
            // before 0.3.1-rc4: no number row by touch, Free with no limits at the start of a word
            val before = decisions(field(expected(m, tail, row = false, rest = false), prior))
            val rowOff = decisions(field(expected(m, tail, row = false, rest = true), prior))
            KeyPriors.numberRowByTouch = true; KeyPriors.freeRestLimits = true
            assertEquals(main, decisions(field(KeyPriors.fieldParams(m, tail), prior)), "$m tail $tail: both on is main's decision")
            KeyPriors.numberRowByTouch = false; KeyPriors.freeRestLimits = false
            assertEquals(before, decisions(field(KeyPriors.fieldParams(m, tail), prior)), "$m tail $tail: both off is the decision before the fix")
            KeyPriors.numberRowByTouch = false; KeyPriors.freeRestLimits = true
            assertEquals(rowOff, decisions(field(KeyPriors.fieldParams(m, tail), prior)), "$m tail $tail: number row off")
            KeyPriors.numberRowByTouch = true; KeyPriors.freeRestLimits = false
            assertEquals(decisions(field(expected(m, tail, row = true, rest = false), prior)), decisions(field(KeyPriors.fieldParams(m, tail), prior)), "$m tail $tail: Free limits off")
            // the switches are not vacuous where they matter: at an empty field with the tail the number row loses area without the fix
            if (m == TapMode.BALANCED && tail) assertTrue(main != before, "the number row differs with and without the fix")
        }
    }

    @Test fun freesRestLimitsChangeDecisionsAtAWordStartUnderASureLetter() {
        // not vacuous: with a confident prior at a word start (no tap of the word yet) Free with Balanced's limits gives other keys less area than Free without
        val sure = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == 't'.code) 0.9999 else 0.0 }, 0.0, 0)
        val limited = decisions(field(TapFieldParams.free(2.0, restLimits = true), sure)); val free = decisions(field(TapFieldParams.free(2.0, restLimits = false), sure))
        assertTrue(limited != free, "Free's rest limits change decisions at a word start")
    }

    @Test fun theFunctionOfAStateFollowsTheSwitchesAtOnce() {
        val touch = TouchModel.fit(geo, emptyMap(), dev.vibeboard.engine.decode.FitOptions())
        val snap = KeyPriors.Snapshot(1L, "test-signature", fieldStart(), touch, geo)
        for (m in listOf(TapMode.BALANCED, TapMode.FREE)) {
            KeyPriors.numberRowByTouch = true; KeyPriors.freeRestLimits = true
            val a = snap.field(m)
            assertSame(a, snap.field(m), "built once while the switches stay")
            KeyPriors.numberRowByTouch = false
            val b = snap.field(m)
            assertNotSame(a, b, "$m: the number row switch reaches the function of the same state")
            assertEquals(false, b.params.digitsByTouch)
            KeyPriors.numberRowByTouch = true; KeyPriors.freeRestLimits = false
            val c = snap.field(m)
            if (m == TapMode.FREE) { assertNotSame(a, c, "Free: the rest-limits switch reaches the function"); assertEquals(false, c.params.restLimits) }
            else assertEquals(decisions(a), decisions(c), "$m: the Free switch changes nothing for the other modes")
            KeyPriors.freeRestLimits = true
            assertSame(a, snap.field(m), "switching back finds the function built for it")
        }
    }
}
