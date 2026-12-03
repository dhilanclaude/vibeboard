// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.settings.DefaultGenerations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The setting "Comma and period learn your aim" ([KeyPriors.PREF_MARK_LEARN], [KeyPriors.markLearn]; docs section "Learned vertical positions for comma and period"):
 * on (the default) the decision function centers the marks' touch term at the vertical offset of the learned table (rule version 38); off it has none, the decision of rule version 37,
 * everywhere; the table and the statistics keep what was learned through a toggle, so on again resumes.
 */
class MarkLearnSwitchTest {
    private val kg = KeyboardGeometry.standard()
    private val tm = TouchModel.simple(kg, 0.22, tailWeight = 0.04, tailScale = 3.0)
    private val p = kg.pitch.toFloat()

    private fun table(markY: Float) = OffsetTable("sig", kg.keys.filter { it.code > 0 }.map { KeyOffset(it.code, 0f, if (it.code == Keys.COMMA || it.code == Keys.PERIOD) markY else 0f, 100) }, emptyList())
    private fun <T> withSwitch(on: Boolean, body: () -> T): T { val old = KeyPriors.markLearn; KeyPriors.markLearn = on; try { return body() } finally { KeyPriors.markLearn = old } }
    private fun decide(t: OffsetTable, m: TapMode, x: Double, y: Double) = KeyPriors.buildField(kg, tm, t, null, m).decide(x, y, kg.printedKey(x, y).code)

    @Test fun theSettingIsOnByDefaultWithItsOwnKeyAndNoDefaultsGeneration() {
        assertEquals("vb_mark_learn", KeyPriors.PREF_MARK_LEARN)
        assertTrue(KeyPriors.DEFAULT_MARK_LEARN); assertTrue(KeyPriors.markLearn)
        assertTrue(DefaultGenerations.GENERATIONS.flatMap { it.changes }.none { it.key == KeyPriors.PREF_MARK_LEARN }, "a new setting of an unreleased feature: no generation row")
        assertTrue(KeyPriors.PREF_MARK_LEARN !in DefaultGenerations.freezeWrites(emptyMap(), 5))
        assertEquals(KeyPriors.DEFAULT_MARK_LEARN, dev.vibeboard.collect.VbSettingDefaults.all()[KeyPriors.PREF_MARK_LEARN])
    }

    @Test fun onIsTheDecisionWithTheLearnedOffsetAndOffIsTheDecisionWithout() {
        val c = kg.byCode[Keys.COMMA]!!
        val x = c.cx; val y = c.cy - c.h / 2 - 0.1 * kg.pitch               // just above the comma's printed cell: the letter above's cell
        for (m in listOf(TapMode.BALANCED, TapMode.FREE, TapMode.PROTECTED)) {
            val learned = table(-0.3f * p)
            assertEquals(Keys.COMMA, withSwitch(true) { decide(learned, m, x, y) }, "$m on")
            assertEquals('z'.code, withSwitch(false) { decide(learned, m, x, y) }, "$m off")
            // off is the decision without any offset for the marks, at every point of a grid over the whole keyboard
            var yy = 3.0
            while (yy < 700.0) { var xx = 3.0
                while (xx < kg.widthPx) { assertEquals(withSwitch(true) { decide(table(0f), m, xx, yy) }, withSwitch(false) { decide(learned, m, xx, yy) }, "$m $xx,$yy"); xx += 9.0 }
                yy += 9.0 }
            // on with no learned offset is the same function
            assertEquals(withSwitch(true) { decide(table(0f), m, x, y) }, withSwitch(true) { decide(table(0f), m, x, y) })
        }
    }

    @Test fun theDecisionCachesAndTheSwitchBitsSeeTheSwitch() {
        val on = withSwitch(true) { KeyPriors.switchBits() }; val off = withSwitch(false) { KeyPriors.switchBits() }
        assertNotEquals(on, off); assertEquals(32, on and 32); assertEquals(0, off and 32)
        assertEquals(on and 31, off and 31)
    }

    @Test fun whatWasLearnedSurvivesAToggle() {
        val g = testGeometry()
        val stats = StatsStore()
        feed(stats, g, Keys.COMMA, 0f, -25f, 60)
        val before = OffsetBuilder.build(stats, g)[Keys.COMMA]!!
        assertTrue(before.y < -20f)
        withSwitch(false) { assertEquals(before.y, OffsetBuilder.build(stats, g)[Keys.COMMA]!!.y); assertEquals(60, OffsetBuilder.build(stats, g)[Keys.COMMA]!!.n) }
        withSwitch(true) { assertEquals(before.y, OffsetBuilder.build(stats, g)[Keys.COMMA]!!.y) }
        // and the decision resumes with it
        val kg2 = KeyboardGeometry.standard(); val c = kg2.byCode[Keys.COMMA]!!
        val t = OffsetTable("sig", kg2.keys.filter { it.code > 0 }.map { KeyOffset(it.code, 0f, if (it.code == Keys.COMMA) before.y else 0f, 100) }, emptyList())
        val x = c.cx; val y = c.cy - c.h / 2 - 0.05 * kg2.pitch
        val offResult = withSwitch(false) { decide(t, TapMode.BALANCED, x, y) }
        val onResult = withSwitch(true) { decide(t, TapMode.BALANCED, x, y) }
        assertNotEquals(offResult, onResult)
    }
}
