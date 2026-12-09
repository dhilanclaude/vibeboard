// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import dev.vibeboard.engine.decode.CompletionRank
import dev.vibeboard.engine.decode.Lexicon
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

    @BeforeTest fun load() {
        // EmojiWords.lookup drops the emojis the device cannot draw (SupportedEmojis, a static set that every application's start-up job rebuilds from ITS preferences, and that other test classes
        // load with settings of their own): a load racing with this test, or one left by an earlier class, made "foxes" come back null. Let start-up work finish, then fix the set.
        assertTrue(dev.vibeboard.startup.StartupJobs.awaitBackgroundIdle(), "start-up jobs did not finish")
        helium314.keyboard.keyboard.emoji.SupportedEmojis.setUnsupportedForTest(emptySet())
        EmojiWeights.forget(); EmojiWeights.free(); EmojiWords.setForTest(words); EmojiWeights.inlineForTest = true }
    @AfterTest fun forget() { EmojiWords.setForTest(null); EmojiWeights.inlineForTest = false; EmojiWeights.forget(); EmojiWeights.free() }

    @Test fun `the shipped list`() {
        assertTrue(words.size > 3000, "${words.size}")
        assertEquals(lines.size, words.size, "no line twice, none malformed")
        val known = panel().listFiles()!!.filter { it.name != "minApi.txt" && it.name != "EMOTICONS.txt" }.flatMap { f -> f.readLines().map { it.substringBefore(' ') } }.toSet()
        for ((w, entry) in words) {
            val e = entry.emoji
            assertTrue(entry.strength in 1.0..9.0, "$w ${entry.strength}")
            assertTrue(isEmoji(e) && e in known, "$w $e: not an emoji of the panel")
            assertEquals(w.lowercase(), w)
            assertTrue(w.split(' ').all { p -> p.isNotEmpty() && p.all { it.isLetter() || it == '\'' } } && w.count { it == ' ' } < EmojiWords.MAX_WORDS, w)
            assertTrue(w.length >= 2, w)
        }
        for (w in "the and in on to me you is it not no up see new one right back".split(' ')) assertNull(words[w], w)
    }

    @Test fun `names, aliases, descriptive words, plurals and any case`() {
        for ((w, e) in listOf("pizza" to "🍕", "Pizza" to "🍕", "PIZZAS" to "🍕", "pepperoni" to "🍕", "tada" to "🎉", "face with tears of joy" to "😂", "lol" to "😂", "birthday cake" to "🎂",
            "thumbs up" to "👍", "france" to "🇫🇷", "cherries" to "🍒", "foxes" to "🦊", "cat" to "🐱", "love" to "❤️", "can’t wait" to "🤩")) assertEquals(e, EmojiWords.lookup(w)?.emoji, w)
        for (w in listOf("", "xqzkv", "this", "bus stop sign", "glas")) assertNull(EmojiWords.lookup(w), w)
        assertNull(EmojiWords.lookup("yess"))
    }

    @Test fun `a word that is written for many reasons speaks less for its emoji`() {
        fun strength(w: String) = EmojiWords.lookup(w)?.strength ?: 0.0
        for ((strong, weak) in listOf("lol" to "birthday", "pizza" to "house", "birthday" to "phone", "congrats" to "good", "tada" to "time", "love" to "home", "coffee" to "work", "birthday cake" to "cake"))
            assertTrue(strength(strong) > strength(weak), "$strong ${strength(strong)} $weak ${strength(weak)}")
        // shown after the word instead of the third next word, or not
        for (w in listOf("lol", "pizza", "birthday", "congrats", "happy", "thanks", "tada")) assertTrue(EmojiWeights.value(strength(w)) > EmojiWeights.NEXT_WORD, w)
        for (w in listOf("time", "house", "work", "good", "school", "car", "phone", "game", "write")) assertTrue(EmojiWeights.value(strength(w)) < EmojiWeights.NEXT_WORD, "$w ${strength(w)}")
    }

    private val none = EmojiWeights.Word(emptyMap(), emptyMap())
    private fun word(vararg chance: Pair<String, Double>) = EmojiWeights.Word(chance.toMap(), emptyMap())
    private fun found(typed: String, center: String? = typed, weights: EmojiWeights.Word = none, before: String = "") = EmojiStrip.whileTyping(typed, center, weights, before)?.let { it.emoji to it.before }

    @Test fun `while a word is typed`() {
        assertEquals("🍕" to 0, found("pizza"))
        assertEquals("🍕" to 0, found("piza", "pizza"), "what Space inserts")
        assertEquals("🍕" to 0, found("pizz", "pizz", word("pizza" to 0.8, "pizzeria" to 0.1)), "a word that is likely")
        assertNull(found("pi", "pi", word("pizza" to 0.01, "picture" to 0.3, "pick" to 0.3)), "one that is not")
        assertNull(found("p", "p"), "one letter says little")
        assertNull(found("that", "that", word("that" to 0.9, "hat" to 0.01)))
        assertEquals("🎂" to 9, found("cake", before = "a big birthday "), "a phrase, with the words in front of it")
        assertEquals("🎂" to 9, found("ca", "ca", word("cake" to 0.6), before = "Birthday "))
        assertEquals("🍰" to 0, found("cake", before = "my "))
        assertEquals("🍰" to 0, found("cake", before = "birthday. "), "a mark ends the phrase")
        assertEquals("🍰" to 0, found("cake", before = "birthday\n"))
        assertEquals("👍" to 7, found("up", before = "thumbs "))
        assertNull(found("up", before = "look "))
        assertEquals("😂" to 0, found("lol", "lol", word("lolly" to 0.4)), "no word of the decoder's, but the one in the middle")
    }

    @Test fun `the worth of an emoji`() {
        fun worth(typed: String, center: String? = typed, w: EmojiWeights.Word = none, recent: Int = -1) = EmojiStrip.whileTyping(typed, center, w, "") { recent }?.worth ?: 0.0
        assertTrue(worth("dog", w = word("dog" to 0.9)) > worth("dog", w = word("dog" to 0.3, "dogma" to 0.6)), "the more likely its word")
        assertTrue(worth("pizza", w = word("pizza" to 0.5, "pizzas" to 0.4)) > worth("pizza", w = word("pizza" to 0.5)), "words with the same emoji add up")
        assertEquals(2 * worth("pizza"), worth("pizza", recent = 0), 1e-9); assertEquals(1.5 * worth("pizza"), worth("pizza", recent = 50), 1e-9)
        assertEquals(0.0, worth("house"), "too little to show it, even where the slot is free")
        assertTrue(EmojiWeights.value(3.0) == 2 * EmojiWeights.value(2.0) && EmojiWeights.value(99.0) == EmojiWeights.value(9.0))
    }

    @Test fun `the model says whether an emoji fits here`() {
        try {
            assertEquals(1.0, EmojiWeights.modelFactor(null)); assertEquals(1.0, EmojiWeights.modelFactor(6e-5), 1e-9)
            assertTrue(EmojiWeights.modelFactor(3e-4) > 2.0 && EmojiWeights.modelFactor(1e-5) < 0.6)
            assertEquals(4.0, EmojiWeights.modelFactor(0.5), 1e-9); assertEquals(0.125, EmojiWeights.modelFactor(0.0), 1e-9)
            // the cascade's answer: comma, period, space, emoji per string
            EmojiWeights.afterStrings("I want ", listOf("pizza", "pizzas"), floatArrayOf(0.1f, 0.1f, 0.5f, 1e-6f, 0.1f, 0.1f, 0.5f, -1f))
            assertEquals(1e-6, EmojiWeights.chanceAfter("I want pizza")!!, 1e-12)
            assertEquals(1e-6, EmojiWeights.chanceAfter("i want Pizza ")!!, 1e-12, "the same place after the space, whatever the case")
            assertNull(EmojiWeights.chanceAfter("I want pizzas"), "not known for this one")
            assertNull(EmojiWeights.chanceAfter("we want pizza")); assertNull(EmojiWeights.chanceAfter("pizza"))
            assertNull(found("pizza", before = "I want "), "the model sees no emoji here")
            assertNull(after("I want pizza ")); assertEquals("🍕", after("more pizza "))
            // a prediction's answer, newer
            EmojiWeights.afterText("I want pizza", 1e-3)
            assertEquals("🍕", after("I want pizza ")); assertEquals("🍕" to 0, found("pizza", before = "I want "))
            assertTrue(EmojiStrip.whileTyping("pizza", "pizza", none, "I want ")!!.worth > EmojiStrip.whileTyping("pizza", "pizza", none, "more ")!!.worth * 2)
            assertNull(after("music ")); EmojiWeights.afterText("music", 1e-2); assertEquals("🎵", after("music "), "a weak word, but a place for an emoji")
            EmojiWeights.afterText("more pizza", -1.0); assertNull(EmojiWeights.chanceAfter("more pizza"), "not known")
            EmojiWeights.forget(); assertNull(EmojiWeights.chanceAfter("music"))
        } finally { EmojiWeights.forget() }
    }

    private fun after(before: String) = EmojiStrip.afterWord(before)?.emoji

    @Test fun `after a word`() {
        assertEquals("🍕", after("I want pizza "))
        assertEquals("🎂", after("a birthday cake "))
        assertNull(after("we ordered "))
        assertNull(after("pizza"), "no space yet")
        assertNull(after("pizza  "), "two spaces")
        assertNull(after("pizza. "))
        assertNull(after(""))
    }

    @Test fun `the worth of the word in the right slot`() {
        fun l(vararg w: String) = list(InputStyle.TYPING, false, *w)
        val w = EmojiWeights.Word(mapOf("so" to 0.5, "soon" to 0.2), mapOf("do" to 0.05))
        assertEquals(EmojiWeights.OTHER_WORD, EmojiStrip.slotWorth(l("so", "so", "song", "soon"), "so", none))
        assertEquals(0.4, EmojiStrip.slotWorth(l("so", "so", "song", "soon"), "so", w), 1e-9)
        assertEquals(0.4, EmojiStrip.slotWorth(l("So", "So", "Song", "🎶", "Soon"), "So", w), 1e-9, "emoji have no slot of their own")
        assertEquals(0.0, EmojiStrip.slotWorth(l("so", "so", "song", "sombrero"), "so", w), 1e-9, "a word that is hardly meant")
        assertEquals(0.05 * CompletionRank.MISS_COST, EmojiStrip.slotWorth(l("so", "so", "song", "do"), "so", w), 1e-9, "a correction")
        assertEquals(EmojiWeights.OTHER_WORD, EmojiStrip.slotWorth(l("so", "so", "song", "to"), "so", w))
        assertEquals(0.0, EmojiStrip.slotWorth(l("so", "so", "song"), "so", w))
        assertEquals(EmojiWeights.NEXT_WORD, EmojiStrip.slotWorth(list(InputStyle.PREDICTION, false, "the", "a", "my"), "", null))
        EmojiWeights.decided("so", listOf("Do"), listOf(0.05))
        val lex = Lexicon.of("so" to 60L, "soon" to 40L, "to" to 100L)
        val n = EmojiWeights.of("so", "so", lex)
        assertEquals(0.4, n.chance["soon"]!!, 1e-5); assertEquals(0.05, n.shares["do"])
        assertEquals(setOf("to"), EmojiWeights.of("ro", "to", lex).chance.keys, "from the word that Space inserts")
        assertTrue(EmojiWeights.of("so", "so", null).chance.isEmpty() && EmojiWeights.of("sof", "sof", lex).shares.isEmpty())
        EmojiWeights.forget(); assertTrue(EmojiWeights.of("so", "so", lex).shares.isEmpty())
    }

    private fun info(w: String, dict: Dictionary = Dictionary.DICTIONARY_HARDCODED) = SuggestedWordInfo(w, "", 1, SuggestedWordInfo.KIND_CORRECTION, dict, 0, 0)
    private fun list(style: InputStyle, auto: Boolean, vararg w: String) = SuggestedWords(w.map { info(it) }, null, null, false, auto, false, style, 0)

    @Test fun `the strip is drawn without emoji of its own`() {
        val plain = list(InputStyle.TYPING, false, "so", "so", "song", "soon")
        assertSame(plain, EmojiStrip.drawn(plain))
        assertEquals(listOf("so", "so", "song"), EmojiStrip.drawn(list(InputStyle.TYPING, false, "so", "so", "🎶", "song", "🆘")).suggestedWordInfoList.map { it.word })
        assertEquals("🎶", EmojiStrip.ownEmoji(list(InputStyle.TYPING, false, "so", "so", "🎶", "song"))?.word)
        assertNull(EmojiStrip.ownEmoji(list(InputStyle.TYPING, false, "so", "so", "song", "soon", "🎶")), "it would not be shown")
        assertEquals("🎶", EmojiStrip.ownEmoji(list(InputStyle.PREDICTION, false, "🎶", "the"))?.word)
        assertNull(EmojiStrip.dictionaryEmoji(list(InputStyle.TYPING, false, "so", "so", "🎶")), "not from an emoji dictionary")
        assertEquals("so", EmojiStrip.center(plain)); assertEquals("the", EmojiStrip.center(list(InputStyle.PREDICTION, false, "the", "a")))
        assertTrue(EmojiStrip.applies(SuggestedWords.emptyInstance), "no prediction after the word")
        assertFalse(EmojiStrip.applies(SuggestedWords.emptyBatchInstance))
        assertFalse(EmojiStrip.applies(list(InputStyle.TYPING, true, "sss", "🐍", "so")), "a text replacement stays in the middle")
        assertFalse(EmojiStrip.applies(list(InputStyle.UPDATE_BATCH, false, "so")))
        assertFalse(EmojiStrip.applies(list(InputStyle.APPLICATION_SPECIFIED, false, "so")))
    }
}
