// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.typing.AcroWord
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.CapsMode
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Jagged key borders: a picture traced while an input of the decision changes (here the acronym state, which a Shift press or Caps Lock flips at any moment) mixes two functions: two
 * sets of border lines, many of them saw-toothed. It used to be drawn, and kept until the next key (it was recorded under the rule of its end). Now it is never drawn: the trace reports
 * it ([dev.vibeboard.engine.decode.RegionBorders.sameField]), no picture is made of it, and it is counted. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class MixedPictureTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        AcroWord.trust = true; AcroWord.update("", CapsMode.OFF)
        KeyViz.traceTap = null
    }

    @AfterTest fun after() {
        KeyViz.traceTap = null
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.01 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.99 else 0.0 }, 0.01, 1)
    }
    private fun snapshot(prior: KeyPrior): KeyPriors.Snapshot {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        return KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, prior, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0), kg)
    }
    private fun lines(s: KeyPriors.Snapshot) =
        KeyViz.renderFast(kb, 0, 0, HitEngine.keyHitFor(kb), s, priorInEffect = true, priorExpected = true, kb.mOccupiedWidth, kb.mOccupiedHeight, shapesOnly = true)

    /** a picture of a steady decision (the self-check at random places may refuse one now and then: see retryRandomSelfCheck) */
    private fun steadyLines(s: KeyPriors.Snapshot) = dev.vibeboard.testing.retryRandomSelfCheck { lines(s) }

    @Test fun aSteadyDecisionMakesAPicture() {
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        AcroWord.update("hello", CapsMode.OFF)
        val before = KeyViz.mixedPictures.get()
        assertNotNull(steadyLines(s), "a picture")
        assertEquals(before, KeyViz.mixedPictures.get())
    }

    @Test fun aPictureTracedWhileTheAcronymStateFlipsIsNeverMade() {
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        AcroWord.update("hello", CapsMode.OFF)
        assertNotNull(steadyLines(s)); val calls = KeyViz.lastTraceCalls
        assertTrue(calls > 1000, "a trace asks the decision thousands of times: $calls")
        for (flipAt in listOf(300, calls / 2, calls - 100)) {
            AcroWord.update("hello", CapsMode.OFF)
            var n = 0
            KeyViz.traceTap = Runnable { if (++n == flipAt) AcroWord.update("LLM", CapsMode.OFF) }
            val before = KeyViz.mixedPictures.get()
            assertNull(lines(s), "flip after $flipAt calls: the trace mixes the ordinary and the acronym decision and must give no picture")
            assertEquals(before + 1, KeyViz.mixedPictures.get(), "flip after $flipAt calls: counted")
            // asked again with the new state held still, the picture is made
            KeyViz.traceTap = null
            assertNotNull(steadyLines(s), "the state is steady again: a picture")
            assertEquals(before + 1, KeyViz.mixedPictures.get())
        }
    }
}
