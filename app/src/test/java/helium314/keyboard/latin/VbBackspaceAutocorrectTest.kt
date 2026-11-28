// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.settings.oldDefaults
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
/** Backspace does not undo an autocorrection (PREF_BACKSPACE_REVERTS_AUTOCORRECT is off): it removes the space, and the word is resumed. */
class VbBackspaceAutocorrectTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun backspaceDoesNotRevert() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
    }

    private fun monady() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
    }

    @Test fun `off by default`() {
        latinIME.prefs().edit { clear(); oldDefaults() }
        assertFalse(Settings.getValues().mBackspaceRevertsAutocorrect)
    }

    @Test fun `autocorrected by a space`() {
        monady()
        typeAt("monady ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monday", text) // only the space is gone
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("monday", "monady", "money", "mondays"), strip) // corrected word in the middle, typed string on the left
        pick("monady")
        assertEquals("monady ", text) // the typed string replaces the word, the space comes back
    }

    @Test fun `autocorrected by a punctuation mark`() {
        monady()
        typeAt("monady,")
        assertEquals("monday, ", text)
        backspace()
        assertEquals("monday,", text) // the automatic space
        backspace()
        assertEquals("monday", text) // the mark
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("monday", "monady", "money", "mondays"), strip)
        pick("monady")
        assertEquals("monady ", text)
    }

    @Test fun `autocorrected by Enter`() {
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_ACTION_NONE
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        monady()
        typeAt("monady")
        type("\n")
        assertEquals("monday\n", text)
        backspace()
        assertEquals("monday", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("monday", "monady", "money", "mondays"), strip)
    }

    @Test fun `with the setting on it is HeliBoard's revert`() {
        // (vb_learn_on_restore off: this test types the same word again after the revert and expects the correction again; with the preference on the revert protects the word, see VbLearnOnRestoreTest)
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true); putBoolean(dev.vibeboard.typing.VbTypingSettings.PREF_LEARN_ON_RESTORE, false) }
        monady()
        typeAt("monady ")
        backspace()
        assertEquals("monady", text) // the typed word is back at once
        assertTrue(composer.isResumed)
        // a mark gets an automatic space, which Backspace removes first
        setText("")
        typeAt("monady,")
        assertEquals("monday, ", text)
        backspace()
        assertEquals("monday,", text)
    }
}
