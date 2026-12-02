// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.strip.EmojiStrip
import dev.vibeboard.strip.EmojiWords
import dev.vibeboard.typing.LearnedCorrections
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** "Suggest emojis" at the level of the keyboard's input: which emoji the strip gets, what a tap does, and that the words do not change. */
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
class VbEmojiSuggestionsTest : VbInputHarness() {
    @BeforeTest fun words() {
        EmojiWords.setForTest(mapOf("pizza" to "🍕", "cake" to "🍰", "birthday cake" to "🎂", "thumbs up" to "👍", "love" to "❤️", "hat" to "🎩").mapValues { EmojiWords.Entry(it.value, 4.0) } + ("time" to EmojiWords.Entry("⏳", 1.0)))
        FakeDictionary.typing["pizza"] = listOf(word("pizza"), word("pizzas", 900000), word("piazza", 800000))
        FakeDictionary.typing["piza"] = listOf(whitelisted("pizza"), word("pita", 600000))
        FakeDictionary.typing["pizz"] = listOf(word("pizza", 900000), word("pizzeria", 800000))
    }

    @AfterTest fun forget() { EmojiWords.setForTest(null) }

    private val sv get() = Settings.getValues()
    private fun emojiInfo(): SuggestedWordInfo? = inputLogic.vbEmojiFor(sv, suggestedWords)
    private fun emoji() = emojiInfo()?.word
    private fun tapEmoji() { latinIME.pickSuggestionManually(emojiInfo()!!); handleMessages() }

    @Test fun `a word typed, corrected or about to be typed`() {
        type("pizza"); assertEquals("🍕", emoji())
        setText(""); type("piza"); assertEquals("pizza", strip[1]); assertEquals("🍕", emoji())
        setText(""); type("xqzkv"); assertNull(emoji())
    }

    @Test fun `a tap replaces the word being typed`() {
        type("some pizza"); tapEmoji()
        assertEquals("some 🍕", text)
        type("and"); assertEquals("some 🍕 and", text)
    }

    @Test fun `a tap replaces a phrase`() {
        type("a birthday cake"); assertEquals("🎂", emoji()); tapEmoji()
        assertEquals("a 🎂", text)
        setText("old thumbs "); type("up"); assertEquals("👍", emoji()); tapEmoji()
        assertEquals("old 👍", text)
    }

    @Test fun `after a space the emoji is added`() {
        type("pizza "); assertEquals("🍕", emoji()); tapEmoji()
        assertEquals("pizza 🍕", text)
    }

    @Test fun `it is weighed against the word in the slot`() {
        FakeDictionary.typing["time"] = listOf(word("time"), word("times", 900000), word("timer", 800000))
        type("time"); assertNull(emoji(), "the word is written for too many reasons")
        FakeDictionary.typing["time"] = listOf(word("time"))
        setText(""); type("time"); assertNull(emoji(), "also where the slot is free")
        FakeDictionary.nextWord = listOf(word("the"), word("and", 900000), word("is", 800000))
        setText(""); type("pizza "); assertEquals("🍕", emoji())
        setText(""); type("time "); assertNull(emoji())
        // used lately: twice the weight
        EmojiWords.setForTest(mapOf("time" to EmojiWords.Entry("⏳", 2.0)))
        setText(""); type("time "); assertNull(emoji())
        helium314.keyboard.keyboard.emoji.RecentEmojis.add("⏳")
        setText(""); type("time "); assertEquals("⏳", emoji())
    }

    @Test fun `the lexicon says whether the word is finished`() {
        dev.vibeboard.shadow.DecoderShadow.setAppForTest(null)
        dev.vibeboard.strip.EmojiWeights.inlineForTest = true
        try {
            dev.vibeboard.shadow.DecoderShadow.installLexiconForTest(dev.vibeboard.engine.decode.Lexicon.of("hat" to 10L, "hated" to 990L, "cake" to 900L, "cakes" to 100L))
            FakeDictionary.typing["hat"] = listOf(word("hat"), word("hats", 900000), word("hated", 800000))
            FakeDictionary.typing["cake"] = listOf(word("cake"), word("cakes", 900000), word("caked", 800000))
            type("hat"); assertNull(emoji(), "hated is meant")
            setText(""); type("cake"); assertEquals("🍰", emoji())
        } finally { dev.vibeboard.shadow.DecoderShadow.reset(); dev.vibeboard.strip.EmojiWeights.inlineForTest = false; dev.vibeboard.strip.EmojiWeights.free() }
    }

