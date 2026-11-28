// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyDetector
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
 * The middle of every key through the live path (key detector -> PriorTouch -> KeyPriors.decide): with a prior that is sure of one letter (the model's
 * table), a tap at the center of any other letter key gives that letter, in Protected and in Balanced, at any context weight (Free lets a sure key cover its neighbors). Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyCoreLiveTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "protected") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        ContextWeight.setCustom(null)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun sure(code: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, 1)

    @Test fun aTapAtAKeysCenterGivesThatKeyWithASurePrior() {
        val bad = ArrayList<String>(); var n = 0
        for (mode in listOf(TapMode.PROTECTED, TapMode.BALANCED)) for (g in listOf<Double?>(null, 1.0, 1.5, 2.0)) for (sure in "sevhe") for (sigma in listOf(0.2, 0.3)) {
            KeyPriors.resetForTest(); KeyPriors.setMode(mode); ContextWeight.setCustom(g)
            val touch = TouchModel.simple(kg, sigma, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
            KeyPriors.setTouchForTest(sig, touch)
            KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure(sure.code), touch, kg))
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            for (k in kb.sortedKeys) {
                if (k.code !in 'a'.code..'z'.code) continue
                val x = k.x + k.width / 2; val y = k.y + k.height / 2
                d.vbRefresh()
                val got = d.detectHitKey(x, y)
                n++
                if (got?.code != k.code) bad += "$mode gamma ${g ?: "default"} sure '$sure' sigma $sigma: center of '${k.code.toChar()}' -> '${got?.code?.toChar()}'"
            }
        }
        println("KEYCORELIVE $n centers tapped, ${bad.size} given to another key" + bad.take(20).joinToString("") { "\n  $it" })
        assertTrue(bad.isEmpty(), "${bad.size} of $n key centers went to another key:\n" + bad.take(20).joinToString("\n"))
    }
}
