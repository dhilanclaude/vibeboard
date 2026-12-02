// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.common.isEmoji
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import java.io.File
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The built-in English emoji dictionary (the shipped asset): what search finds, the names, and that the places of a downloaded emoji dictionary get it. */
@RunWith(RobolectricTestRunner::class)
class EmojiSearchTest {
    private val lines = asset().readLines()
    private val index = EmojiSearch.parse(lines.asSequence())

    private fun asset() = listOf("src/main/assets/", "app/src/main/assets/").map { File(it + EmojiSearch.ASSET) }.first { it.exists() }
    private fun panel() = listOf("src/main/assets/emoji", "app/src/main/assets/emoji").map { File(it) }.first { it.exists() }
    private fun find(q: String, n: Int = 60) = EmojiSearch.search(index, q, n).map { it.first }

    @BeforeTest fun load() = EmojiSearch.setForTest(index)
    @AfterTest fun forget() = EmojiSearch.setForTest(null)

    @Test fun `the shipped index`() {
        assertTrue(index.terms.size > 6000, "${index.terms.size}")
        val known = panel().listFiles()!!.filter { it.name != "minApi.txt" && it.name != "EMOTICONS.txt" }.flatMap { f -> f.readLines().map { it.substringBefore(' ') } }.toSet()
        for (e in index.emojis) assertTrue(isEmoji(e) && e in known, "$e: not an emoji of the panel")
        assertEquals(index.terms.toSet().size, index.terms.size, "no term twice")
        for (t in index.terms) assertEquals(t.lowercase(Locale.ROOT).trim(), t)
        // every emoji of the panel has a name but the letters of the flags
        val unnamed = known.filter { EmojiSearch.name(index, it) == null && !(it.codePointAt(0) in 0x1F1E6..0x1F1FF && it.codePointCount(0, it.length) == 1) }
        assertTrue(unnamed.isEmpty(), "no name: $unnamed")
        assertTrue(index.scores.all { s -> s.all { it in 1 until 1000 } }, "scores below the gap between kinds of match")
        for (h in index.hits.indices) assertTrue(index.scores[h].toList().zipWithNext().all { (a, b) -> a >= b }, "${index.terms[h]}: best first")
    }

    @Test fun `the emoji people mean comes first`() {
        for ((q, e) in listOf("pizza" to "🍕", "Pizza" to "🍕", "pizzas" to "🍕", "lol" to "😂", "heart" to "❤️", "thumbs up" to "👍", "100" to "💯", "tada" to "🎉",
            "cherries" to "🍒", "fox" to "🦊", "france" to "🇫🇷", "birthday cake" to "🎂", "cry" to "😢", "crying" to "😭", "fire" to "🔥", "party" to "🎉", "partying" to "🥳", "lolli" to "🍭", "congrats" to "🎉", "usa" to "🇺🇸", "uk" to "🇬🇧", "us" to "🇺🇸", "no" to "👎"))
            assertEquals(e, find(q).firstOrNull(), q)
    }

    @Test fun `a word being typed finds what it begins`() {
        assertEquals("🍕", find("pizz").first())
        assertTrue("👍" in find("thumb").take(3), "${find("thumb").take(5)}")
        // the whole word before a word it begins
        val s = EmojiSearch.search(index, "cat", 60).toMap()
        assertTrue(s.getValue("🐱") > (s["🐛"] ?: 0), "cat before caterpillar")
        // a later word of a term
        assertTrue("👍" in find("up"), "up finds thumbs up")
        assertTrue(find("xqzkv").isEmpty(), "${index.typos.of("xqzkv")} ${find("xqzkv").take(5)}")
        assertTrue(find(" ").isEmpty())
    }

    @Test fun `typos find what was meant`() {
        for ((q, e) in listOf("piza" to "🍕", "pizzs" to "🍕", "pozza" to "🍕", "cofee" to "☕", "haert" to "❤️", "hart" to "❤️", "thnks" to "🙏", "birthdya" to "🎂",
            "dgo" to "🐶", "lpl" to "😂", "laughign" to "😂", "smiel" to "😄", "firw" to "🔥", "thums" to "👍", "sadd" to "😢"))
            assertEquals(e, find(q).firstOrNull(), q)
        assertTrue(find("hapy").take(3).any { it in setOf("😊", "😀", "😃", "😄", "😆") }, "${find("hapy").take(5)}")
        // a word as typed is never read as a typo of another: an exact word, a word being typed (cof: coffee, not cog; hell: hello, not bell; bir: not bit)
        assertEquals("🍺", find("beer").first()); assertEquals("🐻", find("bear").first())
        assertTrue("⚙️" !in find("cof") && "☕" in find("cof").take(3), "${find("cof").take(5)}")
        assertTrue("🔔" !in find("hell"), "${find("hell").take(5)}")
        assertTrue("🤏" !in find("bir"), "${find("bir").take(5)}")
        // short words and words with digits are not corrected
        assertTrue(index.typos.of("ab").isEmpty() && index.typos.of("1oo").isEmpty())
        // a reading is at most one edit away (two from a word of six letters or more), whatever its share
        assertEquals(1, EmojiSearch.edits("birthdya", "birthday", 2)); assertEquals(1, EmojiSearch.edits("piza", "pizza", 1)); assertEquals(2, EmojiSearch.edits("xqzkv", "cask", 1))
    }

    @Test fun `names and terms`() {
        assertEquals("grinning face", EmojiSearch.name(index, "😀"))
        assertEquals("red heart", EmojiSearch.name(index, "❤️"))
        assertEquals("red heart", EmojiSearch.name(index, "❤"), "without the variation selector")
        assertNull(EmojiSearch.name(index, "a"))
        assertTrue(EmojiSearch.isTerm(index, "Pizza"))
        assertFalse(EmojiSearch.isTerm(index, "xqzkv"))
    }

    @Test fun `English gets the built-in dictionary, as an emoji dictionary`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coll = DictionaryFactory.createEmojiDictionaryCollection(context, Locale.US, emptyList())
        assertNotNull(coll)
        assertEquals(Dictionary.TYPE_EMOJI, coll.mDictType)
        val d = EmojiSearchDictionary(context, Locale.US)
        val got = d.getSuggestions(ComposedData.createForWord("pizza"), NgramContext.getEmptyPrevWordsContext(0), 0L,
            SettingsValuesForSuggestion(false, false), 0, 1f, floatArrayOf(Dictionary.NOT_A_WEIGHT_OF_LANG_MODEL_VS_SPATIAL_MODEL))!!
        assertEquals("🍕", got.maxBy { it.score }.word)
        assertTrue(got.all { it.isEmoji })
        val p = d.getWordProperty("🍕", false)!!
        assertTrue(p.mHasShortcuts)
        assertEquals("pizza", p.mShortcutTargets[0].mWord)
        // another language has no built-in one: only a downloaded dictionary (none here)
        assertNull(DictionaryFactory.createEmojiDictionaryCollection(context, Locale.GERMAN, emptyList()))
    }
}
