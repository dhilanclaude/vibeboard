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
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Labels at learned key centers": with "Move key labels" off, the letters are drawn still at the centroids of the regions WITHOUT context (the learned centers), on the real
 * keyboard through the labels' own pipeline (the view, the main thread, the labels' thread). They do not follow the context, they follow new learned centers, and they go
 * back to the printed places with the switch off or the key targets off. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLabelsLearnedTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        ShadowLooper.idleMainLooper()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val view: MainKeyboardView get() = ks.mainKeyboardView!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private val touch by lazy { TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01) }

    private fun sure(code: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.99 else 0.0 }, 0.0, 1)

    /** learned centers [scale] x up to 4 px off the printed ones, for the letters and digits */
    private fun learn(scale: Float) = HitEngine.install(OffsetTable(sig, kg.keys.map {
        val al = Character.isLetterOrDigit(it.code)
        KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f * scale else 0f, if (al) ((it.code % 3) - 1) * 2f * scale else 0f, 50, 0f)
    }, emptyList()))

    private fun publish(code: Int) {
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure(code), touch, kg, offsets = HitEngine.tableFor(sig)))
        KeyLabels.changed()
    }

    /** Free, a touch model, learned centers, a prior sure of 's'; the labels' view attached */
    private fun setUp() {
        learn(3f)
        KeyPriors.setMode(TapMode.FREE)
        KeyPriors.setTouchForTest(sig, touch)
        publish('s'.code)
        KeyLabels.attach(view)
    }

    /** the main thread and the labels' thread run until [done] (at most about 5 s) */
    private fun settle(done: () -> Boolean): Boolean {
        repeat(500) { ShadowLooper.idleMainLooper(); if (done()) return true; Thread.sleep(10) }
        return false
    }

    /** the still labels' targets: the centroids of the regions of the function without context */
    private fun learnedCentroids(): Map<Int, FloatArray> =
        KeyLabels.centroids(kb, assertNotNull(KeyPriors.zeroFor(kb)), view.keyDetectorCorrectionX(), view.keyDetectorCorrectionY())

    private fun same(a: Map<Int, FloatArray>, b: Map<Int, FloatArray>) =
        a.keys == b.keys && a.all { (c, v) -> b.getValue(c).let { Math.abs(it[0] - v[0]) < 1e-3f && Math.abs(it[1] - v[1]) < 1e-3f } }

    private fun moved(m: Map<Int, FloatArray>) = m.values.count { Math.abs(it[0]) > 1f || Math.abs(it[1]) > 1f }

    @Test fun onByDefault() {
        KeyLabels.resetForTest()
        assertTrue(KeyLabels.learnedStill)
        assertEquals(true, dev.vibeboard.collect.VbSettingDefaults.all()[KeyLabels.LEARNED_PREF])
    }

    @Test fun stillAtTheLearnedCentersWhenTheLabelsDoNotMove() {
        setUp()
        KeyLabels.learnedStill = true; KeyLabels.setEnabled(false)
        val want = learnedCentroids()
        assertTrue(moved(want) >= 5, "the test needs learned centers off the printed ones: ${moved(want)} labels")
        assertTrue(settle { same(KeyLabels.targetsForTest(), want) }, "the labels go to the learned centers")
        assertTrue(KeyLabels.on && KeyLabels.wanted(kb))
        assertTrue(kb.sortedKeys.none { KeyLabels.isCovered(view, it) }, "no label is dimmed")

        // another context: the labels stay where they are
        publish('e'.code)
        repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        assertTrue(same(KeyLabels.targetsForTest(), want), "still labels do not follow the context")

        // new learned centers: the labels follow them
        learn(-3f)
        val want2 = learnedCentroids()
        assertFalse(same(want, want2))
        KeyLabels.changed()
        assertTrue(settle { same(KeyLabels.targetsForTest(), want2) }, "the labels follow new learned centers")

        // Move key labels on: the moving labels (the context's regions), and back
        KeyLabels.setEnabled(true)
        assertTrue(settle { !same(KeyLabels.targetsForTest(), want2) && KeyLabels.targetsForTest().isNotEmpty() }, "moving labels follow the context")
        KeyLabels.setEnabled(false)
        assertTrue(settle { same(KeyLabels.targetsForTest(), want2) }, "back to the learned centers")
    }

    @Test fun printedPlacesWithTheSwitchOffOrKeyTargetsOff() {
        setUp()
        KeyLabels.learnedStill = true; KeyLabels.setEnabled(false)
        assertTrue(settle { KeyLabels.targetsForTest().isNotEmpty() })
        KeyLabels.learnedStill = false; KeyLabels.setEnabled(false)
        assertTrue(settle { KeyLabels.targetsForTest().isEmpty() }, "the switch off: the printed places")
        assertFalse(KeyLabels.on)

        KeyLabels.learnedStill = true; KeyLabels.setEnabled(false)
        assertTrue(settle { KeyLabels.targetsForTest().isNotEmpty() })
        KeyPriors.setMode(TapMode.OFF); KeyLabels.setEnabled(false)
        assertFalse(KeyLabels.wanted(kb))
        assertTrue(settle { KeyLabels.targetsForTest().isEmpty() }, "key targets off: the printed places")
    }

    @Test fun theSettingIsReadWithTheOthers() {
        latinIME.prefs().edit { putString(KeyPriors.MODE_PREF, "free"); putBoolean(KeyPriors.LABELS_FREE_PREF, false); putBoolean(KeyLabels.LEARNED_PREF, false) }
        try {
            VbCollect.refreshConfig(latinIME)
            assertFalse(KeyLabels.enabled); assertFalse(KeyLabels.learnedStill)
            latinIME.prefs().edit { remove(KeyLabels.LEARNED_PREF) }
            VbCollect.refreshConfig(latinIME)
            assertTrue(KeyLabels.learnedStill, "nothing stored: on")
        } finally { latinIME.prefs().edit { remove(KeyPriors.MODE_PREF); remove(KeyPriors.LABELS_FREE_PREF); remove(KeyLabels.LEARNED_PREF) } }
    }
}
