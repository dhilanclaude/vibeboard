// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.personal.VbPersonal
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import dev.vibeboard.typing.VbTypingSettings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fields where the app asked for no suggestions (TYPE_TEXT_FLAG_NO_SUGGESTIONS) while "Always show suggestions" is on (the default):
 * suggestions are shown, nothing is learned or recorded, and the typed text is never rewritten. Synthetic text only.
 */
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
class VbSuggestionsOverrideTest : VbInputHarness() {
    private val flagged = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val m get() = VbPersonal.model

    @BeforeTest fun storeOn() {
        VbPersonal.resetForTest()
        VbPersonal.lockedForTest = false
        VbPersonal.inlineForTest = true
        VbPersonal.init(latinIME)
        setText("")
    }

    @AfterTest fun storeOff() { VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest() }

    private fun alwaysShow(on: Boolean) = latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, on) }

    @Test fun `the new default shows suggestions and composes in a field that asks for none`() {
        setInputType(flagged)
        assertTrue(Settings.getValues().mSuggestionsOverridden)
        FakeDictionary.typing["he"] = listOf(word("hello", 600000), word("help", 500000))
        type("he")
        assertTrue(composer.isComposingWord)
        assertTrue(strip.containsAll(listOf("hello", "help")), strip.toString())
    }

    private fun correctInOverridden(on: Boolean) = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_CORRECT_IN_OVERRIDDEN, on) }

    @Test fun `correction on by default - a misspelt word is corrected at space and i becomes I`() {
        setInputType(flagged)
        assertTrue(Settings.getValues().mAutoCorrectEnabled)
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000))
        type("monady ")
        assertEquals("monday ", text)
        type("i ")
        assertEquals("monday I ", text)
    }

    @Test fun `correction on - a correction teaches nothing`() {
        setInputType(flagged)
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000))
        type("monady see you ")
        backspace(); backspace(); backspace(); backspace()
        setText("")
        assertTrue(m.isEmpty())
        assertTrue(VbShadowFacilitator.learnedWords.isEmpty(), VbShadowFacilitator.learnedWords.toString())
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty())
        assertEquals(2, VbCollect.fieldClassId())
    }

    @Test fun `correction off - a misspelt word stays as typed at space`() {
        correctInOverridden(false)
        setInputType(flagged)
        assertTrue(Settings.getValues().mSuggestionsOverridden)
        assertFalse(Settings.getValues().mAutoCorrectEnabled)
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000))
        type("monady ")
        assertEquals("monady ", text)
    }

    @Test fun `correction off - i stays i no spacing rules`() {
        correctInOverridden(false)
        setInputType(flagged)
        type("i i'm ")
        assertEquals("i i'm ", text)
        setText("")
    }

    @Test fun `nothing reaches the collector the personal store or the user history`() {
        setInputType(flagged)
        type("secret words here ")
        setText("")
        assertTrue(m.isEmpty())
        assertTrue(VbShadowFacilitator.learnedWords.isEmpty(), VbShadowFacilitator.learnedWords.toString())
        assertEquals(2, VbCollect.fieldClassId(), "class of the log: no-learning")
        // control: an ordinary field learns
        setInputType(InputType.TYPE_CLASS_TEXT)
        type("open words here ")
        setText("")
        assertFalse(m.isEmpty())
        assertTrue(VbShadowFacilitator.learnedWords.isNotEmpty())
    }

    @Test fun `with always show suggestions off the letters are committed directly as before`() {
        alwaysShow(false)
        setInputType(flagged)
        assertFalse(Settings.getValues().mSuggestionsOverridden)
        type("hel")
        assertFalse(composer.isComposingWord)
        assertEquals("hel", text)
    }

    @Test fun `a web edit field with the flag gets no suggestions while the exception is on`() {
        setInputType(flagged or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)
        assertFalse(Settings.getValues().mSuggestionsOverridden)
        type("hel")
        assertFalse(composer.isComposingWord)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS_EXCEPT_WEB_TEXT, false) }
        setInputType(flagged or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)
        assertTrue(Settings.getValues().mSuggestionsOverridden)
    }

    @Test fun `the user's own choice of the preference is kept`() {
        alwaysShow(true)
        setInputType(flagged)
        assertTrue(Settings.getValues().mSuggestionsOverridden)
        alwaysShow(false)
        setInputType(flagged)
        assertFalse(Settings.getValues().mSuggestionsOverridden)
    }

    @Test fun `correction on - the standard line comes out as in a normal field`() {
        FakeDictionary.typing["im"] = listOf(whitelisted("I'm"), word("in", 600000))
        FakeDictionary.typing["dont"] = listOf(whitelisted("don't"))
        setInputType(flagged)
        type("i went to paris on monday.im sure its fine,dont worry ")
        assertEquals("I went to paris on monday. I'm sure its fine, don't worry ", text)
    }

    @Test fun `a normal field is unchanged the standard line included`() {
        FakeDictionary.typing["im"] = listOf(whitelisted("I'm"), word("in", 600000))
        FakeDictionary.typing["dont"] = listOf(whitelisted("don't"))
        setInputType(InputType.TYPE_CLASS_TEXT)
        assertFalse(Settings.getValues().mSuggestionsOverridden)
        type("i went to paris on monday.im sure its fine,dont worry ")
        assertEquals("I went to paris on monday. I'm sure its fine, don't worry ", text)
    }
}
