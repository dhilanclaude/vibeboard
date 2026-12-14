// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.collect.Cpu
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Let the keyboard choose" must keep counting while the person types in ordinary fields on the current code. What the export shows per row is not a running count: `evidence` of the
 * wait and sample rows is the share (in thousandths) of the model's answers that came in time at the LAST look, and of the thread arrangement the slowest-answer figure of the LAST tournament;
 * `since_words` is the word count at the row's last DECISION. A row that decided (to keep the standard) therefore shows a nearly constant evidence and a fixed since_words for tens of
 * thousands of words, while `words` (the total) and the pools keep growing. These tests pin that reading: the looks go on after a decision and move the evidence, the total grows with
 * every word, a decided row keeps its since_words, and a person's own value stops the comparison for that row only.
 */
@RunWith(RobolectricTestRunner::class)
class AutoEvidenceAdvancesTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.prefs().edit().clear().commit()
        Cpu.resetForTest()
        AutoSettings.coldStartForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, false, null) }
    }

    @After fun tearDown() {
        AutoSettings.probeClockMs = { System.nanoTime() / 1_000_000L }
        AutoSettings.probeRunner = { r -> dev.vibeboard.collect.VbCollect.background(r) }
        AutoSettings.resetForTest()
        ctx.prefs().edit().clear().commit()
    }

    private fun typeWords(n: Int) { repeat(n) { Cpu.word() } }
    private fun row(key: String) = AutoSettings.rows(ctx.prefs()).first { it.key == key }
    private fun words(): Int = Regex("\"words\":(\\d+)").find(AutoSettings.exportJson(ctx.prefs()))!!.groupValues[1].toInt()
    /** [n] model answers, [late] of them too late */
    private fun asked(n: Int, late: Int) { repeat(n) { i -> if (i < late) AutoSettings.onAsked(false, 200f, 40f) else AutoSettings.onAsked(true, 10f, 40f) } }

    @Test fun theLooksGoOnAfterADecisionAndMoveTheEvidence() {
        AutoSettings.fieldStarted(ctx)   // the first field of a process only asks for the measurements
        assertEquals(-1L, row(AutoSettings.K_WAIT).evidence)
        var typed = 0
        asked(1600, 16); typeWords(60); typed += 60; AutoSettings.fieldStarted(ctx)
        assertEquals(990L, row(AutoSettings.K_WAIT).evidence, "the share in time at the first look")
        // a few more looks on the same kind of pool: the chooser keeps the standard (a decision; its since_words is then fixed)
        var rounds = 0
        while (row(AutoSettings.K_WAIT).phase != AutoRules.DECIDED && rounds++ < 10) { asked(1600, 16); typeWords(60); typed += 60; AutoSettings.fieldStarted(ctx) }
        val first = row(AutoSettings.K_WAIT)
        assertEquals(AutoRules.DECIDED, first.phase, "the standard was kept after $rounds more looks")
        val since = first.sinceWords
        assertTrue(since > 0)
        // 1,600 more answers, one in four late: the next look sees the mixed pool and moves the evidence although the row has decided
        asked(1600, 400); typeWords(60); typed += 60; AutoSettings.fieldStarted(ctx)
        val second = row(AutoSettings.K_WAIT)
        assertNotEquals(first.evidence, second.evidence, "a decided row still collects: its evidence follows the pool")
        assertTrue(second.evidence < first.evidence)
        assertEquals(since, second.sinceWords, "since_words is the moment of the decision, not a running count")
        assertEquals(second.evidence, row(AutoSettings.K_SAMPLE).evidence, "the shadow rate rides on the same window")
        assertEquals(typed, words(), "and the total of typed words keeps growing")
    }

    @Test fun theTotalGrowsWithEveryWordInOrdinaryFields() {
        AutoSettings.fieldStarted(ctx)
        var total = 0
        repeat(5) { typeWords(40); total += 40; AutoSettings.fieldStarted(ctx); assertEquals(total, words()) }
    }

    @Test fun aValueTheyChoseStopsTheComparisonOfThatRowOnly() {
        ctx.prefs().edit().putString(AutoSettings.K_SAMPLE, "8").commit()
        AutoSettings.fieldStarted(ctx)
        asked(1600, 16); typeWords(60); AutoSettings.fieldStarted(ctx)
        assertEquals(990L, row(AutoSettings.K_WAIT).evidence, "the wait row is still compared")
        assertEquals(-1L, row(AutoSettings.K_SAMPLE).evidence, "the sample row is theirs: no evidence is kept for it")
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_SPELL) && ctx.prefs().contains(AutoSettings.K_SPELL))
    }

    @Test fun theSpellingComparisonRunsOnlyWhileTheSettingIsNotTheirs() {
        // the counters spell_shadow.* advance only while this comparison is looking: it stops for good when the person sets the spelling channel by hand
        AutoSettings.fieldStarted(ctx); typeWords(60); AutoSettings.fieldStarted(ctx)
        assertTrue(AutoSettings.spellWanted(), "not set by hand: the spelling comparison looks")
        ctx.prefs().edit().putBoolean(AutoSettings.K_SPELL, true).commit()
        typeWords(60); AutoSettings.fieldStarted(ctx)
        assertFalse(AutoSettings.spellWanted(), "set by hand: no comparison, so no spell_shadow counters")
    }
}
