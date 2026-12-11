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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What Backspace undoes right after a period that was typed after a word (the question "does one Backspace undo a stray period with everything it did?"), and the one-Backspace recovery of
 * "Guard against stray periods" (`vb_mark_guard`, off by default; docs/engine-decoder.md "The mark guard"). Synthetic words only. Vibeboard's default: Backspace does not revert an autocorrection.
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
class VbMarkBackspaceTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun defaultsOfTheBuild() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        dev.vibeboard.engine.KeyPriors.markGuard = false
        dev.vibeboard.engine.KeyPriors.markBackspace = false
    }
    @kotlin.test.AfterTest fun reset() { dev.vibeboard.engine.KeyPriors.markGuard = false; dev.vibeboard.engine.KeyPriors.markBackspace = false }

    private fun monady() { FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000)) }

    @Test fun `with the switch in a field that capitalizes sentences one Backspace does the same`() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        dev.vibeboard.engine.KeyPriors.markBackspace = true   // after the field started: a field start reads the switches from the preferences
        typeAt("hello.")
        assertEquals("hello. ", text)
        backspace()
        assertEquals("hello", text)
        assertTrue(composer.isComposingWord)
    }

    @Test fun `a period after a word gets an automatic space`() {
        typeAt("hello.")
        assertEquals("hello. ", text)
    }

    @Test fun `two Backspaces remove the space and then the period, the word is resumed`() {
        typeAt("hello.")
        backspace()
        assertEquals("hello.", text) // one Backspace: only the automatic space
        backspace()
        assertEquals("hello", text) // two: the period
        assertTrue(composer.isComposingWord)
    }

    @Test fun `an autocorrection accepted at the period stays after one Backspace, two bring the typed word back to the strip`() {
        monady()
        typeAt("monady.")
        assertEquals("monday. ", text)
        backspace()
        assertEquals("monday.", text)
        backspace()
        assertEquals("monday", text) // the correction is kept, as the word composing; the typed string is offered
        assertTrue(composer.isResumedFromMemory)
        assertEquals("monady", strip[1])
    }

    @Test fun `with the switch one Backspace removes the automatic space and the period together`() {
        dev.vibeboard.engine.KeyPriors.markBackspace = true
        typeAt("hello.")
        assertEquals("hello. ", text)
        backspace()
        assertEquals("hello", text)
        assertTrue(composer.isComposingWord)
        type("o") // the word goes on
        assertEquals("helloo", text)
    }

    @Test fun `with the switch an accepted autocorrection is kept and the typed word is offered after one Backspace`() {
        dev.vibeboard.engine.KeyPriors.markBackspace = true
        monady()
        typeAt("monady.")
        backspace()
        assertEquals("monday", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals("monady", strip[1])
        pick("monady")
        assertEquals("monady ", text)
    }

    @Test fun `the place the guard sees after a word, a period and its automatic space`() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        typeAt("hello")
        assertEquals(dev.vibeboard.engine.decode.MarkGuard.Ctx.LETTER, dev.vibeboard.engine.MarkContext.place.ctx)
        assertTrue(dev.vibeboard.engine.MarkContext.place.field)
        typeAt(".")
        assertEquals("hello. ", text)
        assertEquals(dev.vibeboard.engine.decode.MarkGuard.Ctx.OTHER, dev.vibeboard.engine.MarkContext.place.ctx, "the automatic space: a period typed now takes its place")
        assertEquals(0.0, dev.vibeboard.engine.MarkContext.periodMargin())
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        typeAt("ab")
        assertFalse(dev.vibeboard.engine.MarkContext.place.field, "a web-address field: the guard does not act")
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        typeAt("ab")
        assertFalse(dev.vibeboard.engine.MarkContext.place.field, "a password field")
    }

    @Test fun `with the switch a comma is not part of the recovery`() {
        dev.vibeboard.engine.KeyPriors.markBackspace = true
        typeAt("hello,")
        assertEquals("hello, ", text)
        backspace()
        assertEquals("hello,", text)
    }

    @Test fun `with the switch a Backspace after other typing deletes one character as before`() {
        dev.vibeboard.engine.KeyPriors.markBackspace = true
        typeAt("hello.ab")
        backspace()
        assertEquals("hello. a", text)
        setText("")
        typeAt("a.")
        assertEquals("a.", text) // no automatic space after a one-letter word: nothing to undo twice
        backspace()
        assertEquals("a", text)
    }
}
