// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.ComposingStyle
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** vb_underline_only_in_text: the composing text of fields where a word underline is meaningless carries the invisible style. */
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
class VbUnderlineOnlyInTextTest : VbInputHarness() {
    private val composing get() = ShadowInputMethodService.composingTexts
    private val T = InputType.TYPE_CLASS_TEXT

    /** [mayBeEmpty]: in some fields the keyboard commits letters directly and composes nothing, so there is nothing to underline */
    private fun assertHidden(what: String, mayBeEmpty: Boolean = false) {
        assertTrue(mayBeEmpty || composing.isNotEmpty(), "$what: nothing composed")
        composing.forEach { assertTrue(ComposingStyle.hasComposingStyle(it), "$what: '$it' is underlined") }
    }

    private fun assertUnderlined(what: String, mayBeEmpty: Boolean = false) {
        assertTrue(mayBeEmpty || composing.isNotEmpty(), "$what: nothing composed")
        composing.forEach { assertTrue(!ComposingStyle.hasComposingStyle(it), "$what: '$it' is hidden") }
    }

    @Test fun `the preference is on by default`() {
        assertTrue(VbTypingSettings.DEFAULT_UNDERLINE_ONLY_IN_TEXT)
    }

    @Test fun `url field, no underline while typing google dot com`() {
        setInputType(T or InputType.TYPE_TEXT_VARIATION_URI)
        typeAt("google.com")
        assertEquals("google.com", text)
        assertHidden("url")
    }

    @Test fun `url field that holds a search keeps the underline`() {
        setInputType(T or InputType.TYPE_TEXT_VARIATION_URI)
        type("best ")
        composing.clear()
        typeAt("pizza")
        assertUnderlined("search")
    }

    @Test fun `e-mail fields, no underline`() {
        setInputType(T or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        typeAt("john")
        assertHidden("email")
        composing.clear()
        setInputType(T or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        typeAt("john")
        assertHidden("web email")
    }

    @Test fun `normal text field, underline as today`() {
        typeAt("hello")
        assertUnderlined("text")
        composing.clear()
        setInputType(T or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        typeAt("hello")
        assertUnderlined("multiline")
    }

    @Test fun `field with suggestions turned off, underline when the keyboard suggests anyway`() {
        setInputType(T or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        typeAt("hello")
        assertUnderlined("no suggestions, overridden")
        composing.clear()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false) }
        setInputType(T or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        typeAt("hello")
        assertHidden("no suggestions, override off", true)
    }

    @Test fun `filter and visible password variations, no underline`() {
        setInputType(T or InputType.TYPE_TEXT_VARIATION_FILTER)
        typeAt("hello")
        assertHidden("filter")
        composing.clear()
        setInputType(T or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        typeAt("hello")
        assertHidden("visible password", true)
    }

    @Test fun `number, phone and date classes never underline`() {
        listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME).forEach {
            setInputType(it)
            type("12")
            composing.forEach { c -> assertTrue(ComposingStyle.hasComposingStyle(c), "class $it: '$c'") }
        }
    }

    @Test fun `password fields compose nothing the editor could underline`() {
        setInputType(T or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        typeAt("hello")
        composing.forEach { assertTrue(ComposingStyle.hasComposingStyle(it), "'$it'") }
    }

    @Test fun `preference off, every field is as before`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_UNDERLINE_ONLY_IN_TEXT, false) }
        listOf(
            T or InputType.TYPE_TEXT_VARIATION_URI, T or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            T or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, T or InputType.TYPE_TEXT_VARIATION_FILTER, T,
        ).forEach {
            composing.clear()
            setInputType(it)
            typeAt("hello")
            assertUnderlined("pref off, type $it", true)
        }
    }

    @Test fun `the hide-everywhere preference still wins`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, true) }
        typeAt("hello")
        assertHidden("text field, hide everywhere")
    }

    @Test fun `the standard line is unchanged in a normal field`() {
        FakeDictionary.typing["im"] = listOf(whitelisted("I'm"), word("in", 600000))
        FakeDictionary.typing["dont"] = listOf(whitelisted("don't"))
        type("i went to paris on monday.im sure its fine,dont worry ")
        assertEquals("I went to paris on monday. I'm sure its fine, don't worry ", text)
    }
}
