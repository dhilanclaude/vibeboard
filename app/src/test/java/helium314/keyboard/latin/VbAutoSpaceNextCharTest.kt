// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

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
import kotlin.test.assertTrue

/**
 * The automatic space after a pick and after a sentence mark when text follows the cursor (dev.vibeboard.typing.NextChar): some apps keep
 * line breaks or invisible characters after the end of the message, and those must not take the space away.
 */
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
class VbAutoSpaceNextCharTest : VbInputHarness() {
    @AfterTest fun traceOff() { EditorTrace.start(false, false, null, 0, 0, false) }

    private val connection get() = inputLogic.mConnection

    private fun helo() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000))
    }

    /** a field "we " + [trailing], the cursor right after "we " */
    private fun fieldWithTrailing(trailing: String) {
        setText("we $trailing")
        setCursorPosition(3)
    }

    @Test fun `a pick before a line break gets its space`() {
        helo()
        listOf("\n", "\n\n", "\r\n", " ").forEach { tail ->
            fieldWithTrailing(tail)
            typeAt("helo")
            pick("hello")
            assertEquals("we hello $tail", text, "tail u+%04x".format(tail[0].code))
            type("x")
            assertEquals("we hello x$tail", text, "one space, tail u+%04x".format(tail[0].code))
        }
    }

    @Test fun `a pick before an invisible character gets its space`() {
        helo()
        listOf("​", "￼", "⁠", "﻿").forEach { tail ->
            fieldWithTrailing(tail)
            typeAt("helo")
            pick("hello")
            assertEquals("we hello $tail", text, "tail u+%04x".format(tail[0].code))
        }
    }

    @Test fun `a pick before a space or a mark gets none, but a word typed right there still gets its space`() {
        helo()
        listOf(" world", ". And", ", and", ")").forEach { tail ->
            setText("helo$tail")
            setCursorPosition(4)
            pick("hello")
            assertEquals("hello$tail", text, "tail '$tail'")
            type("x")
            assertEquals("hello x$tail", text, "tail '$tail'")
        }
    }

    @Test fun `a mark typed after a pick before a space goes against the word`() {
        helo()
        setText("helo world")
        setCursorPosition(4)
        pick("hello")
        type(",")
        assertEquals("hello, world", text)
    }

    @Test fun `the space after a pick before a line break is still weak`() {
        helo()
        listOf(".", ",", "!", "?").forEach { mark ->
            fieldWithTrailing("\n")
            typeAt("helo")
            pick("hello")
            type(mark)
            assertEquals("we hello$mark \n", text, "mark $mark")
        }
        fieldWithTrailing("\n")
        typeAt("helo")
        pick("hello")
        backspace()
        assertEquals("we hello\n", text, "Backspace takes just the automatic space")
    }

    @Test fun `the space after a mark is added before a line break or an invisible character, not before a closing bracket`() {
        listOf("\n", "\n\n", "​", "￼").forEach { tail ->
            fieldWithTrailing(tail)
            typeAt("we.")
            assertEquals("we we. $tail", text, "tail u+%04x".format(tail[0].code))
        }
        setText("(we)")
        setCursorPosition(3)
        type(".")
        assertEquals("(we.)", text)
    }

    @Test fun `a pick while the cursor position is unknown gets exactly one space`() {
        helo()
        setText("leaving the city ")
        setCursorPosition(9)
        ShadowInputMethodService.nullReadsLeft = 1000 // (vibeboard: the slow retries fail too) the editor does not answer the read after the next tap: the keyboard loses the cursor
        setCursorPosition(17)
        ShadowInputMethodService.nullReadsLeft = 0
        assertEquals(-1, connection.expectedSelectionStart, "precondition: the cursor position is unknown")
        "helo".forEach { key(it.code) }
        pick("hello")
        assertEquals("leaving the city hello ", text)
        type("x")
        assertEquals("leaving the city hello x", text, "one space, not a second one from the phantom space")
    }

    @Test fun `a failed read at the pick still gives the space`() {
        helo()
        fieldWithTrailing("\n")
        typeAt("helo")
        ShadowInputMethodService.nullReadsLeft = 1
        pick("hello")
        ShadowInputMethodService.nullReadsLeft = 0
        assertEquals("we hello \n", text)
    }

    @Test fun `the editor trace records each decision with the class of the next character`() {
        helo()
        fieldWithTrailing("\n\n")
        EditorTrace.start(true, false, "com.example.app", 0x2c001, 0, false)
        typeAt("helo")
        pick("hello")
        type(".")
        val lines = EditorTrace.export().lines()
        assertTrue(lines.any { it.contains("cb=pick-space args=[added:line-break:u+000a]") }, lines.joinToString("\n"))
        assertTrue(lines.any { it.contains("cb=mark-space args=[added:line-break:u+000a]") }, lines.joinToString("\n"))
        setText("helo world")
        EditorTrace.start(true, false, "com.example.app", 0x2c001, 0, false)
        setCursorPosition(4)
        pick("hello")
        val lines2 = EditorTrace.export().lines()
        assertTrue(lines2.any { it.contains("cb=pick-space args=[skipped:space:u+0020]") }, lines2.joinToString("\n"))
        assertTrue((lines + lines2).none { it.contains("world") || it.contains("hello") }, "no text in the trace")
    }
}
