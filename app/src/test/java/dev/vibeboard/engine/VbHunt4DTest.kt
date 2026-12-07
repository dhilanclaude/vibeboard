// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Bug hunt 4, area D: view recreated / hidden while a key or a long-press picture is held. Synthetic only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbHunt4DTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); SymbolPos.resetForTest()
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free"); putBoolean(VbTypingSettings.PREF_LIGHT_UP_PRESSED, true) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
    }

    @AfterTest fun after() {
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF); remove(VbTypingSettings.PREF_LIGHT_UP_PRESSED); remove(Settings.PREF_SHOW_NUMBER_ROW); remove(Settings.PREF_VB_NUMBER_KEYS) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); SymbolPos.resetForTest(); HitEngine.reset()
    }

    private var t = 400_000L
    private fun center(code: Int): Pair<Float, Float> { val k = ks.keyboard!!.getKey(code)!!; return Pair(k.x + k.width / 2f, k.y + k.height / 2f) }
    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun single(action: Int, x: Float, y: Float) {
        t += 20
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(t - 20, t, action, x, y, 0))
    }

    /** control: an ordinary long press (menu opens, hold picture on), the view is recreated while the finger is down: everything is released */
    @Test fun recreatingTheViewDuringAMenuLeavesNothingHeldOrLit() {
        SymbolPos.choice = SymbolKeys.PRINTED
        val oldKb = ks.keyboard!!
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu of e is open")
        assertEquals(SymbolKeys.PRINTED, SymbolPos.hold)
        ks.onCreateInputView(latinIME, true)
        idle(200)
        assertNull(SymbolPos.hold, "the long-press picture ended with the old view")
        assertTrue(oldKb.sortedKeys.none { it.vbHeld() }, "no key of the old (cached) keyboard stays lit")
    }

    /** a key held (pressed, not yet a long press) when the view is recreated: no key of the cached keyboard stays pressed */
    @Test fun recreatingTheViewWhileAKeyIsDownLeavesNothingLit() {
        val oldKb = ks.keyboard!!
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        assertTrue(oldKb.getKey('e'.code)!!.vbHeld())
        ks.onCreateInputView(latinIME, true)
        idle(200)
        assertTrue(oldKb.sortedKeys.none { it.vbHeld() }, "no key of the old (cached) keyboard stays lit")
    }

    /** control: the lift ends the long-press picture */
    @Test fun theLiftEndsTheLongPressPicture() {
        SymbolPos.choice = SymbolKeys.PRINTED
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        idle(1500)
        assertEquals(SymbolKeys.PRINTED, SymbolPos.hold)
        single(MotionEvent.ACTION_UP, x, y)
        idle(200)
        assertNull(SymbolPos.hold, "the lift ends the picture")
    }

    /** the view cancels every touch (cancelAllOngoingEvents: closing(), deallocateMemory()) while a long-press menu is open: the picture must end, as the menu does */
    @Test fun cancelAllOngoingEventsEndsTheLongPressPicture() {
        SymbolPos.choice = SymbolKeys.PRINTED
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        idle(1500)
        assertEquals(SymbolKeys.PRINTED, SymbolPos.hold)
        ks.mainKeyboardView!!.cancelAllOngoingEvents()
        idle(200)
        assertFalse(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu is closed")
        assertNull(SymbolPos.hold, "the picture of the long press ends when the view cancels every touch")
    }

    /** a settings change reloads the keyboard (new Key objects) while a key is down and the finger then lifts: nothing stays lit on either keyboard, no crash */
    @Test fun reloadingTheKeyboardUnderAFingerLeavesNothingLit() {
        val oldKb = ks.keyboard!!
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        assertTrue(oldKb.getKey('e'.code)!!.vbHeld())
        ks.reloadMainKeyboard()
        idle(100)
        single(MotionEvent.ACTION_UP, x, y)
        idle(200)
        assertTrue(oldKb.sortedKeys.none { it.vbHeld() }, "no key of the old keyboard stays lit")
        assertTrue(ks.keyboard!!.sortedKeys.none { it.vbHeld() }, "no key of the new keyboard is lit")
    }

    /** the same with a long-press menu open on the old keyboard */
    @Test fun reloadingTheKeyboardUnderAnOpenMenuLeavesNothingLitOrHeld() {
        SymbolPos.choice = SymbolKeys.PRINTED
        val oldKb = ks.keyboard!!
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel)
        ks.reloadMainKeyboard()
        idle(100)
        single(MotionEvent.ACTION_UP, x, y)
        idle(200)
        assertTrue(oldKb.sortedKeys.none { it.vbHeld() }, "no key of the old keyboard stays lit")
        assertNull(SymbolPos.hold, "the long-press picture ended")
    }

}
