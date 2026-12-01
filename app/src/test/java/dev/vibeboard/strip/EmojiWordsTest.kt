// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.common.isEmoji
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The list of words with an emoji (the shipped asset) and the rule that finds the one for the strip. */
@RunWith(RobolectricTestRunner::class)
class EmojiWordsTest {
    private val lines = asset().readLines()
    private val words = EmojiWords.parse(lines.asSequence())

    private fun asset() = listOf("src/main/assets/", "app/src/main/assets/").map { File(it + EmojiWords.ASSET) }.first { it.exists() }
    private fun panel() = listOf("src/main/assets/emoji", "app/src/main/assets/emoji").map { File(it) }.first { it.exists() }

    @BeforeTest fun load() { EmojiWords.setForTest(words) }
    @AfterTest fun forget() { EmojiWords.setForTest(null) }

    @Test fun `the shipped list`() {
        assertTrue(words.size > 3500, "${words.size}")
        assertEquals(lines.size, words.size, "no line twice, none malformed")
        val known = panel().listFiles()!!.filter { it.name != "minApi.txt" && it.name != "EMOTICONS.txt" }.flatMap { f -> f.readLines().map { it.substringBefore(' ') } }.toSet()
        for ((w, e) in words) {
            assertTrue(isEmoji(e) && e in known, "$w $e: not an emoji of the panel")
            assertEquals(w.lowercase(), w)
            assertTrue(w.split(' ').all { p -> p.isNotEmpty() && p.all { it.isLetter() || it == '\'' } } && w.count { it == ' ' } < EmojiWords.MAX_WORDS, w)
            assertTrue(w.length >= 2, w)
        }
        for (w in "the and in on to me you is it not no up see new one right back".split(' ')) assertNull(words[w], w)
    }

    @Test fun `names, aliases, descriptive words, plurals and any case`() {
        for ((w, e) in listOf("pizza" to "🍕", "Pizza" to "🍕", "PIZZAS" to "🍕", "pepperoni" to "🍕", "tada" to "🎉", "face with tears of joy" to "😂", "lol" to "😂", "birthday cake" to "🎂",
            "thumbs up" to "👍", "france" to "🇫🇷", "cherries" to "🍒", "foxes" to "🦊", "cat" to "🐱", "love" to "❤️", "can’t wait" to "🤩")) assertEquals(e, EmojiWords.lookup(w), w)
        for (w in listOf("", "xqzkv", "this", "bus stop sign", "glas")) assertNull(EmojiWords.lookup(w), w)
        assertEquals(EmojiWords.lookup("bus"), words["bus"]); assertNull(EmojiWords.lookup("yess"))
    }

    private fun typing(typed: String, center: String? = typed, offered: List<String> = emptyList(), before: String = "") =
        EmojiStrip.whileTyping(typed, center, offered, before)?.let { it.emoji to it.before }

    @Test fun `while a word is typed`() {
        assertEquals("🍕" to 0, typing("pizza"))
        assertEquals("🍕" to 0, typing("piza", "pizza"), "what Space inserts")
        assertEquals("🍕" to 0, typing("pizz", "pizz", listOf("pizza", "pizzeria")), "a completion")
        assertNull(typing("hst", "hst", listOf("hat")), "another word is not about to be typed")
        assertNull(typing("p", "p", listOf("pizza")), "one letter says little")
        assertNull(typing("that", "that", listOf("hat")))
        assertEquals("🎂" to 9, typing("cake", before = "a big birthday "), "a phrase, with the words in front of it")
        assertEquals("🎂" to 9, typing("ca", "ca", listOf("cake"), before = "Birthday "))
        assertEquals("🍰" to 0, typing("cake", before = "my "))
        assertEquals("🍰" to 0, typing("cake", before = "birthday. "), "a mark ends the phrase")
        assertEquals("🍰" to 0, typing("cake", before = "birthday\n"))
        assertEquals("👍" to 7, typing("up", before = "thumbs "))
        assertNull(typing("up", before = "look "))
    }

    private fun after(before: String, next: String? = null) = EmojiStrip.afterWord(before, next)?.emoji

    @Test fun `after a word`() {
        assertEquals("🍕", after("I want pizza "))
        assertEquals("🎂", after("a birthday cake "))
        assertEquals("❤️", after("I love ", "pizza"), "the word typed has one of its own")
        assertEquals("🍕", after("we ordered ", "pizza"), "the word that comes next most likely")
        assertNull(after("we ordered ", "some"))
        assertNull(after("pizza"), "no space yet")
        assertNull(after("pizza  "), "two spaces")
        assertNull(after("pizza. "))
        assertNull(after(""))
    }

    private fun info(w: String, dict: Dictionary = Dictionary.DICTIONARY_HARDCODED) = SuggestedWordInfo(w, "", 1, SuggestedWordInfo.KIND_CORRECTION, dict, 0, 0)
    private fun list(style: InputStyle, auto: Boolean, vararg w: String) = SuggestedWords(w.map { info(it) }, null, null, false, auto, false, style, 0)

    @Test fun `the strip is drawn without emoji of its own`() {
        val plain = list(InputStyle.TYPING, false, "so", "so", "song", "soon")
        assertSame(plain, EmojiStrip.drawn(plain))
        assertEquals(listOf("so", "so", "song"), EmojiStrip.drawn(list(InputStyle.TYPING, false, "so", "so", "🎶", "song", "🆘")).suggestedWordInfoList.map { it.word })
        assertEquals("🎶", EmojiStrip.ownEmoji(list(InputStyle.TYPING, false, "so", "so", "🎶", "song"), false)?.word)
        assertNull(EmojiStrip.ownEmoji(list(InputStyle.TYPING, false, "so", "so", "song", "soon", "🎶"), false), "it would not be shown")
        assertEquals("🎶", EmojiStrip.ownEmoji(list(InputStyle.TYPING, false, "so", "so", "song", "soon", "🎶"), true)?.word)
        assertEquals("🎶", EmojiStrip.ownEmoji(list(InputStyle.PREDICTION, false, "🎶", "the"), false)?.word)
        assertEquals("so", EmojiStrip.center(plain)); assertEquals("the", EmojiStrip.center(list(InputStyle.PREDICTION, false, "the", "a")))
        assertTrue(EmojiStrip.applies(SuggestedWords.emptyInstance), "no prediction after the word")
        assertFalse(EmojiStrip.applies(SuggestedWords.emptyBatchInstance))
        assertFalse(EmojiStrip.applies(list(InputStyle.TYPING, true, "sss", "🐍", "so")), "a text replacement stays in the middle")
        assertFalse(EmojiStrip.applies(list(InputStyle.UPDATE_BATCH, false, "so")))
        assertFalse(EmojiStrip.applies(list(InputStyle.APPLICATION_SPECIFIED, false, "so")))
    }
}
