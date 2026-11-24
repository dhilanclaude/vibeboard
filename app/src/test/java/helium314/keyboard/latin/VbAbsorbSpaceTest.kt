// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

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

/** vb_absorb_space_after_pick (default off): the first space typed right after the space a tapped suggestion added is swallowed. */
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
class VbAbsorbSpaceTest : VbInputHarness() {
    private fun helo() { FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000)) }
    private fun on() = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, true) }
    private fun doubleSpacePeriod() = latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
    private fun picked() { helo(); typeAt("helo"); pick("hello") }

    @Test fun `the setting is off by default`() {
        assertEquals(false, VbTypingSettings.DEFAULT_ABSORB_SPACE_AFTER_PICK)
        picked(); assertEquals("hello ", text)
    }

    @Test fun `off, as today a space typed after a pick is a second space`() {
        picked(); type(" ")
        assertEquals("hello  ", text)
        type("x"); assertEquals("hello  x", text)
    }

    @Test fun `off with double space period a space typed after a pick makes the period, as before`() {
        doubleSpacePeriod(); picked(); type(" ")
        assertEquals("hello. ", text)
    }

    @Test fun `on, the first space typed right after a pick is swallowed`() {
        on(); picked(); type(" ")
        assertEquals("hello ", text)
        type("x"); assertEquals("hello x", text)
    }

    @Test fun `on with double space period, the swallowed space does not turn into a period`() {
        on(); doubleSpacePeriod(); picked(); type(" ")
        assertEquals("hello ", text)
        type(" ") // the second one is an ordinary space again
        assertEquals("hello  ", text)
    }

    @Test fun `on, only the first space is swallowed`() {
        on(); picked(); type("  ")
        assertEquals("hello  ", text)
    }

    @Test fun `on, a space after anything else is typed as usual`() {
        on(); picked(); type("x ")
        assertEquals("hello x ", text)
        setText(""); typeAt("hello "); assertEquals("hello ", text) // a word typed by hand and then Space
    }

    @Test fun `on, a mark typed after the pick still replaces the automatic space`() {
        on(); picked(); type(",")
        assertEquals("hello, ", text)
    }
}
