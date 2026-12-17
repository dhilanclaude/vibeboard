// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.FitOptions
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeySums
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
import kotlin.test.assertTrue

/**
 * The work of one key-shape picture on the real keyboard, counted in evaluations of the decision function (deterministic, no clock): the battery account's stage key_viz is the sum of these
 * traces. Measured on 0.3.2-rc23 and on 0.4.2-dev222 alike: 4,371 evaluations with a prior and 4,238 without (an address-like field, with and without the function-key option); the bounds
 * leave a tenth of room. A change that makes every picture cost more (a finer grid, a second trace per picture, an extra self-check pass) fails here instead of showing up as battery
 * in the next export.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyVizWorkGuardTest {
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

    @AfterTest fun after() { KeyPriors.urlField = false; KeyPriors.urlMove = false; FnKeys.resetForTest(); KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset() }

    private val kb: Keyboard get() = ks.keyboard!!

    private fun snapshot(): KeyPriors.Snapshot {
        val flat = KeyPrior.flat(KeyPriorParams())
        val p = 0.6
        val probs = DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == 'e'.code) p else 0.0 }
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        return KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, KeyPrior(probs, 1 - p, 1), TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    @Test fun aPictureCostsNoMoreEvaluationsThanItDidInRc23() {
        val snap = snapshot(); KeyPriors.publishForTest(snap)
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        val hit = HitEngine.keyHitFor(kb)
        assertTrue(KeyViz.renderFast(kb, 0, 0, hit, snap, true, true, w, h, true, 0L, false, null) != null, "FEATURE DEAD: the picture was not made")
        val withPrior = KeyViz.lastTraceCalls
        assertTrue(withPrior in 1000..4800, "a picture with a prior needed $withPrior evaluations (4,371 in 0.3.2-rc23): every picture costs more battery now")
        for (variant in listOf("plain", "url", "url-fn")) {
            KeyPriors.urlField = variant != "plain"; KeyPriors.urlMove = KeyPriors.urlField
            FnKeys.on = variant == "url-fn"
            assertTrue(KeyViz.renderFast(kb, 0, 0, hit, null, false, false, w, h, true, 0L, false, null) != null, "FEATURE DEAD: the picture without a prior was not made ($variant)")
            val n = KeyViz.lastTraceCalls
            assertTrue(n in 1000..4660, "a picture without a prior ($variant) needed $n evaluations (4,238 in 0.3.2-rc23)")
        }
    }

    /**
     * What the keyboard has learned does not make a picture dearer (docs/engine-decoder.md section 204): the work of a picture is the same for a touch model fitted from 300, 5,000 and 200,000
     * taps with learned centers installed (the trace follows the keys and the pixels, never the stored samples or contexts). Measured in evaluations, so the guard fails if a later change
     * makes the picture depend on how much was learned.
     */
    @Test fun aPictureCostsTheSameWhateverTheTouchModelHasLearned() {
        val g = VbTouch.geometryFor(kb)!!; val kg = ShadowTouch.keyboardGeometry(g); val sig = g.profile.signature
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        val counts = ArrayList<Int>()
        for (n in listOf(300, 5_000, 200_000)) {
            val sums = HashMap<Int, KeySums>()
            for (c in 'a'..'z') {
                if (!kg.byCode.containsKey(c.code)) continue
                val k = n / 26.0; val mx = 0.03 * ((c.code % 5) - 2); val my = 0.05
                sums[c.code] = KeySums(k, k * mx, k * my, k * (0.27 * 0.27 + mx * mx), k * (0.30 * 0.30 + my * my), k * mx * my)
            }
            val tm = TouchModel.fit(kg, sums, FitOptions(tailWeight = ShadowTouch.TAIL_WEIGHT, tailScale = ShadowTouch.TAIL_SCALE, slip = ShadowTouch.SLIP))
            val offsets = kg.keys.filter { tm.hasKey(it.code) }.map { k -> val p = tm.param(k.code); KeyOffset(k.code, (p.ox * kg.pitch).toFloat(), (p.oy * kg.pitch).toFloat(), n / 26) }
            HitEngine.reset(); HitEngine.enabled = true; HitEngine.install(OffsetTable(sig, offsets, listOf(0)))
            val flat = KeyPrior.flat(KeyPriorParams()); val p = 0.6
            val prior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == 'e'.code) p else 0.0 }, 1 - p, 1)
            val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, prior, tm, kg); KeyPriors.publishForTest(snap)
            assertTrue(KeyViz.renderFast(kb, 0, 0, HitEngine.keyHitFor(kb), snap, true, true, w, h, true, 0L, false, null) != null, "FEATURE DEAD: the picture was not made (n $n)")
            counts.add(KeyViz.lastTraceCalls)
        }
        assertTrue(counts.all { it in 1000..4800 }, "a picture needed $counts evaluations for 300, 5,000 and 200,000 learned taps")
        assertTrue(counts.max() - counts.min() <= counts.min() / 10, "the work of a picture follows what was learned: $counts evaluations for 300, 5,000 and 200,000 taps")
    }

    /**
     * The export tells a rise in the stage key_viz apart by two ratios: decision evaluations per traced request (the work) and microseconds per evaluation (the phone). The count of evaluations
     * is the trace's own (`lastTraceCalls`) plus the self-check's, and a request that traced is counted once with them (`keyviz.work_calls`, `keyviz.evals`).
     */
    @Test fun theEvaluationsOfATracedRequestAreCounted() {
        val snap = snapshot(); KeyPriors.publishForTest(snap)
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        val hit = HitEngine.keyHitFor(kb)
        val ev0 = KeyViz.evalCount
        assertTrue(KeyViz.renderFast(kb, 0, 0, hit, snap, true, true, w, h, true, 0L, false, null) != null, "FEATURE DEAD: the picture was not made")
        val made = KeyViz.evalCount - ev0
        val traced = KeyViz.lastTraceCalls
        assertTrue(made >= traced && made <= traced + 500, "the trace made $traced evaluations and the counter saw $made")
        val stats = VbCollect.data()!!.stats
        val e0 = stats.counterTotal("keyviz.evals"); val c0 = stats.counterTotal("keyviz.work_calls")
        KeyViz.countWork(0L, ev0)
        assertTrue(stats.counterTotal("keyviz.evals") - e0 == made && stats.counterTotal("keyviz.work_calls") - c0 == 1L, "FEATURE DEAD: the work of a traced request is not counted (keyviz.evals, keyviz.work_calls)")
        KeyViz.countWork(0L, KeyViz.evalCount)
        assertTrue(stats.counterTotal("keyviz.work_calls") - c0 == 1L, "a request that traced nothing must not be counted")
    }
}
