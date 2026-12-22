// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.TapWordEnd
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** "Tap in a word goes to its end" (vb_tap_word_end, TapWordEnd): a tap inside a word puts the cursor at the word's end, unless it was at that end already. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbTapWordEndTest : VbInputHarness() {
    private fun on() { latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_TAP_WORD_END, true) }; setText(text) }

    /** a tap in the text: a while after anything else, the editor puts the cursor at [pos] and tells the keyboard */
    private fun tap(pos: Int) { ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); setCursorPosition(pos) }

    private val cursor get() = selectionStart.also { assertEquals(it, selectionEnd, "no selection") }

    @Test fun `off by default the cursor stays where the tap put it`() {
        setText("hello world")
        tap(2)
        assertEquals(2, cursor)
    }

    @Test fun `a tap inside a word goes to its end, a second tap in it stays where it lands`() {
        setText("hello world"); on()
        tap(2)
        assertEquals(5, cursor, "he|llo: the end of hello")
        tap(2)
        assertEquals(2, cursor, "the cursor was at the end of hello: the tap stays")
        tap(8)
        assertEquals(11, cursor, "wo|rld: another word, its end")
        assertEquals("hello world", text, "the text is untouched")
    }

    @Test fun `typing at the new place continues the word`() {
        setText("hello world"); on()
        tap(2)
        type("s")
        assertEquals("hellos world", text)
    }

    @Test fun `at the start or end of a word, between words or in an empty field nothing moves`() {
        setText("hello  world"); on()
        tap(7); assertEquals(7, cursor, "the start of world")
        tap(2); assertEquals(5, cursor)
        tap(12); assertEquals(12, cursor, "the end of world")
        tap(6); assertEquals(6, cursor, "between the two spaces")
    }

    @Test fun `a word with an apostrophe is one word`() {
        setText("I don't know"); on()
        tap(4)
        assertEquals(7, cursor, "do|n't: the end of don't")
    }

    @Test fun `a move right after another is a drag of the cursor handle and is left alone`() {
        setText("hello world"); on()
        tap(1)
        assertEquals(5, cursor)
        ShadowSystemClock.advanceBy(Duration.ofMillis(50)); setCursorPosition(8)
        assertEquals(8, cursor, "50 ms after the previous move: a drag")
        ShadowSystemClock.advanceBy(Duration.ofMillis(TapWordEnd.AFTER_KEYBOARD_MS)); setCursorPosition(1)
        assertEquals(5, cursor, "a pause long enough (also since the keyboard's own move to the end): a tap again")
    }

    @Test fun `a move right after the keyboard wrote is the editor's and is left alone`() {
        setText("hello world "); on()
        type("x")
        setCursorPosition(2)   // at once: the editor's reaction, not a tap
        assertEquals(2, cursor)
        tap(8)
        assertEquals(11, cursor, "later: a tap")
    }

    @Test fun `a move of one character (an arrow key, a handle step) is left alone`() {
        setText("hello world"); on()
        tap(2); assertEquals(5, cursor)
        tap(4); assertEquals(4, cursor, "from the end of hello, one back: stays (and the end was there anyway)")
        tap(9); assertEquals(11, cursor)
        tap(10); assertEquals(10, cursor, "one character from 11: stays")
    }

    @Test fun `a quick tap in another word and back again goes to each word's end`() {
        setText("hello world"); on()
        tap(2)
        assertEquals(5, cursor)
        // past the drag limit, but less than AFTER_KEYBOARD_MS after the keyboard's own move to the end of hello: that move is no write the next tap is the news of
        ShadowSystemClock.advanceBy(Duration.ofMillis(TapWordEnd.DRAG_MS + 20)); setCursorPosition(8)
        assertEquals(11, cursor, "wo|rld right after: the end of world")
        ShadowSystemClock.advanceBy(Duration.ofMillis(TapWordEnd.DRAG_MS + 20)); setCursorPosition(2)
        assertEquals(5, cursor, "and back to he|llo: the end of hello")
    }

    /** the field gains focus with the cursor at [pos] (the tap on the field that brings the keyboard up); [restarting]: the same field's input restarts instead */
    private fun focus(value: String, pos: Int, restarting: Boolean = false) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        ShadowInputMethodService.text = value
        selectionStart = pos; selectionEnd = pos
        val ei = android.view.inputmethod.EditorInfo().apply {
            inputType = ShadowInputMethodService.currentInputType; imeOptions = ShadowInputMethodService.currentImeOptions; initialSelStart = pos; initialSelEnd = pos
        }
        latinIME.mHandler.onStartInput(ei, restarting)
        latinIME.mHandler.onStartInputView(ei, restarting)
        handleMessages()
    }

    @Test fun `the tap that brings the keyboard up inside a word goes to its end`() {
        on()
        focus("hello world", 2)
        assertEquals(5, cursor, "he|llo when the field gains focus: the end of hello")
        focus("hello world", 8)
        assertEquals(11, cursor)
        focus("hello world", 6)
        assertEquals(6, cursor, "the start of world: stays")
        focus("hello world", 5)
        assertEquals(5, cursor, "the end of hello: stays")
        assertEquals("hello world", text, "the text is untouched")
        focus("hello world", 2)
        type("s")
        assertEquals("hellos world", text, "typing continues the word at its end")
    }

    @Test fun `a restart of the same field or the setting off leaves the cursor where it is`() {
        on()
        focus("hello world", 8)
        assertEquals(11, cursor)
        focus("hello world", 2, restarting = true)
        assertEquals(2, cursor, "the same field restarts its input (no tap): stays")
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_TAP_WORD_END, false) }
        focus("hello world", 2)
        assertEquals(2, cursor, "off: stays")
    }
}
