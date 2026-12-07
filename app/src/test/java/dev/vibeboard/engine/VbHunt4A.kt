// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.os.Looper
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** Bug hunt 4, area A. Synthetic numbers only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbHunt4A {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); KeyViz.cacheClear()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
    }

    private val sig get() = VbTouch.geometryFor(ks.keyboard!!)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(ks.keyboard!!)!!)
    private fun touch() = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0)
    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }
    private fun settle(until: () -> Boolean = { true }) {
        val end = System.currentTimeMillis() + 4000
        idle()
        while (System.currentTimeMillis() < end) { Thread.sleep(15); idle(); if (until()) { Thread.sleep(60); idle(); return } }
    }

    @Test fun labelOffsetsOfTheLettersPageAreNotDrawnOnTheSymbolsPage() {
        val view = ks.mainKeyboardView!!
        KeyLabels.setEnabled(true)
        KeyPriors.setTouchForTest(sig, touch())
        KeyLabels.attach(view)
        val flat = KeyPrior.flat(KeyPriorParams())
        val pr = KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.05 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == 'v'.code) 0.95 else 0.0 }, 0.05, 1)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, pr, touch(), kg))
        KeyLabels.changed(); settle { KeyLabels.currentForTest().isNotEmpty() }
        val moved = KeyLabels.currentForTest().filter { Math.abs(it.value[0]) >= 0.25f || Math.abs(it.value[1]) >= 0.25f }.keys.toSet()
        assertTrue(moved.isNotEmpty(), "setup: some labels moved on the letters page: $moved")
        // the owner taps the symbols switch: the main view now shows the symbols page, where the key targets are not in play
        ks.onPressKey(KeyCode.SYMBOL_ALPHA, 1, 0, null)
        settle { false }   // waits the full 4 s, main thread idled every 15 ms: any asynchronous redraw request has come by then
        assertTrue(!ks.keyboard!!.mId.element.isAlphabet, "setup: symbols page showing, ${ks.keyboard!!.mId.element}")
        val stale = ks.keyboard!!.sortedKeys.filter { !it.isSpacer && VbTouch.mapKey(it.code) in moved }
            .filter { KeyLabels.offset(view, it, 100f, 100f, 10f, 10f, 0f, 0f, 0f, 0f) != null }
        val msg = "labels of the symbols page drawn shifted by the letters page's offsets: ${stale.map { it.code.toChar() }} (moved on letters: ${moved.map { it.toChar() }})"
        java.io.File("/tmp/h4a_msg.txt").writeText(msg)
        assertTrue(stale.isEmpty(), msg)
    }
}
