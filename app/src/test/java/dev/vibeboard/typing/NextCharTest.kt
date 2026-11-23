// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The next-character rule of the automatic space (NextChar): what follows the cursor blocks it only if it is a space, a mark or a word. */
class NextCharTest {
    private fun blocks(after: CharSequence?) = NextChar.blocksSpace(NextChar.classOf(after))

    @Test fun `the end of the text and a failed read add the space`() {
        assertEquals(NextChar.END, NextChar.classOf(""))
        assertEquals(NextChar.READ_FAILED, NextChar.classOf(null))
        assertFalse(blocks(""))
        assertFalse(blocks(null))
    }

    @Test fun `line breaks do not block it`() {
        listOf("\n", "\n\n", "\r\n", " ", " ", "\u0085", "\u000b", "\u000c").forEach {
            assertEquals(NextChar.LINE_BREAK, NextChar.classOf(it), "u+%04x".format(it[0].code))
            assertFalse(blocks(it))
        }
    }

    @Test fun `invisible and structural characters do not block it`() {
        // zero-width space, joiners, word joiner, byte order mark, object replacement (an embedded image or chip), replacement char, other controls
        listOf("​", "‌", "‍", "⁠", "﻿", "￼", "�", "\u0000", "\u001f", "‎").forEach {
            assertEquals(NextChar.INVISIBLE, NextChar.classOf(it), "u+%04x".format(it[0].code))
            assertFalse(blocks(it))
        }
    }

    @Test fun `a space, tab or other horizontal space blocks it`() {
        listOf(" ", "\t", " ", " ", " ", "　").forEach {
            assertEquals(NextChar.SPACE, NextChar.classOf(it), "u+%04x".format(it[0].code))
            assertTrue(blocks(it))
        }
    }

    @Test fun `marks that take no space before them block it`() {
        listOf(".", ",", ";", ":", "!", "?", ")", "]", "}", "\"", "'", "…", "»", "”", "’", "）").forEach {
            assertEquals(NextChar.MARK, NextChar.classOf(it), it)
            assertTrue(blocks(it))
        }
    }

    @Test fun `a letter, digit or combining mark means the cursor is inside a word`() {
        listOf("a", "Z", "é", "ж", "中", "7", "́").forEach {
            assertEquals(NextChar.WORD, NextChar.classOf(it), it)
            assertTrue(blocks(it))
        }
    }

    @Test fun `opening brackets, symbols and emoji do not block it`() {
        listOf("(", "[", "“", "-", "@", "#", "&", "😀").forEach {
            assertEquals(NextChar.OTHER, NextChar.classOf(it), it)
            assertFalse(blocks(it))
        }
    }

    @Test fun `a space that a mark moved goes back before the next word, not before a space or a mark`() {
        assertFalse(NextChar.blocksSpace(NextChar.WORD, movedSpace = true))
        assertTrue(NextChar.blocksSpace(NextChar.SPACE, movedSpace = true))
        assertTrue(NextChar.blocksSpace(NextChar.MARK, movedSpace = true))
        assertTrue(NextChar.blocksSpace(NextChar.WORD))
    }

    @Test fun `only the first character counts`() {
        assertFalse(blocks("\nabc"))
        assertTrue(blocks(" \n"))
    }

    @Test fun `the trace names the class and the code point only of spaces, line breaks and invisible characters`() {
        assertEquals("line-break:u+000a", NextChar.describe("\n\n", NextChar.LINE_BREAK))
        assertEquals("invisible:u+200b", NextChar.describe("​", NextChar.INVISIBLE))
        assertEquals("space:u+00a0", NextChar.describe(" ", NextChar.SPACE))
        assertEquals("word", NextChar.describe("q", NextChar.WORD))
        assertEquals("mark", NextChar.describe(".", NextChar.MARK))
        assertEquals("other", NextChar.describe("(", NextChar.OTHER))
        assertEquals("end", NextChar.describe("", NextChar.END))
        assertEquals("read-failed", NextChar.describe(null, NextChar.READ_FAILED))
    }
}