    @Test fun `the words, their order and what Space inserts do not change`() {
        fun run(): List<Any> = listOf("pizza", "piza", "pizz").flatMap { w ->
            setText(""); type(w)
            val s = strip; val auto = suggestedWords.willAutoCorrect
            key(' '.code)
            listOf(s, auto, text)
        }
        val on = run()
        latinIME.prefs().edit { putBoolean(Settings.PREF_SUGGEST_EMOJIS, false) }
        assertEquals(run(), on)
        setText(""); type("pizza"); assertNull(emoji())
    }

    @Test fun `nothing is learned from the word an emoji replaced`() {
        repeat(4) { setText(""); type("pizza"); tapEmoji() }
        assertFalse(VbShadowFacilitator.learnedWords.any { it.equals("pizza", ignoreCase = true) }, "${VbShadowFacilitator.learnedWords}")
        setText(""); type("pizza")
        assertEquals("pizza", strip[1])
        assertFalse(suggestedWords.willAutoCorrect)
        key(' '.code); assertEquals("pizza ", text)
        assertNull(LearnedCorrections.noteFor("pizza")?.takeIf { it.startsWith("automatic") })
    }

    @Test fun `not where it does not belong`() {
        for (t in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD)) {
            setText(""); setInputType(InputType.TYPE_CLASS_TEXT or t); type("pizza"); assertNull(emoji(), "$t")
        }
        setText(""); setInputType(InputType.TYPE_CLASS_TEXT)
        type("#pizza"); assertNull(emoji())
        setText(""); type("@pizza"); assertNull(emoji())
        FakeDictionary.locale = Locale.GERMAN
        setText(""); type("pizza"); assertNull(emoji(), "the list is English")
    }

    @Test fun `with the cursor inside the word nothing is offered`() {
        type("pizza"); setCursorPosition(2); assertNull(emoji())
        setCursorPosition(5); assertEquals("🍕", emoji())
    }

    @Test fun `a word gone back to`() {
        type("pizza "); backspace(); assertEquals("🍕", emoji()); tapEmoji()
        assertEquals("🍕", text.trimEnd())
    }

    @Test fun `an emoji of a dictionary where no list is built in`() {
        val emojiDict = object : helium314.keyboard.latin.dictionary.Dictionary(TYPE_EMOJI, Locale.GERMAN) {
            override fun getSuggestions(c: helium314.keyboard.latin.common.ComposedData, n: NgramContext, p: Long, s: helium314.keyboard.latin.settings.SettingsValuesForSuggestion,
                                        i: Int, w: Float, f: FloatArray?): java.util.ArrayList<SuggestedWordInfo>? = null
            override fun isInDictionary(word: String?) = false
        }
        val snow = SuggestedWordInfo("❄️", "", 1400000, SuggestedWordInfo.KIND_SHORTCUT, emojiDict, 0, 0)
        FakeDictionary.typing["snow"] = listOf(word("snow"), snow, word("snows", 900000))
        FakeDictionary.locale = Locale.GERMAN
        type("snow")
        assertEquals("❄️", emoji())
        assertFalse("❄️" in EmojiStrip.drawn(suggestedWords).suggestedWordInfoList.map { it.word })
        latinIME.prefs().edit { putBoolean(Settings.PREF_SUGGEST_EMOJIS, false) }
        setText(""); type("snow"); assertNull(emoji())
    }

    @Test fun `an emoji of the user's own comes first`() {
        FakeDictionary.typing["pizza"] = listOf(word("pizza"), FakeDictionary.shortcut("🐙", 1400000))
        type("pizza")
        assertEquals("🐙", emoji(), "$strip")
    }
}
