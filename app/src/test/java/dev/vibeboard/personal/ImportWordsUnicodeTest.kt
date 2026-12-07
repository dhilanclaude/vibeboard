// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import kotlin.test.Test
import kotlin.test.assertEquals

/** Import words with text as real files and other keyboards write it (synthetic words only). */
class ImportWordsUnicodeTest {
    private fun words(s: String) = ImportWords.parse(s).words

    @Test fun decomposedAccentIsTheSameWordAsTheComposedOne() {
        // a file written with decomposed accents must match what the keyboard types (composed)
        val p = ImportWords.parse("café café")
        assertEquals(listOf("café"), p.words)
        assertEquals(1, p.duplicates)
    }

    @Test fun aLoneLetterWithACombiningMarkIsTooShort() {
        val p = ImportWords.parse("é ok")
        assertEquals(listOf("ok"), p.words)
        assertEquals(1, p.tooShort)
    }

    @Test fun zeroWidthNonJoinerInsideAWordIsKept() {
        // Persian writes compound words with U+200C inside
        val w = "می‌خواهم"
        assertEquals(listOf(w), words(w))
    }

    @Test fun joinersAroundAWordGoAndDoubledOnesAreNotWords() {
        assertEquals(listOf("ab"), words("‌ab‍"))
        assertEquals(emptyList(), words("a··b"))
    }

    @Test fun catalanMiddleDotIsKept() = assertEquals(listOf("col·legi"), words("col·legi"))

    @Test fun narrowNoBreakSpaceSeparatesWords() = assertEquals(listOf("bonjour", "monde"), words("bonjour monde"))

    @Test fun figureSpaceSeparatesWords() = assertEquals(listOf("alpha", "beta"), words("alpha beta"))

    @Test fun leadingByteOrderMarkIsIgnored() = assertEquals(listOf("hello", "world"), words("﻿hello\nworld"))
}
