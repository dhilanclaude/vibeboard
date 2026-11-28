// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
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
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * The no-context field is cached by the identity of the decision function's params, and so is the key-shape base map (KeyViz.Base.matches compares the
 * field by identity). With the custom context weight in effect (or a learned one) the params used to be made anew on every call, so both caches missed on
 * every draw. The params are now made once per mode and weight: the same weight gives the same field, another weight a new one. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyZeroCacheTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { putBoolean(ContextWeight.PREF, false) }; ContextWeight.load(latinIME.prefs())
        KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun touch(): TouchModel = TouchModel(kg, kg.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(0.22 * 0.22, 0.0, 0.286 * 0.286), 50.0) }, 0.04, 3.0, 0.002)

    private fun setCustom(value: String?) {
        latinIME.prefs().edit { putBoolean(ContextWeight.PREF, value != null); if (value != null) putString(ContextWeight.PREF_VALUE, value) }
        ContextWeight.load(latinIME.prefs())
    }

    @Test fun theDefaultWeightReusesTheField() {
        KeyPriors.setTouchForTest(sig, touch()); KeyPriors.setMode(TapMode.FREE)
        assertSame(assertNotNull(KeyPriors.zeroFor(kb)), KeyPriors.zeroFor(kb))
    }

    @Test fun aCustomWeightReusesTheFieldAndKeepsTheParamsObject() {
        setCustom("1.0")
        KeyPriors.setTouchForTest(sig, touch())
        for (mode in listOf(TapMode.FREE, TapMode.PROTECTED)) {
            KeyPriors.setMode(mode)
            assertSame(KeyPriors.fieldParams(mode), KeyPriors.fieldParams(mode), "$mode: one params object for one weight")
            assertSame(assertNotNull(KeyPriors.zeroFor(kb)), KeyPriors.zeroFor(kb), "$mode: the same field for the same custom weight")
        }
    }

    @Test fun anotherWeightBuildsAnotherField() {
        KeyPriors.setTouchForTest(sig, touch()); KeyPriors.setMode(TapMode.FREE)
        setCustom("1.0")
        val a = assertNotNull(KeyPriors.zeroFor(kb))
        setCustom("1.5")
        val b = assertNotNull(KeyPriors.zeroFor(kb))
        assertNotSame(a, b, "a changed weight must not reuse the old field")
        assertSame(b, KeyPriors.zeroFor(kb))
        setCustom(null)
        val c = assertNotNull(KeyPriors.zeroFor(kb))
        assertNotSame(b, c)
        assertSame(c, KeyPriors.zeroFor(kb))
    }
}
