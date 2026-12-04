// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.RegionBorders
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The self-check of the key-shape trace ([RegionBorders.verify], used by [KeyBorders.build]) against the exact answer, over a spread of states (seven letters x six strengths of the
 * prior, from flat to extreme): a CORRECT trace passes the check for every sample (200 seeds per state), a trace with borders missing is rejected, and the check is the same every time
 * for the same state (its seed comes from the trace, not from the clock). Before: the sample could end in the empty strip between the view's edge and the first key, where the trace
 * draws nothing by design, so 20 to 50 % of the seeds failed a correct trace (the picture was then not made). Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyBorderSelfCheckTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard(); ShadowInputMethodService.reset(); VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyViz.traceTap = null
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset(); KeyBorders.traceSink = null }

    private val kb: Keyboard get() = ks.keyboard!!
    private val look = KeyBorders.Look(null, null, 2f, 12f, 0f, 0, 0, 0f, 0, 0)

    private fun snapshot(letter: Char, p: Double): KeyPriors.Snapshot {
        val flat = KeyPrior.flat(KeyPriorParams())
        val probs = DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == letter.code) p else 0.0 }
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        return KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, KeyPrior(probs, 1 - p, 1), TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    private class Made(val parts: KeyBorders.TraceParts, val shapes: KeyBorders.Shapes?)

    private fun make(letter: Char, p: Double): Made {
        val snap = snapshot(letter, p)
        KeyPriors.publishForTest(snap)
        val hit = HitEngine.keyHitFor(kb)
        var parts: KeyBorders.TraceParts? = null
        KeyBorders.traceSink = { parts = it }
        val shapes = KeyBorders.build(kb, KeyViz.keyIndex(kb), hit, snap, kb.mOccupiedWidth + 8, kb.mOccupiedHeight + 8, 0, 0, false, look)
        return Made(assertNotNull(parts, "the trace was handed over"), shapes)
    }

    private val states = listOf('e', 'a', 't', 'o', 'n', 'q', 'm').flatMap { l -> listOf(0.0, 0.2, 0.4, 0.6, 0.8, 0.95).map { l to it } }

    @Test fun aCorrectTraceNeverFailsItsSelfCheckAndThePictureIsAlwaysMade() {
        var before = 0; var after = 0; var madeCount = 0
        for ((l, p) in states) {
            val m = make(l, p)
            val t = m.parts
            for (s in 1..200) {
                val seed = s * 7919L + 13
                if (RegionBorders.verify(t.b, KeyBorders.SELF_CHECKS, seed, t.draw, t.decide) > 0) before++   // the old sampling (3 px from the view's edge)
                if (RegionBorders.verifyInside(t.b, KeyBorders.SELF_CHECKS, seed, t.draw, t.decide, t.edge) > 0) after++
            }
            if (m.shapes != null) madeCount++
        }
        val n = states.size * 200
        println("SELFCHECK states=${states.size} seeds=200 failing before=$before/$n (${100.0 * before / n} %) after=$after/$n; pictures made with the state's own seed: $madeCount/${states.size}")
        assertEquals(0, after, "a correct trace passed every sample of every state")
        assertEquals(states.size, madeCount, "the picture is made in every state")
        assertTrue(before > n / 10, "the old sampling does fail a correct trace here (this test would not have shown the problem otherwise): $before")
    }

    @Test fun aTraceWithBordersMissingIsStillRejected() {
        var rejected = 0; var total = 0
        for ((l, p) in listOf('e' to 0.0, 'a' to 0.4, 't' to 0.8, 'q' to 0.6, 'm' to 0.2)) {
            val t = make(l, p).parts
            val kept = t.b.lines.filterIndexed { i, _ -> i % 3 != 0 }   // a third of the borders gone
            val wrong = RegionBorders(t.b.w, t.b.h, kept, t.b.junctions, t.b.evals, t.b.complete, t.b.stats, t.b.sameField)
            for (s in 1..200) { total++; if (RegionBorders.verifyInside(wrong, KeyBorders.SELF_CHECKS, s * 104_729L + 7, t.draw, t.decide, t.edge) > 0) rejected++ }
        }
        println("SELFCHECK wrong traces rejected $rejected/$total")
        assertTrue(rejected >= total * 90 / 100, "a trace with a third of its borders missing is rejected: $rejected/$total")
    }

    @Test fun theTraceItselfHasNoBorderMissingWhereItIsMeantToDrawOne() {
        // the exact answer for six states: every pair of neighboring pixels that the function labels differently and that is drawn is within 2 px of a traced line, except in the margin strip at
        // the view's edge (not drawn by design) and for a handful of pixels where two borders meet
        for ((l, p) in listOf('e' to 0.0, 'e' to 0.6, 'a' to 0.4, 't' to 0.95, 'q' to 0.2, 'm' to 0.8)) {
            val t = make(l, p).parts
            val w = t.b.w; val h = t.b.h
            var missing = 0
            for (y in 0 until h - 1) for (x in 0 until w - 1) {
                if (x < t.edge || y < t.edge || x > w - t.edge - 2 || y > h - t.edge - 2) continue
                val la = t.decide.at(x, y)
                for ((nx, ny) in listOf(x + 1 to y, x to y + 1)) {
                    val lb = t.decide.at(nx, ny)
                    if (la == lb || !t.draw(la, lb)) continue
                    var best = Double.MAX_VALUE
                    for (line in t.b.lines) best = minOf(best, line.dist2((x + nx) / 2.0, (y + ny) / 2.0))
                    if (best > 4.0) missing++
                }
            }
            assertTrue(missing <= 10, "state $l/$p: $missing boundary pixels inside the view have no traced line within 2 px")
        }
    }

    @Test fun theSameStateGivesTheSameCheckEveryTime() {
        val a = make('e', 0.6); val b = make('e', 0.6)
        assertEquals(KeyBorders.seedOf(a.parts.b), KeyBorders.seedOf(b.parts.b))
        assertEquals(a.shapes != null, b.shapes != null)
    }
}
