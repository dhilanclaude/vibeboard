// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.composingEnd
import helium314.keyboard.ShadowInputMethodService.Companion.composingStart
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.common.Constants
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
/** Bug hunt, area D: selections, cursor moves, late editor callbacks, field types, paste, backspace across selections. */
class VbHunt2DTest : VbInputHarness() {
    private val originalAsync = ShadowInputMethodService.asyncBatch
    @AfterTest fun restore() { ShadowInputMethodService.asyncBatch = originalAsync }

    private val composingNow get() = ShadowInputMethodService.composingText

    /** the user selects [s, e] in the app; the editor reports it with the composing span it has */
    private fun select(s: Int, e: Int = s) {
        val os = selectionStart; val oe = selectionEnd
        selectionStart = s; selectionEnd = e
        latinIME.onUpdateSelection(os, oe, s, e, composingStart, composingEnd)
        handleMessages()
    }

    /** a key without delivering editor callbacks afterwards */
    private fun raw(c: Char) { latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(c.code)) }
    private fun rawBackspace() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
    }
    private fun enter() = key(Constants.CODE_ENTER)
    private fun teh() { FakeDictionary.typing["teh"] = listOf(word("the", 700000), word("tea", 400000)) }

    // ---------- selection replacement ----------

    @Test fun `typing over a selected word`() {
        setText("hello world"); select(6, 11)
        type("x")
        assertEquals("hello x", text)
    }

    @Test fun `typing a word over a selection keeps composing it`() {
        setText("hello world"); select(6, 11)
        type("xy")
        assertEquals("hello xy", text)
        assertEquals(8, selectionStart)
    }

    @Test fun `a space over a selection`() {
        setText("hello world"); select(6, 11)
        key(' '.code)
        assertEquals("hello  ", text)
    }

    @Test fun `select all and type`() {
        setText("hello world"); select(0, 11)
        type("a")
        assertEquals("a", text.lowercase())
    }

    @Test fun `selection across the middle of two words`() {
        setText("hello world"); select(2, 8)
        type("x")
        assertEquals("hexrld", text)
        type("y")
        assertEquals("hexyrld", text)
    }

    @Test fun `backspace deletes a selection once, then single characters`() {
        setText("hello world"); select(6, 11)
        backspace()
        assertEquals("hello ", text)
        backspace()
        assertEquals("hello", text)
        type("x")
        assertEquals("hellox", text)
    }

    @Test fun `backspace over a selection that is a composing region`() {
        setText("")
        type("hello"); select(0, 5)
        backspace()
        assertEquals("", text)
        type("a")
        assertEquals("a", text.lowercase())
    }

    @Test fun `backspace over a selection that starts inside the composing word`() {
        setText("hello world"); select(3, 9)
        backspace()
        assertEquals("helld", text)
        type("x")
        assertEquals("helxld", text)
    }

    @Test fun `inline autocomplete selects the rest of a typed word, next letter replaces it`() {
        setText("wiki/")
        type("dis")
        // the editor completes the word and selects the completion; it drops the composing span
        ShadowInputMethodService.text = "wiki/dissemble"
        selectionStart = 8; selectionEnd = 14; composingStart = -1; composingEnd = -1
        latinIME.onUpdateSelection(8, 8, 8, 14, -1, -1)
        handleMessages()
        type("s")
        assertEquals("wiki/diss", text)
        type("e")
        assertEquals("wiki/disse", text)
    }

    @Test fun `inline autocomplete selection that keeps the composing span`() {
        setText("wiki/")
        type("dis")
        ShadowInputMethodService.text = "wiki/dissemble"
        selectionStart = 8; selectionEnd = 14; composingStart = 5; composingEnd = 14
        latinIME.onUpdateSelection(8, 8, 8, 14, 5, 14)
        handleMessages()
        type("s")
        assertEquals("wiki/diss", text)
    }

    // ---------- cursor moves and resume ----------

    @Test fun `move into a word and type`() {
        setText("hello world"); setCursorPosition(3)
        type("x")
        assertEquals("helxlo world", text)
        type("y")
        assertEquals("helxylo world", text)
        backspace()
        assertEquals("helxlo world", text)
    }

    @Test fun `a space typed at the end of a resumed word`() {
        setText("hello world"); setCursorPosition(5)
        key(' '.code)
        assertEquals("hello  world", text)
        assertEquals(6, selectionStart)
    }

    @Test fun `move away and back then continue`() {
        setText("foo bar"); setCursorPosition(1); setCursorPosition(7)
        type(" baz")
        assertEquals("foo bar baz", text)
    }

    @Test fun `move while composing then type at the new place`() {
        setText("")
        type("abc"); setCursorPosition(0)
        type("x")
        assertEquals("xabc", text)
        setCursorPosition(4)
        type("y")
        assertEquals("xabcy", text)
    }

    @Test fun `backspace in the middle of a resumed word`() {
        setText("hello"); setCursorPosition(2)
        backspace(); assertEquals("hllo", text)
        backspace(); assertEquals("llo", text)
        type("e"); assertEquals("ello", text)
    }

    @Test fun `autocorrection is not reverted by backspace after the cursor was moved away and back`() {
        teh()
        setText("")
        type("teh ")
        assertEquals("the ", text)
        setCursorPosition(1); setCursorPosition(4)
        backspace()
        assertEquals("the", text)
    }

    @Test fun `autocorrection is not reverted by backspace after a paste`() {
        teh()
        setText("")
        type("teh ")
        assertEquals("the ", text)
        latinIME.onTextInput("x"); handleMessages()
        backspace()
        assertEquals("the ", text)
    }

    // ---------- late editor callbacks (the editor tells about a batch after the next key) ----------

    @Test fun `typing fast, the editor tells afterwards`() {
        ShadowInputMethodService.asyncBatch = true
        setText("")
        "hello world".forEach { raw(it) }
        handleMessages()
        assertEquals("hello world", text)
    }

    @Test fun `typing fast with a backspace in between, updates late`() {
        ShadowInputMethodService.asyncBatch = true
        setText("")
        raw('a'); raw('b'); rawBackspace(); raw('c')
        handleMessages()
        assertEquals("ac", text)
    }

    @Test fun `one update delivered after every other key`() {
        ShadowInputMethodService.asyncBatch = true
        setText("")
        "hello there friend".forEachIndexed { i, c -> raw(c); if (i % 2 == 1) deliverEditorUpdates() }
        handleMessages()
        assertEquals("hello there friend", text)
    }

    @Test fun `autocorrect while the updates are late`() {
        ShadowInputMethodService.asyncBatch = true
        teh()
        setText("")
        "teh ".forEach { raw(it) }
        handleMessages()
        assertEquals("the ", text)
        "teh ".forEach { raw(it) }
        handleMessages()
        assertEquals("the the ", text)
    }

    @Test fun `a cursor move while updates of earlier keys are late`() {
        ShadowInputMethodService.asyncBatch = true
        setText("")
        "abc def".forEach { raw(it) }
        // the user taps into the first word before the editor told about the typing
        val os = selectionStart
        selectionStart = 1; selectionEnd = 1
        ShadowInputMethodService.pendingUpdates.add(intArrayOf(os, os, 1, 1, composingStart, composingEnd))
        handleMessages()
        type("x")
        assertEquals("axbc def", text)
    }

    // ---------- field types ----------

    @Test fun `password field has no autocorrection and keeps the cursor`() {
        teh()
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        type("teh ")
        assertEquals("teh ", text)
        setCursorPosition(1)
        type("x")
        assertEquals("txeh ", text)
        backspace()
        assertEquals("teh ", text)
    }


    @Test fun `url field typing, moving in, deleting`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        type("example.com/pa")
        assertEquals("example.com/pa", text)
        setCursorPosition(7)
        type("x")
        assertEquals("examplex.com/pa", text)
        backspace()
        assertEquals("example.com/pa", text)
        setCursorPosition(14)
        type("th")
        assertEquals("example.com/path", text)
    }

    @Test fun `email field typing, moving in, deleting`() {
        teh()
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        type("me@teh.com")
        assertEquals("me@teh.com", text)
        setCursorPosition(2)
        type("x")
        assertEquals("mex@teh.com", text)
        backspace()
        assertEquals("me@teh.com", text)
        setCursorPosition(10)
        key(' '.code)
        assertEquals("me@teh.com ", text)
    }



    // ---------- field change, paste, external change ----------

    @Test fun `a new field does not inherit the composing word`() {
        setText("")
        type("abc")
        setText("xyz")
        type("d")
        assertEquals("xyzd", text)
    }

    @Test fun `a restart of input with other text does not inherit the composing word`() {
        setText("")
        type("abc")
        ShadowInputMethodService.text = "xyz"; selectionStart = 3; selectionEnd = 3; composingStart = -1; composingEnd = -1
        val ei = EditorInfo(); ei.inputType = ShadowInputMethodService.currentInputType
        latinIME.mHandler.onStartInput(ei, true)
        latinIME.mHandler.onStartInputView(ei, true)
        handleMessages()
        type("d")
        assertEquals("xyzd", text)
    }

    @Test fun `paste after a word then typing and backspace`() {
        setText("")
        type("hello")
        latinIME.onTextInput(" there"); handleMessages()
        assertEquals("hello there", text)
        type("x")
        assertEquals("hello therex", text)
        backspace()
        assertEquals("hello there", text)
    }

    @Test fun `paste over a selection`() {
        setText("hello world"); select(6, 11)
        latinIME.onTextInput("there"); handleMessages()
        assertEquals("hello there", text)
        backspace()
        assertEquals("hello ther", text)
    }

    @Test fun `paste in the middle of a resumed word`() {
        setText("hello"); setCursorPosition(2)
        latinIME.onTextInput("ZZ"); handleMessages()
        assertEquals("heZZllo", text)
        type("x")
        assertEquals("heZZxllo", text)
    }

    @Test fun `the app replaces the text with an equally long one while a word is composed`() {
        setText("")
        type("hello")
        ShadowInputMethodService.text = "world"; composingStart = -1; composingEnd = -1
        latinIME.onUpdateSelection(5, 5, 5, 5, -1, -1)
        handleMessages()
        type("x")
        assertEquals("worldx", text)
    }

    @Test fun `the app replaces the text by a longer one and moves the cursor to its end`() {
        setText("")
        type("hello")
        ShadowInputMethodService.text = "goodbye"; selectionStart = 7; selectionEnd = 7; composingStart = -1; composingEnd = -1
        latinIME.onUpdateSelection(5, 5, 7, 7, -1, -1)
        handleMessages()
        type("x")
        assertEquals("goodbyex", text)
        backspace()
        assertEquals("goodbye", text)
    }

    // ---------- the delayed resume of the word after a cursor move runs after more keys ----------

    private fun movedWithoutDelivering(pos: Int) {
        val os = selectionStart; val oe = selectionEnd
        selectionStart = pos; selectionEnd = pos
        latinIME.onUpdateSelection(os, oe, pos, pos, composingStart, composingEnd) // the resume message waits in the queue
    }

    @Test fun `keys typed before the delayed resume runs`() {
        setText("hello world")
        movedWithoutDelivering(3)
        raw('x'); raw('y')
        handleMessages()
        assertEquals("helxylo world", text)
        type("z")
        assertEquals("helxyzlo world", text)
    }

    @Test fun `a space typed before the delayed resume runs`() {
        setText("hello world")
        movedWithoutDelivering(5)
        raw(' ')
        handleMessages()
        assertEquals("hello  world", text)
        type("a")
        assertEquals("hello a world", text)
    }

    @Test fun `backspace before the delayed resume runs`() {
        setText("hello world")
        movedWithoutDelivering(3)
        rawBackspace()
        handleMessages()
        assertEquals("helo world", text)
        type("l")
        assertEquals("hello world", text)
    }

    @Test fun `keys before the delayed resume with a late editor`() {
        ShadowInputMethodService.asyncBatch = true
        setText("hello world")
        movedWithoutDelivering(3)
        raw('x'); raw('y')
        handleMessages()
        assertEquals("helxylo world", text)
    }

    @Test fun `two cursor moves in a row then a key`() {
        setText("one two three")
        movedWithoutDelivering(2); movedWithoutDelivering(6)
        raw('X')
        handleMessages()
        assertEquals("one twXo three", text)
    }

    @Test fun `the editor selects after a late resume and the app does not report`() {
        setText("wiki/dis")
        setCursorPosition(8)
        ShadowInputMethodService.text = "wiki/dissemble"
        selectionStart = 8; selectionEnd = 14 // silent: no onUpdateSelection
        raw('s')
        handleMessages()
        assertEquals("wiki/diss", text)
    }
}
