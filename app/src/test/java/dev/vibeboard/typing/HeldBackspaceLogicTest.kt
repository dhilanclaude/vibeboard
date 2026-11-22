// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeldBackspaceLogicTest {
    private fun deletedBy(text: String) = text.takeLast(HeldBackspace.wordLength(text))

    @Test fun `a word step takes the word and what is between it and the cursor`() {
        assertEquals("world", deletedBy("hello world"))
        assertEquals("world ", deletedBy("hello world "))
        assertEquals("world!", deletedBy("hello, world!"))
        assertEquals("world... ", deletedBy("hello world... "))
        assertEquals("two", deletedBy("line one\nline two"))
        assertEquals("one\n", deletedBy("line one\n"))
        assertEquals("one\n\n  ", deletedBy("line one\n\n  "))
        assertEquals("don't", deletedBy("say don't"))
        assertEquals("well-known ", deletedBy("a well-known "))
        assertEquals("quoted'", deletedBy("said 'quoted'"))
        assertEquals("x", deletedBy("x"))
        assertEquals("   ", deletedBy("   "))
        assertEquals(0, HeldBackspace.wordLength(""))
    }

    @Test fun `emoji are words and are never cut in two`() {
        assertEquals("😀", deletedBy("hi 😀"))
        assertEquals("😀 ", deletedBy("hi 😀 "))
        assertEquals("👍🏽", deletedBy("ok 👍🏽")) // thumbs up with skin tone
        assertEquals("👨‍👩‍👧", deletedBy("a 👨‍👩‍👧")) // family
        assertEquals("café!", deletedBy("un café!"))
        // text that cannot be cut at a word: the whole window
        assertEquals(5, HeldBackspace.wordLength("abcde"))
    }

    @Test fun `unreadable text means character deletion`() {
        val held = HeldBackspace()
        held.begin()
        repeat(20) { assertEquals(1, held.next(it * 50L, true, null, 1)) }
        assertEquals(2, held.next(2000, true, "", 2))
    }

    @Test fun `word mode off deletes characters on every repeat`() {
        val held = HeldBackspace()
        held.begin()
        repeat(20) { assertEquals(1, held.next(it * 50L, false, "hello world", 1)) }
    }

    private class Field(var text: String)

    /** runs repeats every [interval] ms and returns the text after each repeat */
    private fun hold(start: String, repeats: Int, interval: Long = 50): List<String> {
        val field = Field(start)
        val held = HeldBackspace()
        held.begin()
        var now = 0L
        val texts = ArrayList<String>()
        repeat(repeats) {
            now += interval
            val n = held.next(now, true, field.text, if (field.text.isEmpty()) 1 else Character.charCount(field.text.codePointBefore(field.text.length)))
            field.text = field.text.dropLast(minOf(n, field.text.length))
            texts.add(field.text)
        }
        return texts
    }

    @Test fun `characters first, up to the word start or six characters, then words`() {
        val texts = hold("alpha beta gamma delta", 14)
        // five characters of "delta", then the word steps at 140 ms or more apart, one repeat in between each
        assertEquals(listOf("alpha beta gamma delt", "alpha beta gamma del", "alpha beta gamma de", "alpha beta gamma d", "alpha beta gamma "),
            texts.take(5))
        assertEquals("alpha beta ", texts[5]) // the first word step at once ("gamma ")
        assertEquals("alpha beta ", texts[6])
        assertEquals("alpha beta ", texts[7])
        assertEquals("alpha ", texts[8]) // 150 ms later
        assertEquals("", texts[11])
    }

    @Test fun `a long word goes six characters at a time before the word steps`() {
        val texts = hold("one extraordinarily", 8)
        assertEquals("one extraordi", texts[5]) // six single characters
        assertEquals("one ", texts[6]) // then the rest of the word
    }

    @Test fun `about seven words per second at the key repeat rate of HeliBoard`() {
        val words = (1..40).joinToString(" ") { "w$it" }
        val field = Field("$words ")
        val held = HeldBackspace()
        held.begin()
        var now = 0L
        var steps = 0
        // 3 seconds of key repeats every 50 ms; count the steps that delete more than one character
        repeat(60) {
            now += 50
            val n = held.next(now, true, field.text, 1)
            if (n > 1) steps++
            field.text = field.text.dropLast(minOf(n, field.text.length))
        }
        // 6 to 8 words per second over 3 seconds (the first characters of the first word take part of the first second)
        assertTrue(steps in 17..23, "steps $steps")
    }

    @Test fun `stops cleanly at the start of the field`() {
        val texts = hold("a b", 12)
        assertEquals("", texts.last())
        assertTrue(texts.all { it.length <= 3 })
    }
}
