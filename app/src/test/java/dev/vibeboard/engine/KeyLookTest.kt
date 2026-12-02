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
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Light up keys while pressed" (vb_light_up_pressed) with its shape (vb_light_up_shape: the key's resized area, or the printed key) and "Show the space bar's background"
 * (vb_space_bar_background): drawing only. Neither the lit key nor the regions made for it change a key decision (synthetic numbers only).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLookTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyViz.traceTap = null   // (another test may leave a tap on the trace: the regions would then be reported as made from two functions)
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() {
        KeyViz.setLitRegions(false); KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = dev.vibeboard.engine.decode.TapMode.PROTECTED
        KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(c: Char): Key = kb.getKey(c.code)!!

    @Test fun theLitColorIsTheKeyTextColorAtAboutFortyPercent() {
        assertEquals(0x66FFFFFF, KeyLook.litColor(0xFFFFFFFF.toInt()))
        assertEquals(0x66202020, KeyLook.litColor(0xFF202020.toInt()))
        assertEquals(0x66202020, KeyLook.litColor(0x10202020), "the text color's own alpha is ignored")
        assertEquals(6f * 3f, KeyLook.litRadius(3f, 200, 150))
        assertEquals(10f, KeyLook.litRadius(3f, 20, 150), "never more than half the shorter side")
    }

    @Test fun whichKeysAreLit() {
        // setting on, held, ordinary key: lit
        assertTrue(KeyLook.lit(setting = true, held = true, isSpacer = false, isSpaceBar = false, spaceBarBackground = true))
        assertTrue(KeyLook.lit(true, true, false, false, false), "an ordinary key is lit whatever the space bar background setting says")
        // not on, not held, a spacer
        assertFalse(KeyLook.lit(false, true, false, false, true)); assertFalse(KeyLook.lit(true, false, false, false, true)); assertFalse(KeyLook.lit(true, true, true, false, true))
        // the space bar: lit with its background, not lit without it (the owner hid it)
        assertTrue(KeyLook.lit(true, true, false, true, true)); assertFalse(KeyLook.lit(true, true, false, true, false))
    }

    @Test fun aHeldKeyIsOnlyTheKeyThatWasPressedAndTwoFingersLightTwoKeys() {
        val a = key('a'); val l = key('l'); val s = key('s')
        assertFalse(a.vbHeld()); assertFalse(l.vbHeld())
        a.onPressed(); l.onPressed()
        assertTrue(a.vbHeld() && l.vbHeld()); assertFalse(s.vbHeld(), "only the pressed keys")
        a.onReleased(); assertFalse(a.vbHeld()); assertTrue(l.vbHeld())
        l.onReleased(); assertFalse(l.vbHeld())
    }

    private fun decisions(d: KeyDetector, n: Int, seed: Int): List<Int?> {
        val rnd = Random(seed)
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        return (0 until n).map { d.vbRefresh(); d.detectHitKey(rnd.nextInt(w), rnd.nextInt(h))?.code }
    }

    @Test fun neitherTheLitKeyNorItsRegionsChangeADecision() {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        // Free, learned centers a few px off the printed ones and a prior sure of 's': the regions of the letters differ from the printed cells
        HitEngine.install(OffsetTable(g.profile.signature, kg.keys.map {
            val al = Character.isLetterOrDigit(it.code)
            KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f else 0f, if (al) ((it.code % 3) - 1) * 2f else 0f, 50, 0f)
        }, emptyList()))
        KeyPriors.setMode(dev.vibeboard.engine.decode.TapMode.FREE)
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setTouchForTest(g.profile.signature, touch)
        val sure = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == 's'.code) 0.99 else 0.0 }, 0.0, 1)
        val snap = KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, sure, touch, kg, offsets = HitEngine.tableFor(g.profile.signature))
        KeyPriors.publishForTest(snap)
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val before = decisions(d, 3000, 7)
        assertTrue(before.toSet().size > 10)
        // the settings on, both shapes, the regions made for the lit key, every key held
        for (shape in listOf(dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_REGION, dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_PRINTED)) {
            KeyViz.setLitRegions(shape == dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_REGION)
            val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
            val sh = dev.vibeboard.testing.retryRandomSelfCheck { KeyBorders.build(kb, KeyViz.keyIndex(kb), HitEngine.keyHitFor(kb), snap, w, h, 0, 0, false, KeyBorders.plainLook(2f)) }   // (the build's own self-check is random: see retryRandomSelfCheck)
            assertNotNull(sh, "the regions of the keys")
            assertTrue(VbTouch.mapKey('s'.code) in sh.pathCode, "the key s has a region of its own")
            assertFalse(VbTouch.mapKey(' '.code) in sh.pathCode, "the space bar has none: a lit or bare space bar never uses one")
            for (k in kb.sortedKeys) k.onPressed()
            val during = decisions(KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }, 3000, 7)
            for (k in kb.sortedKeys) k.onReleased()
            assertEquals(before, during, "shape $shape: the decisions are those of a keyboard that lights nothing")
        }
    }

    @Test fun withTheKeyTargetsOffTheRegionIsThePrintedKey() {
        // no context, the printed cells: a region (if one is made) belongs to its own key and the pressed key is the one the detector decides
        KeyPriors.enabled = false
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val k = key('g')
        d.vbRefresh()
        assertSame(k, d.detectHitKey(k.hitBox.centerX(), k.hitBox.centerY()), "a touch in the middle of a printed key gets that key")
        assertEquals(null, KeyViz.litPath(android.view.View(latinIME), kb, k), "no picture of the key targets: the lit key falls back to the printed rectangle")
    }
}
