// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.settings.oldDefaults
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Shift at the end of a word (VbShiftWordEndTest) with the real keyboard view, keyboard state and touch events: the strip shows the case Shift is in. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class, VbShadowFacilitator::class, ShadowBinaryDictionaryUtils::class])
class VbShiftWordEndTouchTest {
    private val ime = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val element get() = ks.keyboard?.mId?.element
    private val strip get() = ime.mInputLogic.mSuggestedWords.suggestedWordInfoList.map { it.word }
    private var now = 10_000L

    init { ks.onCreateInputView(ime, true); ks.reloadMainKeyboard() }

    private fun cancelTouches() { ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)) }

    @BeforeTest fun start() {
        cancelTouches()
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        FakeDictionary.reset()
        FakeDictionary.typing["hello"] = listOf(word("hello"), word("hellos", 900000), word("hell", 800000))
        ime.prefs().edit { clear(); oldDefaults() }
        ShadowInputMethodService.currentInputType = InputType.TYPE_CLASS_TEXT
        val ei = EditorInfo(); ei.inputType = InputType.TYPE_CLASS_TEXT
        ime.mHandler.onStartInput(ei, false); ime.mHandler.onStartInputView(ei, false)
        ks.updateShiftState(ime.currentAutoCapsState, null)
        settle()
    }

    @AfterTest fun end() { cancelTouches(); FakeDictionary.reset() }

    private fun settle() { repeat(4) { ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS) } }

    private fun touch(code: Int, action: Int) {
        val kb = ks.keyboard!!
        val key = (kb.getKey(code) ?: kb.getKey(Character.toUpperCase(code)))!!
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(now, now, action, key.x + key.width / 2f, key.y + key.height / 2f, 0))
    }

    private fun tap(code: Int, gap: Long = 600) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(gap)); now += gap
        touch(code, MotionEvent.ACTION_DOWN); now += 40; touch(code, MotionEvent.ACTION_UP)
    }

    private fun type(s: String) = s.forEach { tap(it.code); settle() }

    private val plain = listOf("hello", "hello", "hellos", "hell")
    private val capitalized = listOf("hello", "Hello", "Hellos", "Hell")
    private val capitals = listOf("hello", "HELLO", "HELLOS", "HELL")

    /** one tap, a double tap, a third tap; two slow taps */
    private fun presses() {
        assertEquals(plain, strip)
        tap(KeyCode.SHIFT); settle()
        assertEquals(KeyboardElement.ALPHABET_MANUAL_SHIFTED, element)
        assertEquals(capitalized, strip)
        tap(KeyCode.SHIFT, 1500); settle()
        assertEquals(KeyboardElement.ALPHABET, element, "a slow second press turns Shift off")
        assertEquals(plain, strip)
        tap(KeyCode.SHIFT, 1500); tap(KeyCode.SHIFT, 100); settle()
        assertEquals(KeyboardElement.ALPHABET_SHIFT_LOCKED, element)
        assertEquals(capitals, strip)
        tap(KeyCode.SHIFT, 1500); settle()
        assertEquals(KeyboardElement.ALPHABET, element)
        assertEquals(plain, strip)
    }

    @Test fun `a word just typed`() {
        type("hello")
        presses()
        tap(KeyCode.SHIFT, 1500); tap(' '.code); settle()                  // Space at once, before the strip has changed
        assertEquals("Hello ", ShadowInputMethodService.text)
    }

    @Test fun `a word gone back to`() {
        type("hello "); tap(KeyCode.DELETE); settle()
        assertEquals("hello", ShadowInputMethodService.text)
        presses()
        tap(KeyCode.SHIFT, 1500); tap(KeyCode.SHIFT, 100); tap(' '.code); settle()
        assertEquals("HELLO ", ShadowInputMethodService.text)
    }

    @Test fun `the cursor inside a word gone back to`() {
        type("the hello so ")
        val end = ShadowInputMethodService.selectionEnd
        ShadowInputMethodService.selectionStart = 6; ShadowInputMethodService.selectionEnd = 6
        ime.onUpdateSelection(end, end, 6, 6, ShadowInputMethodService.composingStart, ShadowInputMethodService.composingEnd); settle()
        presses()
        tap(KeyCode.SHIFT, 1500); settle()
        assertEquals(capitalized, strip)
        ime.pickSuggestionManually(ime.mInputLogic.mSuggestedWords.suggestedWordInfoList.first { it.word == "Hello" }); settle()
        assertEquals("the Hello so ", ShadowInputMethodService.text)
    }
}
