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

/** "Emoji for what you type" (vb_emoji_suggestions) at the level of the keyboard's input: which emoji the strip gets, what a tap does, and that the words do not change. */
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
        EmojiWords.setForTest(mapOf("pizza" to "🍕", "cake" to "🍰", "birthday cake" to "🎂", "thumbs up" to "👍", "love" to "❤️", "hat" to "🎩"))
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
        setText(""); type("pizz"); assertEquals("🍕", emoji())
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

    @Test fun `for the next word that is most likely`() {
        FakeDictionary.nextWord = listOf(word("cake"), word("the", 900000))
        type("some "); assertEquals("🍰", emoji())
        FakeDictionary.nextWord = listOf(word("the"), word("cake", 900000))
        setText(""); type("good "); assertNull(emoji())
    }

    @Test fun `the words, their order and what Space inserts do not change`() {
        fun run(): List<Any> = listOf("pizza", "piza", "pizz").flatMap { w ->
            setText(""); type(w)
            val s = strip; val auto = suggestedWords.willAutoCorrect
            key(' '.code)
            listOf(s, auto, text)
        }
        val on = run()
        latinIME.prefs().edit { putBoolean(EmojiStrip.PREF, false) }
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

    @Test fun `an emoji of a dictionary takes the same slot`() {
        FakeDictionary.typing["snow"] = listOf(word("snow"), FakeDictionary.shortcut("❄️", 1400000), word("snows", 900000))
        FakeDictionary.locale = Locale.GERMAN
        type("snow")
        assertEquals("❄️", emoji())
        assertFalse("❄️" in EmojiStrip.drawn(suggestedWords).suggestedWordInfoList.map { it.word })
        latinIME.prefs().edit { putBoolean(EmojiStrip.PREF, false) }
        setText(""); type("snow"); assertNull(emoji(), "${strip}")
    }
}
