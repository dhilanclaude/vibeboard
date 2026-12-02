// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeldBackspaceLogicTest {
    private fun deletedBy(text: String) = text.takeLast(HeldBackspace.wordLength(text))

    /** the texts after each word step, until the field is empty */
    private fun steps(start: String): List<String> {
        val out = ArrayList<String>()
        var text = start
        while (text.isNotEmpty()) {
            val n = HeldBackspace.wordLength(text)
            assertTrue(n in 1..text.length, "step of '$text' deletes $n")
            text = text.dropLast(n)
            out.add(text)
        }
        return out
    }

    @Test fun `punctuation is a word of its own, between the words`() {
        assertEquals(listOf("hello, ", "hello", ""), steps("hello, world "))
        assertEquals(listOf("foo.bar/baz", "foo.bar/", "foo.bar", "foo.", "foo", ""), steps("foo.bar/baz)"))
        assertEquals(listOf("https://example.com/", "https://example.com", "https://example.", "https://example", "https://", "https", ""),
            steps("https://example.com/a"))
        assertEquals(listOf("well-", "well", ""), steps("well-known"))
        assertEquals(listOf(""), steps("don't"))
        assertEquals(listOf("wait", ""), steps("wait... "))
        assertEquals(listOf("what", ""), steps("what?!"))
        assertEquals(listOf("a ", ""), steps("a (("))
        assertEquals(listOf(""), steps("x   "))
        assertEquals(listOf("3.", "3", ""), steps("3.14"))
        assertEquals(listOf("say 'hi", "say '", "say ", ""), steps("say 'hi'"))
    }

    /** the press deletes one character (a tap), then every word step: the contraction does not fall apart into "t", "'" and "don" */
    private fun pressThenSteps(start: String): List<String> {
        val afterPress = start.dropLast(Character.charCount(start.codePointBefore(start.length)))
        return listOf(afterPress) + steps(afterPress)
    }

    @Test fun `a contraction goes in one word step, also behind a typographic apostrophe`() {
        assertEquals(listOf(""), steps("don't"))
        assertEquals(listOf(""), steps("don't "))
        assertEquals(listOf(""), steps("don’t"))
        assertEquals(listOf("so ", ""), steps("so they'll"))
        assertEquals(listOf("don'", ""), pressThenSteps("don't"))              // the press takes the t, one step takes the rest
        assertEquals(listOf("don’", ""), pressThenSteps("don’t"))
        assertEquals(listOf("so I'", "so ", ""), pressThenSteps("so I'm"))
        assertEquals(listOf("they'l", ""), pressThenSteps("they'll"))
    }

    @Test fun `a closing quote and a hyphen are not part of the contraction rule`() {
        assertEquals(listOf("say 'hi", "say '", "say ", ""), steps("say 'hi'"))
        assertEquals(listOf("say ‘hi", "say ‘", "say ", ""), steps("say ‘hi’"))
        assertEquals(listOf("well-", "well", ""), steps("well-known"))
        assertEquals(listOf("well-", "well", ""), steps("well-don't"))
    }

    @Test fun `an apostrophe needs a letter on both sides`() {
        assertEquals(listOf("a ", ""), steps("a rock'n'roll"))
        assertEquals(listOf(""), steps("dogs'"))
        assertEquals(listOf("5", ""), steps("5'"))
        assertEquals(listOf(""), steps("'"))
    }

    @Test fun `a step never crosses a line start`() {
        assertEquals(listOf("line one", "line ", ""), steps("line one\n"))
        assertEquals(listOf("abc\n  ", "abc\n", "abc", ""), steps("abc\n  def"))
        assertEquals(listOf("abc\n", "abc", ""), steps("abc\n\n"))
        assertEquals(listOf("abc", ""), steps("abc\r\n"))
        assertEquals(listOf("abc\n", "abc", ""), steps("abc\ndef"))
        assertEquals(listOf(""), steps("   "))
        assertEquals(listOf("a\n ", "a\n", "a", ""), steps("a\n b"))
        assertEquals(0, HeldBackspace.wordLength(""))
    }

    @Test fun `emoji are units of their own and are never cut in two`() {
        assertEquals("😀", deletedBy("hi 😀"))
        assertEquals("😀 ", deletedBy("hi 😀 "))
        assertEquals("👍🏽", deletedBy("ok 👍🏽")) // thumbs up with skin tone
        assertEquals("👨‍👩‍👧", deletedBy("a 👨‍👩‍👧")) // family
        assertEquals("😀", deletedBy("abc😀")) // the word before it is a step of its own
        assertEquals(listOf("hi ", ""), steps("hi 😀"))
        assertEquals("café", deletedBy("un café"))
        assertEquals("!", deletedBy("un café!"))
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

    @Test fun `no character phase, the first repeat deletes a word and then one word every 140 ms or more`() {
        val texts = hold("alpha beta gamma delta", 12)
        assertEquals("alpha beta gamma ", texts[0]) // the word under the cursor at once
        assertEquals("alpha beta gamma ", texts[1])
        assertEquals("alpha beta gamma ", texts[2])
        assertEquals("alpha beta ", texts[3]) // 150 ms later
        assertEquals("alpha beta ", texts[5])
        assertEquals("alpha ", texts[6])
        assertEquals("", texts[9])
        assertEquals("", texts[11])
    }

    @Test fun `a long word is deleted in one step`() {
        assertEquals("one ", hold("one extraordinarily", 1)[0])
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
