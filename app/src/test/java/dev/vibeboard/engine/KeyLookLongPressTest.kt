// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.typing.VbTypingSettings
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
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Light up keys while pressed" through real touch events and PointerTracker, with "Long-press symbols use" = printed keys: while the press could still be a tap the key a tap would
 * type is lit; when the press becomes a long press, the lit key switches to the key whose long-press menu opened (the printed key here), and stays on it while the finger is in the
 * menu; it goes out at the lift. Where both keys are the same, nothing changes. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLookLongPressTest {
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
    }

    @AfterTest fun after() {
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF); remove(VbTypingSettings.PREF_LIGHT_UP_PRESSED) }
        KeyViz.setLitRegions(false)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); SymbolPos.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private fun sure(code: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.99 else 0.0 }, 0.0, 1)

    private fun setUp() {
        HitEngine.install(OffsetTable(sig, kg.keys.map {
            val al = Character.isLetterOrDigit(it.code)
            KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f else 0f, if (al) ((it.code % 3) - 1) * 2f else 0f, 50, 0f)
        }, emptyList()))
        KeyPriors.setMode(TapMode.FREE)
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setTouchForTest(sig, touch)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure('s'.code), touch, kg, offsets = HitEngine.tableFor(sig)))
        SymbolPos.choice = SymbolKeys.PRINTED
    }

    private class Spot(val x: Int, val y: Int, val tap: Key, val printed: Key)

    private fun spots(): List<Spot> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = ArrayList<Spot>()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) {
            d.vbRefresh()
            val tap = d.detectHitKey(x, y) ?: continue
            val printed = KeyDetector.stockKeyAt(kb, x, y) ?: continue
            if (SymbolPos.swappable(tap) && SymbolPos.swappable(printed) && tap.popupKeys != null && printed.popupKeys != null) out += Spot(x, y, tap, printed)
        }
        return out
    }

    private var t = 200_000L
    private fun touch(action: Int, x: Int, y: Int) {
        t += 20
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(t - 20, t, action, x.toFloat(), y.toFloat(), 0))
    }
    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @Test fun theLitKeySwitchesToTheKeyWhoseMenuOpenedAtTheLongPress() {
        setUp()
        val s = spots()
        val moved = assertNotNull(s.firstOrNull { it.tap !== it.printed }, "the test needs a point where the tap's key and the printed key differ")
        // down: the key a tap would type is lit, the printed key is not
        touch(MotionEvent.ACTION_DOWN, moved.x, moved.y)
        assertTrue(moved.tap.vbHeld(), "while the press could still be a tap, the tap's key ${moved.tap.code.toChar()} is lit")
        assertFalse(moved.printed.vbHeld())
        // the long press: the menu of the printed key opens, the highlight is on that key
        idle(1500)
        assertEquals(SymbolKeys.PRINTED, SymbolPos.hold, "the long press went by the printed keys")
        assertTrue(moved.printed.vbHeld(), "at the long press the lit key is the key whose menu opened (${moved.printed.code.toChar()})")
        assertFalse(moved.tap.vbHeld(), "the tap's key is no longer lit")
        // the lift: nothing lit
        touch(MotionEvent.ACTION_UP, moved.x, moved.y)
        idle(200)
        assertFalse(moved.printed.vbHeld() || moved.tap.vbHeld(), "nothing is lit after the lift")
    }

    @Test fun whereTheTapKeyAndTheLongPressKeyAreTheSameNothingChanges() {
        setUp()
        val same = assertNotNull(spots().firstOrNull { it.tap === it.printed })
        touch(MotionEvent.ACTION_DOWN, same.x, same.y)
        assertTrue(same.tap.vbHeld())
        idle(1500)
        assertTrue(same.tap.vbHeld(), "the same key stays lit while its menu is open")
        touch(MotionEvent.ACTION_UP, same.x, same.y)
        idle(200)
        assertFalse(same.tap.vbHeld())
    }

    @Test fun withTheSettingOffNothingIsLitAndTheKeysArePressedAsBefore() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LIGHT_UP_PRESSED, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        setUp()
        val moved = assertNotNull(spots().firstOrNull { it.tap !== it.printed })
        touch(MotionEvent.ACTION_DOWN, moved.x, moved.y)
        idle(1500)
        assertFalse(moved.printed.vbHeld(), "no menu highlight without the setting: the menu's key is released as it always was")
        touch(MotionEvent.ACTION_UP, moved.x, moved.y)
        idle(200)
        assertFalse(moved.tap.vbHeld())
    }
}
