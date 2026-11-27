// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The edit classifier against hand-made pairs (typed string, wanted word). All words here are synthetic or common. */
class EditClassTest {
    private fun c(typed: String, wanted: String) = EditClass.of(typed, wanted)

    @Test fun sameAndCapitalization() {
        assertEquals(EditClass.SAME, c("cat", "cat"))
        assertEquals(EditClass.SAME, c("don’t", "don't"), "the apostrophe's style is no edit")
        assertEquals(EditClass.CAPS, c("Cat", "cat"))
        assertEquals(EditClass.CAPS, c("cat", "CAT"))
        assertEquals(EditClass.CAPS, c("Don’t", "don't"))
    }

    @Test fun oneLetterReplaced() {
        assertEquals(EditClass.NEIGHBOR, c("cst", "cat"), "s is next to a")
        assertEquals(EditClass.NEIGHBOR, c("cqt", "cat"), "q is above and left of a")
        assertEquals(EditClass.NEIGHBOR, c("vat", "cat"), "same row")
        assertEquals(EditClass.FAR, c("cmt", "cat"))
        assertEquals(EditClass.FAR, c("cet", "cat"), "e is two keys from a")
        assertEquals(EditClass.NEIGHBOR, c("zat", "sat"), "second row, staggered")
    }

    @Test fun insertionDeletionDoubledTransposition() {
        assertEquals(EditClass.INSERTION, c("caxt", "cat"))
        assertEquals(EditClass.DELETION, c("ct", "cat"))
        assertEquals(EditClass.DELETION, c("wich", "which"))
        assertEquals(EditClass.DOUBLED, c("caat", "cat"), "a letter typed twice")
        assertEquals(EditClass.DOUBLED, c("helo", "hello"), "a doubled letter typed once")
        assertEquals(EditClass.DOUBLED, c("occured", "occurred"))
        assertEquals(EditClass.DOUBLED, c("hello", "helo"))
        assertEquals(EditClass.TRANSPOSITION, c("teh", "the"))
        assertEquals(EditClass.TRANSPOSITION, c("recieve", "receive"))
        assertEquals(EditClass.TRANSPOSITION, c("Teh", "the"), "capital letters do not matter for the edit")
    }

    @Test fun separators() {
        assertEquals(EditClass.SPACE, c("alot", "a lot"))
        assertEquals(EditClass.SPACE, c("a lot", "alot"))
        assertEquals(EditClass.APOSTROPHE, c("dont", "don't"))
        assertEquals(EditClass.APOSTROPHE, c("don't", "dont"))
        assertEquals(EditClass.HYPHEN, c("email", "e-mail"))
        assertEquals(EditClass.SEVERAL, c("a lot", "a-lot-"), "two kinds at once")
        assertEquals(EditClass.SEVERAL, c("can't", "cant'"), "an apostrophe moved")
    }

    @Test fun severalAndUnrelated() {
        assertEquals(EditClass.SEVERAL, c("definatly", "definitely"))
        assertEquals(EditClass.SEVERAL, c("teh", "then"))
        assertEquals(EditClass.UNRELATED, c("cat", "elephant"))
        assertEquals(EditClass.UNRELATED, c("cat", "dog"), "three edits in three letters")
        assertEquals(EditClass.UNRELATED, c("thx", "thanks"))
        assertEquals(EditClass.UNRELATED, c("a".repeat(60), "b"), "very long strings are not compared")
        assertEquals(EditClass.FAR, c("a", "i"), "one letter for another")
    }

    @Test fun theGeometryOfTheLayoutDecidesWhoIsANeighbor() {
        val rowAbove = { a: Int, b: Int -> (a == 'c'.code && b == 'a'.code) || (a == 'a'.code && b == 'c'.code) }
        assertEquals(EditClass.NEIGHBOR, EditClass.of("ctt", "att", rowAbove))
        assertEquals(EditClass.FAR, EditClass.of("ctt", "att", { _, _ -> false }))
    }

    @Test fun qwertyNeighbors() {
        assertTrue(EditClass.QWERTY('q'.code, 'w'.code)); assertTrue(EditClass.QWERTY('a'.code, 'q'.code)); assertTrue(EditClass.QWERTY('a'.code, 'w'.code))
        assertTrue(EditClass.QWERTY('z'.code, 's'.code)); assertTrue(EditClass.QWERTY('x'.code, 'z'.code))
        assertFalse(EditClass.QWERTY('a'.code, 'e'.code)); assertFalse(EditClass.QWERTY('q'.code, 'z'.code)); assertFalse(EditClass.QWERTY('a'.code, 'a'.code))
        assertFalse(EditClass.QWERTY('a'.code, '\''.code))
    }
}
