// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.strip.EmojiWords
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.emoji.RecentEmojis
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** The emoji panel does not record recent emojis while incognito; a tapped emoji suggestion must not either. */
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
class VbEmojiRecentsIncognitoTest : VbInputHarness() {
    @Test fun `a tapped emoji suggestion is remembered, but not while incognito`() {
        EmojiWords.setForTest(mapOf("pizza" to EmojiWords.Entry("🍕", 4.0)))
        try {
            FakeDictionary.typing["pizza"] = listOf(word("pizza"), word("pizzas", 900000))
            RecentEmojis.clear()
            type("some pizza")
            latinIME.pickSuggestionManually(inputLogic.vbEmojiFor(Settings.getValues(), suggestedWords)!!); handleMessages()
            assertEquals(listOf("🍕"), RecentEmojis.get())

            RecentEmojis.clear()
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
            setText(""); type("some pizza")
            val info = inputLogic.vbEmojiFor(Settings.getValues(), suggestedWords)
                ?: SuggestedWordInfo("🍕", "", 1400000, SuggestedWordInfo.KIND_SHORTCUT, helium314.keyboard.latin.dictionary.Dictionary.DICTIONARY_APPLICATION_DEFINED, 0, 0)
            latinIME.pickSuggestionManually(info); handleMessages()
            assertEquals(emptyList(), RecentEmojis.get())
        } finally { EmojiWords.setForTest(null) }
    }
}
