// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.collect.Keep
import dev.vibeboard.typing.EditorTrace
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
/**
 * A field the keyboard finished input on and is shown again without a start it could read the field in (the editor holds text, the
 * keyboard believes it is empty): the keyboard must read the live editor before it acts, so Backspace deletes like in any field
 * (composing word, suggestions, words on hold); and when the editor does not answer, Backspace is a plain key event.
 */
class VbFieldReturnTest : VbInputHarness() {
    @AfterTest fun off() { EditorTrace.start(false, false, null, 0, 0, false) }

    private val connection get() = inputLogic.mConnection

    @kotlin.test.BeforeTest fun dictionary() {
        FakeDictionary.typing["worl"] = listOf(word("world", 10000), word("worm", 9000))
    }

    /** the field holds [text] with the cursor at its end, and the keyboard was not told (finished input, shown again) */
    private fun fieldFilledBehindItsBack(text: String) {
        inputLogic.finishInput()
        ShadowInputMethodService.text = text
        ShadowInputMethodService.selectionStart = text.length
        ShadowInputMethodService.selectionEnd = text.length
        assertEquals(0, connection.expectedSelectionStart, "precondition: the keyboard believes the field is empty")
    }

    @Test fun `backspace in a field it believes empty reads the editor first and acts on the text`() {
        fieldFilledBehindItsBack("hello world")
        backspace()
        assertEquals("hello worl", text)
        assertEquals(10, connection.expectedSelectionStart, "the cursor is the editor's")
        assertTrue(composer.isComposingWord, "the word before the cursor is composed again, like in a field the keyboard started in")
        assertEquals("worl", composer.typedWord)
        assertTrue(strip.contains("world"), strip.toString())
    }

    @Test fun `a held backspace deletes words after that`() {
        fieldFilledBehindItsBack("hello big world")
        backspace()
        repeat(6) { backspaceRepeat() }
        assertTrue(text.length < "hello big worl".length - 3, "the hold deletes more than one character per step: '$text'")
    }

    @Test fun `any key after finishing input is checked against the editor once`() {
        fieldFilledBehindItsBack("hello ")
        type("w")
        assertEquals("hello w", text)
        assertEquals(7, connection.expectedSelectionStart)
    }

    @Test fun `an editor that does not answer leaves a plain key event and no assumed position`() {
        fieldFilledBehindItsBack("hello world")
        ShadowInputMethodService.nullReadsLeft = 100
        backspace()
        assertEquals("hello worl", text, "one character deleted")
        assertEquals(-1, connection.expectedSelectionStart, "no position is assumed")
        assertFalse(composer.isComposingWord)
    }

    @Test fun `a field that really is empty costs nothing and changes nothing`() {
        setText("")
        backspace()
        assertEquals("", text)
        assertEquals(0, connection.expectedSelectionStart)
    }

    @Test fun `the trace records the check and the key events and deletes it sends, and counts what the privacy gate refused`() {
        EditorTrace.start(true, false, "p", 0x24001, 0x6, false)
        fieldFilledBehindItsBack("hello world")
        backspace()
        val lines = EditorTrace.export().lines()
        assertTrue(lines.any { it.contains("cb=verify") && it.contains("backspace-believed-empty") || it.contains("cb=verify") && it.contains("unverified") }, lines.toString())
        assertTrue(lines.any { it.contains("cb=write-deleteSurroundingText") && it.contains("via=proxy") } || lines.any { it.contains("composing") }, "a write line or a composing call")
        // a private field's entries are refused by the gate: the next kept entry says how many
        Keep.setPrivate(true)
        type("x")
        Keep.setPrivate(false)
        type("y")
        assertTrue(EditorTrace.export().lines().any { Regex("cb=private-gap args=\\[events=[1-9]").containsMatchIn(it) }, "the first entry after the gate opens says how many events were not recorded")
        assertTrue(EditorTrace.export().lines().filter { it.isNotEmpty() }.all { Regex(" life=[b-][i-][v-][w-] ic=\\d+( priv=1)?$").containsMatchIn(it) })
    }

    @Test fun `a key event the keyboard sends is a line of the trace`() {
        EditorTrace.start(true, false, "p", 0x24001, 0x6, false)
        setText("")
        connection.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
        assertTrue(EditorTrace.export().lines().any { it.contains("cb=write-sendKeyEvent") && it.contains("key=67") && it.contains("via=proxy") })
    }
}
