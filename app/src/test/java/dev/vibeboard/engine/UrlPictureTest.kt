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
import dev.vibeboard.typing.UrlWord
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The picture is the decision inside a web address ("Recognize web addresses while typing"), as it is inside an acronym ([AcroPictureTest]): the key-target view, the shapes and the key borders
 * draw the regions a tap gets NOW, so inside a web address they are drawn with the address's reduced context weight, and a picture made in one state is not reused in the other. The mode
 * changes between two keys of a word (the cue is typed), and one picture never mixes the two decisions. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class UrlPictureTest {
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
        UrlWord.trust = true; UrlWord.reset(); AcroWord.trust = true; AcroWord.update("", CapsMode.OFF)
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
        UrlWord.trust = UrlWord.DEFAULT; UrlWord.reset(); AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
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
    private fun token(t: String) { UrlWord.update(t, false) }

    /** the key of every sampled point as the picture draws it, and as a real touch of the key detector decides it */
    private fun picture(s: KeyPriors.Snapshot): List<Key?> {
        val ov = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), s, kb.mOccupiedWidth, kb.mOccupiedHeight)
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) out.add(ov.keyAt(x, y))
        return out
    }
    private fun taps(): List<Key?> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) { d.vbRefresh(); out.add(d.detectHitKey(x, y)) }
        return out
    }
    private fun differ(a: List<Key?>, b: List<Key?>) = a.indices.count { a[it] !== b[it] }

    @Test fun thePictureIsTheDecisionInAWebAddressAndInOrdinaryWords() {
        for (c in listOf('n'.code, 32, 'x'.code, 'm'.code)) {
            val s = snapshot(peaked(c)); KeyPriors.publishForTest(s)
            for (t in listOf("hello", "https://exa", "github.com/tor", "sam@ex", "e.g.")) {
                token(t)
                assertEquals(0, differ(picture(s), taps()), "prior ${c.toChar()}, token $t: the picture is what a tap gets")
            }
        }
    }

    @Test fun theAddressPictureIsNotTheOrdinaryOneAndTheModeSwitchesBetweenTwoKeys() {
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        token("github.c"); val ordinary = picture(s)
        token("github.com"); val address = picture(s)          // the cue is typed: the next picture is the address's, whole
        assertTrue(differ(ordinary, address) > 0, "the reduced context moves the borders, and the picture shows it")
        assertEquals(0, differ(address, taps()), "and it is what a tap gets, in every sampled point: no picture of two decisions")
        token("github.c"); assertEquals(0, differ(picture(s), ordinary), "a Backspace into the cue: the ordinary picture again")
        UrlWord.trust = false
        token("github.com"); assertEquals(0, differ(picture(s), ordinary), "setting off: an address is drawn as any word")
    }

    @Test fun theRuleKeyOfThePictureFollowsTheAddressState() {
        token("hello"); val ordinary = KeyViz.ruleKey(kb)
        token("https://exa"); val address = KeyViz.ruleKey(kb)
        assertNotEquals(ordinary, address, "a picture made in an ordinary word is not reused in an address")
        token("hello"); assertEquals(ordinary, KeyViz.ruleKey(kb))
    }
}
