// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.TextReplacements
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
/** "i.e." comes out as typed, "so do i." still gets the capital. */
open class VbAutoIPeriodTest : VbInputHarness() {
    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    @Test fun `i dot e dot stays as typed`() {
        listOf("i.e." to "i.e.", "i.e. the" to "i.e. the", "i.e x" to "i.e x", "i.e, the" to "i.e,  the", "so i.e. the" to "so i.e. the").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }

    @Test fun `a standalone i before a period is still capitalised`() {
        listOf("so do i." to "so do I.", "so do i. then" to "so do I. then", "so do i. e" to "so do I. e", "i.then" to "I.then", "i,e" to "I, e").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }

    @Test fun `the word must start right behind the period and be a single letter`() {
        listOf("i. e." to "I. e.", "i.ok " to "I.ok ", "i.e" to "I.e").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }

    @Test fun `with the autospace exceptions off`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_SKIP_SINGLE_LETTER, false) }
        assertEquals("I. e. ", typed("i.e."))
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, false) }
        assertEquals("I. e.", typed("i.e.")) // the deferred space comes with the next letter
    }

    @Test fun `with automatic I off nothing is capitalised`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTO_I, false) }
        listOf("i.e." to "i.e.", "so do i." to "so do i.", "i.e. the" to "i.e. the").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }
}
