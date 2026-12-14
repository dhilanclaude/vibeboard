// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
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
}
