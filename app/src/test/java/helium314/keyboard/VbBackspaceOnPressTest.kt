// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.view.MotionEvent
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Backspace deletes at touch-down (vb_backspace_on_press), through real touch events and PointerTracker. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowLooper::class,
])
class VbBackspaceOnPressTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val text get() = ShadowInputMethodService.text

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear() }
        type("hello world")
        assertEquals("hello world", text)
    }

    @AfterTest fun releasePointers() {
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
    }

    private var t = 100_000L

    private fun touch(code: Int, action: Int, dx: Float = 0f) {
        val key = ks.keyboard!!.getKey(code)!!
        t += 120
        val me = MotionEvent.obtain(t - 60, t, action, key.x + key.width / 2f + dx, key.y + key.height / 2f, 0)
        ks.mainKeyboardView!!.onTouchEvent(me)
    }

    private fun type(s: String) = s.forEach { touch(it.code, MotionEvent.ACTION_DOWN); touch(it.code, MotionEvent.ACTION_UP) }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun down() = touch(KeyCode.DELETE, MotionEvent.ACTION_DOWN)
    private fun up() = touch(KeyCode.DELETE, MotionEvent.ACTION_UP)

    @Test fun `a tap deletes one character at touch-down and nothing at lift`() {
        down()
        assertEquals("hello worl", text)
        idle(60)
        up()
        assertEquals("hello worl", text)
        idle(1000)
        assertEquals("hello worl", text)
    }

    @Test fun `a hold goes on by words once the repeat starts, and the lift deletes nothing more`() {
        down()
        assertEquals("hello worl", text)
        idle(280)
        assertEquals("hello worl", text) // before the long-press delay (300 ms) nothing more goes
        idle(40)
        assertEquals("hello ", text) // at 300 ms: the word under the cursor
        idle(150)
        assertEquals("", text) // a word per 140 ms or more
        up()
        assertEquals("", text)
        idle(1000)
        assertEquals("", text)
    }

    @Test fun `word deletion starts when the key long-press delay elapses, whatever it is set to`() {
        latinIME.prefs().edit { putInt(helium314.keyboard.latin.settings.Settings.PREF_KEY_LONGPRESS_TIMEOUT, 600) }
        down()
        idle(550)
        assertEquals("hello worl", text) // not at the stock repeat delay of 400 ms, nor before 600
        idle(70)
        assertEquals("hello ", text)
        up()
    }

    @Test fun `with words off the stock repeat delay stays`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HOLD_BACKSPACE_WORDS, false) }
        down()
        idle(380)
        assertEquals("hello worl", text)
        idle(60)
        assertTrue(text.length < 10, text)
        up()
    }

    @Test fun `a hold with words off goes on by characters`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HOLD_BACKSPACE_WORDS, false) }
        down()
        assertEquals("hello worl", text)
        idle(300)
        assertEquals("hello worl", text)
        idle(160)
        assertTrue(text.length in 6..9, text) // single characters, not a word
        val during = text.length
        idle(200)
        assertTrue(text.length < during, text)
        up()
        val after = text
        idle(1000)
        assertEquals(after, text)
    }

    @Test fun `a cancelled touch keeps the deleted character and stops`() {
        down()
        assertEquals("hello worl", text)
        idle(100)
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        idle(2000)
        assertEquals("hello worl", text)
    }

    @Test fun `switched off the character goes when the finger lifts`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_BACKSPACE_ON_PRESS, false) }
        down()
        assertEquals("hello world", text)
        idle(60)
        up()
        assertEquals("hello worl", text)
        idle(1000)
        assertEquals("hello worl", text)
    }

    @Test fun `a selection goes at touch-down`() {
        ShadowInputMethodService.selectionStart = 5
        ShadowInputMethodService.selectionEnd = 11
        latinIME.onUpdateSelection(11, 11, 5, 11, -1, -1)
        down()
        assertEquals("hello", text)
        up()
        idle(1000)
        assertEquals("hello", text)
    }

    @Test fun `on the symbols layout too`() {
        touch(KeyCode.SYMBOL_ALPHA, MotionEvent.ACTION_DOWN); touch(KeyCode.SYMBOL_ALPHA, MotionEvent.ACTION_UP)
        assertTrue(!ks.keyboard!!.mId.element.isAlphabet, ks.keyboard!!.mId.element.toString())
        down()
        assertEquals("hello worl", text)
        up()
        assertEquals("hello worl", text)
        down()
        idle(320)
        assertEquals("hello ", text) // held on the symbols layout: words as well
        up()
    }

    @Test fun `a swipe that starts on Backspace keeps the character deleted at touch-down`() {
        down()
        assertEquals("hello worl", text)
        for (i in 1..12) touch(KeyCode.DELETE, MotionEvent.ACTION_MOVE, -40f * i)
        touch(KeyCode.DELETE, MotionEvent.ACTION_UP, -480f)
        assertTrue(text.length <= 10, text)
        assertTrue(!text.startsWith("hello world"), text)
    }
}
