// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.settings.oldDefaults
import androidx.core.content.edit
import dev.vibeboard.typing.AutospaceExceptions
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * vb_autospace_skip_single_letter: "No autospace after a period that follows 0 or 1 letters".
 * (a) a period after a one-letter word, (b) a period with no word before it. On (default): no automatic space; off: a space follows every period.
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
class VbAutospacePeriodTest : VbInputHarness() {
    private fun typed(input: String): String { setText(""); type(input); return text }
    private fun switchTo(on: Boolean) = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_SKIP_SINGLE_LETTER, on) }

    @Test fun `on by default`() {
        latinIME.prefs().edit { clear(); oldDefaults() }
        assertTrue(Settings.getValues().mVbTyping.autospaceSkipSingleLetter)
    }

    @Test fun `on - no space after a period that follows one letter`() {
        switchTo(true)
        assertEquals("e.", typed("e."))
        assertEquals("e.g.", typed("e.g."))
        assertEquals("i.e.", typed("i.e."))
        assertEquals("J.R.R.", typed("J.R.R."))
        assertEquals("a.", typed("a."))
    }

    @Test fun `on - no space after a period that follows no word`() {
        switchTo(true)
        assertEquals(".", typed("."))
        assertEquals("(.", typed("(."))
        assertEquals("word .", typed("word  ."))
        assertEquals("...", typed("..."))
    }

    @Test fun `on - a period after a longer word still gets its space`() {
        switchTo(true)
        assertEquals("word. ", typed("word."))
        assertEquals("ab. ", typed("ab."))
    }

    @Test fun `off - a period after one letter gets a space`() {
        switchTo(false)
        assertEquals("e. ", typed("e."))
        assertEquals("a. ", typed("a."))
        assertEquals("e. g. ", typed("e.g."))
    }

    @Test fun `off - a period after no word gets a space`() {
        switchTo(false)
        assertEquals(". ", typed("."))
        assertEquals("(. ", typed("(."))
        assertEquals("word . ", typed("word  ."))
    }

    @Test fun `off - a period after a longer word is unchanged`() {
        switchTo(false)
        assertEquals("word. ", typed("word."))
    }

    @Test fun `decision function for both cases`() {
        // bare period: only the switch being off gives a space
        assertFalse(AutospaceExceptions.spaceAfterBarePeriod(true, false, false, '.'.code))
        assertTrue(AutospaceExceptions.spaceAfterBarePeriod(false, false, false, '.'.code))
        // not a bare period: after a word, after an eaten space, or another mark
        assertFalse(AutospaceExceptions.spaceAfterBarePeriod(false, true, false, '.'.code))
        assertFalse(AutospaceExceptions.spaceAfterBarePeriod(false, false, true, '.'.code))
        assertFalse(AutospaceExceptions.spaceAfterBarePeriod(false, false, false, ','.code))
        // single letter
        assertTrue(AutospaceExceptions.noSpaceAfter("e", '.'.code))
        assertFalse(AutospaceExceptions.noSpaceAfter("ed", '.'.code))
        assertFalse(AutospaceExceptions.noSpaceAfter("", '.'.code))
        assertFalse(AutospaceExceptions.noSpaceAfter("e", ','.code))
    }
}
