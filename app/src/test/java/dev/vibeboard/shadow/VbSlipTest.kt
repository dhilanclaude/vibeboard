// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CommitKind
import dev.vibeboard.collect.DecoderCandidate
import dev.vibeboard.collect.DecoderEvent
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TapSample
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.collect.TuningOutcome
import dev.vibeboard.collect.WORD_TO_WORD
import dev.vibeboard.collect.WORD_TO_WORD_RESTORED
import dev.vibeboard.collect.wordToWordCounters
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Slips (docs/engine-decoder.md, section "Slips"): the app's slip share, the user's estimate from the stored sample, the word-into-word counters. Synthetic data. */
class VbSlipTest {
    private val kg = KeyboardGeometry.standard()
    @AfterTest fun reset() = Keep.resetForTest()

    private fun tap(target: Char, pressed: Char, dx: Double, dy: Double) =
        TapSample(0, 1, target.code, pressed.code, (dx * 100).toInt(), (dy * 100).toInt(), 0, -1, -1, 80, 0, 0, 0, 0, 0, 0, 0, false, 1, 1)

    @Test fun theUsersShareIsTheGenericOneWithoutDataAndStaysWithinItsBounds() {
        val g = ShadowTouch.SLIP
        assertEquals(g, ShadowTouch.userSlip(StatsStore(), kg))
        // taps on their own key only: never below the generic share (the labels see few slips)
        val clean = StatsStore().also { s -> repeat(5000) { s.sample += tap('g', 'g', 0.05, 0.0) } }
        assertEquals(g, ShadowTouch.userSlip(clean, kg))
        // a typist whose labelled taps land on the centre of the neighbour 5 % of the time: at most twice the generic share
        val p = kg.byCode['h'.code]!!.cx - kg.byCode['g'.code]!!.cx
        val sloppy = StatsStore().also { s -> repeat(20000) { s.sample += if (it % 20 == 0) tap('g', 'h', p / kg.pitch, 0.0) else tap('g', 'g', 0.0, 0.0) } }
        assertEquals(2 * g, ShadowTouch.userSlip(sloppy, kg), 1e-12)
        // a tap on the neighbour near the shared border is not a slip
        val border = StatsStore().also { s -> repeat(20000) { s.sample += if (it % 20 == 0) tap('g', 'h', 0.55, 0.0) else tap('g', 'g', 0.0, 0.0) } }
        assertEquals(g, ShadowTouch.userSlip(border, kg))
    }

    @Test fun theTapDecisionUsesTheTouchModelsSlip() {
        val tm = TouchModel.simple(kg, 0.22, tailWeight = 0.04, tailScale = 3.0, slip = ShadowTouch.SLIP)
        val f = KeyPriors.buildField(kg, tm, null, null, TapMode.FREE)
        assertEquals(minOf(ShadowTouch.SLIP, TapField.MAX_SLIP), f.slip)
        assertEquals(0.0, KeyPriors.buildField(kg, tm.withSlip(0.0), null, null, TapMode.FREE).slip)
    }

    private val live = DecoderEvent(0.2f, 1, false, 2, false, listOf(DecoderCandidate(-3f, -9f, 2, 1, true)), live = true)
    private val kept = TuningOutcome(0, CommitKind.SPACE, true)
    private val undone = TuningOutcome(0, CommitKind.SPACE, true, undone = true)

    @Test fun wordIntoWordCorrectionsAreCountedAndTheirRestores() {
        assertEquals(listOf(WORD_TO_WORD), wordToWordCounters("us", "is", true, live, kept))
        assertEquals(listOf(WORD_TO_WORD, WORD_TO_WORD_RESTORED), wordToWordCounters("us", "is", true, live, undone))
        assertEquals(emptyList(), wordToWordCounters("uss", "us", false, live, kept), "a non-word typed string")
        assertEquals(emptyList(), wordToWordCounters("us", "US", true, live, kept), "case only")
        assertEquals(emptyList(), wordToWordCounters("dont", "don't", true, live, kept), "apostrophe only")
        assertEquals(emptyList(), wordToWordCounters("us", "is", true, DecoderEvent(0.2f, 1, false, 2, false, emptyList()), kept), "the decoder did not decide")
        assertEquals(emptyList(), wordToWordCounters("us", "is", null, live, kept), "not known")
    }

    @Test fun nothingIsCountedInAPrivateField() {
        val log = TuningLog { 20779L }
        Keep.setPrivate(true)
        val id = log.begin(0, 2, listOf(TuningCandidate(0, 0, 0, 2, 0, true)), "us", listOf("us"))
        assertEquals(0L, id, "the log refuses the event, so no counter can be reached")
        log.noteTypedValid(id, true); log.setCommitted(id, "is"); log.finish(id, kept)
        assertTrue(log.ring.toList().isEmpty())
    }
}
