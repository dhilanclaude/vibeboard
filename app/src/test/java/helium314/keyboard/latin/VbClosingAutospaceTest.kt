// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** The automatic space is immediate and visible after closing brackets and closing quotes too, and after no other symbol. */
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
class VbClosingAutospaceTest : VbInputHarness() {
    private fun typed(input: String): String { setText(""); type(input); return text }

    private fun check(table: Map<String, String>) = table.forEach { (input, result) -> assertEquals(result, typed(input), "typed '$input'") }

    @Test fun `closing brackets get their space at once`() = check(mapOf(
        "(hi)" to "(hi) ", "[hi]" to "[hi] ", "{hi}" to "{hi} ", "(hi)x" to "(hi) x", "(hi)." to "(hi). ", "(hi)," to "(hi), ",
        "(hi))" to "(hi)) ", "word)" to "word) ", "(a (b))" to "(a (b)) ",
    ))

    @Test fun `closing quotes get their space at once, opening ones none`() = check(mapOf(
        "say \"hi\"" to "say \"hi\" ", "say \"hi\"x" to "say \"hi\" x", "say \"" to "say \"", "\"hi" to "\"hi", "\"hi\"." to "\"hi\". ",
    ))

    @Test fun `nothing after opening brackets, ampersand and currency symbols`() = check(mapOf(
        "word (" to "word (", "word [" to "word [", "word {" to "word {", "a&" to "a&", "a$" to "a$", "a€" to "a€", "a£" to "a£", "word &" to "word &",
    ))

    @Test fun `the space is a weak space like after the other marks`() {
        setText(""); type("(hi)")
        assertEquals("(hi) ", text)
        backspace()
        assertEquals("(hi)", text) // backspace deletes just the space
    }

    @Test fun `with the immediate space off the space is deferred as before`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, false) }
        setText(""); type("(hi)")
        assertEquals("(hi)", text)
        type("x")
        assertEquals("(hi) x", text)
    }
}
