// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.latin.InputAttributes
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Learned key positions belong to the normal full-width portrait keyboard only: in landscape, one-handed, split and floating modes (and any keyboard much narrower than the display) the keys
 * keep their printed cells: no learned targets, no priors, no shapes, no moving labels, no personal hit regions; the same keyboard in portrait is unchanged. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyStandardGeometryTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        VbTouch.standardForTest = null
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        VbTouch.standardForTest = null
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!

    private fun profile(landscape: Boolean = false, one: Int = 0, split: Boolean = false, floating: Boolean = false) =
        Profile.of(landscape, 1080, 700, 108f, 138f, "qwerty", one, split, floating)

    @Test fun onlyTheNormalFullWidthPortraitKeyboardIsStandard() {
        assertTrue(VbTouch.isStandard(profile(), 1080, 700, 1080), "portrait, full width")
        assertTrue(VbTouch.isStandard(profile(), 864, 700, 1080), "80 percent of the display (insets)")
        assertTrue(VbTouch.isStandard(profile(), 948, 700, 1080), "a keyboard built with stale insets is still the normal one")
        assertFalse(VbTouch.isStandard(profile(landscape = true), 2400, 540, 2400), "landscape")
        assertFalse(VbTouch.isStandard(profile(one = 1), 1080, 700, 1080), "one-handed left")
        assertFalse(VbTouch.isStandard(profile(one = 2), 1080, 700, 1080), "one-handed right")
        assertFalse(VbTouch.isStandard(profile(split = true), 1080, 700, 1080), "split")
        assertFalse(VbTouch.isStandard(profile(floating = true), 1080, 700, 1080), "floating")
        assertFalse(VbTouch.isStandard(profile(), 700, 700, 1080), "a mode added later that makes the keyboard narrow")
    }

    /** the application context's configuration can be stale for a while after a rotation (it said portrait in 7 of 10 landscape episodes of a soak): it must never decide alone */
    @Test fun repeatedRotationsWithAStaleApplicationConfigurationAreLandscapeEveryTime() {
        val port = android.content.res.Configuration.ORIENTATION_PORTRAIT; val land = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        repeat(6) { i ->
            // landscape: the keyboard view knows (its own configuration), or the keyboard's shape says so, while the application context still says portrait
            assertTrue(VbTouch.isLandscape(land, port, 2400, 540), "round $i: the view says landscape")
            assertTrue(VbTouch.isLandscape(null, port, 2400, 540), "round $i: no view, the keyboard is 4.4 times as wide as high")
            assertTrue(VbTouch.isLandscape(port, port, 2400, 540), "round $i: both configurations stale, the keyboard's shape decides")
            assertFalse(VbTouch.isStandard(profile(), 2400, 540, 1080, VbTouch.isLandscape(port, port, 2400, 540)), "round $i: landscape keeps printed cells and learns nothing")
            // and portrait again: the same inputs the other way round are standard
            assertFalse(VbTouch.isLandscape(port, land, 1080, 700), "round $i: portrait with a stale landscape application context")
            assertTrue(VbTouch.isStandard(profile(), 1080, 700, 1080, VbTouch.isLandscape(port, land, 1080, 700)), "round $i: portrait restored")
        }
    }

    /**
     * Review 3: the shape rule (keyboard wider than three times its height = landscape) called a FLAT PORTRAIT keyboard landscape and switched every learner off for it: the height setting goes
     * down to 30 percent (a phone's keyboard is 1.6 times as wide as high at 100 percent, so 3 times at about 54 percent), and a tablet's default keyboard is 2.5 times as wide as high.
     */
    @Test fun aFlatPortraitKeyboardIsStillPortraitAndStandard() {
        val port = android.content.res.Configuration.ORIENTATION_PORTRAIT; val land = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        latinIME.prefs().edit { putFloat("keyboard_height_scale_false_false", 0.35f) }
        try {
            Settings.getInstance().loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(EditorInfo(), false, latinIME.packageName))
            ks.reloadMainKeyboard()
            val flat = ks.keyboard!!
            assertTrue(flat.mOccupiedWidth > 3 * flat.mOccupiedHeight, "the setting makes the keyboard more than 3 times as wide as high: ${flat.mOccupiedWidth}x${flat.mOccupiedHeight}")
            assertFalse(VbTouch.landscapeNow(flat), "portrait at a 35 percent height is not landscape")
            assertTrue(VbTouch.standardGeometry(flat), "and it learns as the standard keyboard does")
        } finally {
            latinIME.prefs().edit { remove("keyboard_height_scale_false_false") }
            Settings.getInstance().loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(EditorInfo(), false, latinIME.packageName))
            ks.reloadMainKeyboard()
        }
    }

    @Test fun theShapeRuleNeedsTheDisplayToCallAKeyboardLandscape() {
        val port = android.content.res.Configuration.ORIENTATION_PORTRAIT; val land = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // the pure rule with real numbers: a phone at 40 percent, a tablet at 80 percent, both portrait (the display's short side is the keyboard's width)
        assertFalse(VbTouch.isLandscape(port, port, 1080, 267, 1080), "phone, 40 percent height")
        assertFalse(VbTouch.isLandscape(port, land, 1080, 267, 1080), "phone, 40 percent height, stale landscape application context")
        assertFalse(VbTouch.isLandscape(port, port, 1600, 530, 1600), "tablet, portrait, 80 percent height")
        // landscape stays landscape: by the view, and by the shape when both configurations are stale (the keyboard is wider than the display's short side)
        assertTrue(VbTouch.isLandscape(land, port, 2264, 467, 1080))
        assertTrue(VbTouch.isLandscape(port, port, 2264, 467, 1080), "both stale: the keyboard is wider than the short side")
        assertTrue(VbTouch.isLandscape(null, port, 2264, 467, 1080))
        assertTrue(VbTouch.isLandscape(port, port, 2400, 540), "no display known: the shape alone, as before")
    }

    private fun tapMap(): List<Key?> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) { d.vbRefresh(); out.add(d.detectHitKey(x, y)) }
        return out
    }
    private fun printedMap(): List<Key?> {
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) out.add(KeyDetector.stockKeyAt(kb, x, y))
        return out
    }

    private fun learn() {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        HitEngine.install(OffsetTable(g.profile.signature, kg.keys.map {
            val al = Character.isLetterOrDigit(it.code)
            KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f else 0f, if (al) ((it.code % 3) - 1) * 2f else 0f, 50, 0f)
        }, emptyList()))
        KeyPriors.setMode(TapMode.FREE); KeyLabels.setEnabled(true)
        KeyPriors.setTouchForTest(g.profile.signature, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0))
    }

    @Test fun inAnyOtherGeometryTheDecisionsArePrintedCellsAndNothingMovesOrIsLearned() {
        learn()
        val printed = printedMap()
        val moved = tapMap().indices.count { tapMap()[it] !== printed[it] }
        assertTrue(moved > 0, "portrait: the learned centers move some touches ($moved), else the test proves nothing")
        assertTrue(KeyPriors.applicable(kb) && KeyLabels.wanted(kb) && HitEngine.keyHitFor(kb) != null && KeyPriors.zeroFor(kb) != null)
        for (mode in 0..1) {
            VbTouch.standardForTest = false                      // landscape, one-handed, split, floating or any mode with another width
            val t = tapMap()
            assertEquals(0, t.indices.count { t[it] !== printed[it] }, "not standard: every touch is the printed key")
            assertFalse(KeyPriors.applicable(kb), "no priors, no shapes")
            assertFalse(KeyLabels.wanted(kb), "no moving labels")
            assertNull(HitEngine.keyHitFor(kb), "no personal hit regions")
            assertNull(KeyPriors.zeroFor(kb), "no learned targets, posture or function-key targets")
            VbTouch.standardForTest = null                      // back to portrait: everything is as it was (nothing was lost)
            assertEquals(moved, tapMap().indices.count { tapMap()[it] !== printed[it] }, "portrait restored exactly")
            assertTrue(KeyPriors.applicable(kb) && KeyLabels.wanted(kb) && HitEngine.keyHitFor(kb) != null)
        }
    }
}
